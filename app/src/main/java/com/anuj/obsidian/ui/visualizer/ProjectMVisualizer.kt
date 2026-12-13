package com.anuj.obsidian.ui.visualizer

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

class ProjectMGLSurfaceView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    companion object {
        private val activeViews = CopyOnWriteArrayList<WeakReference<ProjectMGLSurfaceView>>()

        @Volatile
        internal var skipGlSurfaceSetupForTesting: Boolean = false

        fun refreshAllTexturePaths(force: Boolean = true) {
            val iterator = activeViews.iterator()
            while (iterator.hasNext()) {
                val ref = iterator.next()
                val view = ref.get()
                if (view == null) {
                    activeViews.remove(ref)
                } else {
                    view.refreshTexturePaths(force = force)
                }
            }
        }

        /**
         * Pauses active projectM GL loops and tears down native projectM instances under critical
         * memory pressure (`onTrimMemory` critical/background or `onLowMemory`), while keeping
         * view session IDs live so returning to the visualizer cleanly re-initializes.
         */
        fun onCriticalMemoryPressure() {
            var handledAny = false
            val iterator = activeViews.iterator()
            while (iterator.hasNext()) {
                val ref = iterator.next()
                val view = ref.get()
                if (view == null) {
                    activeViews.remove(ref)
                } else {
                    handledAny = true
                    view.handleCriticalMemoryPressure()
                }
            }
            if (!handledAny && ProjectMNative.isLoaded && ProjectMNative.isNativeInitialized) {
                ProjectMNative.safeDestroy()
            }
        }
    }

    internal interface GlSurfaceTestHooks {
        fun queueEvent(action: Runnable)
        fun requestRender()
        fun isAttached(): Boolean
        fun queryViewport(outViewport: IntArray): Boolean
    }

    @Volatile
    internal var glSurfaceHooksForTesting: GlSurfaceTestHooks? = null

    private val sessionId = ProjectMNative.createSession()
    private val renderer: ProjectMRenderer
    @Volatile private var currentPresetPath: String? = null
    @Volatile private var currentPresetData: String? = null
    @Volatile private var currentSmoothTransition: Boolean = false
    private val presetGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var lastLoadedKey: String? = null
    private var hasLoadedPresetInCurrentInstance = false
    private var targetSurfaceWidth = 512
    private var targetSurfaceHeight = 512
    private var rawViewWidth = 0
    private var rawViewHeight = 0
    private var lastFixedSurfaceWidth = 0
    private var lastFixedSurfaceHeight = 0
    @Volatile private var currentRenderContinuously = true
    @Volatile private var isGlPaused = false
    @Volatile private var pausedForMemoryPressure = false
    @Volatile private var suspendedByHost = false
    @Volatile private var isDestroyed = false
    @Volatile private var isSurfaceTearingDown = false
    private val destroyStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var maxEdgePx = 720f
    @Volatile
    private var targetMinFrameNanos = 1_000_000_000L / 60L
    @Volatile
    private var targetFps = 60
    private var lastChoreographerNanos = 0L
    private var frameLoopScheduled = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!frameLoopScheduled || isDestroyed || isGlPaused || pausedForMemoryPressure || !currentRenderContinuously) {
                frameLoopScheduled = false
                return
            }
            val motionThrottleMinNanos = if (
                DevicePerformanceManager.isListScrollingActive ||
                DevicePerformanceManager.isSheetAnimatingActive
            ) {
                50_000_000L // Cap at ~20fps while lists scroll or full-player sheet animates
            } else {
                0L
            }
            val minInterval = maxOf(targetMinFrameNanos, motionThrottleMinNanos)
            if (minInterval <= 0L || lastChoreographerNanos == 0L ||
                frameTimeNanos - lastChoreographerNanos >= minInterval - 2_000_000L
            ) {
                lastChoreographerNanos = frameTimeNanos
                requestRender()
            }
            if (frameLoopScheduled && !isDestroyed && !isGlPaused && !pausedForMemoryPressure && currentRenderContinuously) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                frameLoopScheduled = false
            }
        }
    }

    var onNativeFailureCallback: (() -> Unit)? = null
    var onPresetErrorCallback: ((String) -> Unit)? = null

    init {
        DevicePerformanceManager.initialize(context)
        renderer = ProjectMRenderer()
        if (!skipGlSurfaceSetupForTesting) {
            val preferredGles = detectSupportedGlesVersion(context)
            setEGLContextClientVersion(preferredGles)
            setEGLConfigChooser(ResilientEglConfigChooser("ProjectMGLSurfaceView"))
            setEGLContextFactory(
                ResilientEglContextFactory(
                    preferredVersion = preferredGles,
                    tag = "ProjectMGLSurfaceView",
                    onContextCreationFailed = {
                        post { onNativeFailureCallback?.invoke() }
                    }
                )
            )
            setEGLWindowSurfaceFactory(
                ResilientEglWindowSurfaceFactory(
                    tag = "ProjectMGLSurfaceView",
                    onSurfaceCreationFailed = {
                        post { onNativeFailureCallback?.invoke() }
                    }
                )
            )
            setPreserveEGLContextOnPause(true)
            setRenderer(renderer)
            renderMode = RENDERMODE_WHEN_DIRTY
        }
        registerActiveView()
    }

    private fun registerActiveView() {
        activeViews.removeAll { it.get() == null }
        if (activeViews.none { it.get() === this }) {
            activeViews.add(WeakReference(this))
        }
    }

    private fun enqueueGlEvent(action: () -> Unit) {
        val hooks = glSurfaceHooksForTesting
        if (hooks != null) {
            hooks.queueEvent(Runnable { action() })
        } else {
            queueEvent(action)
        }
    }

    private fun requestGlRender() {
        val hooks = glSurfaceHooksForTesting
        if (hooks != null) {
            hooks.requestRender()
        } else {
            requestRender()
        }
    }

    private fun isViewAttached(): Boolean = glSurfaceHooksForTesting?.isAttached() ?: isAttachedToWindow

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            post(action)
        }
    }

    private fun startFrameLoop() {
        runOnMain {
            if (isDestroyed || isGlPaused || pausedForMemoryPressure || !currentRenderContinuously || !isViewAttached()) return@runOnMain
            if (!frameLoopScheduled) {
                frameLoopScheduled = true
                lastChoreographerNanos = 0L
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
    }

    private fun stopFrameLoop() {
        runOnMain {
            frameLoopScheduled = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    private fun applySurfaceFrameRateHint(fps: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runOnMain {
                runCatching {
                    val surface = holder?.surface
                    if (surface != null && surface.isValid) {
                        val clampedFps = fps.coerceIn(15, 120).toFloat()
                        surface.setFrameRate(
                            clampedFps,
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                        )
                    }
                }
            }
        }
    }

    private val sessionUnregistered = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun unregisterSessionOnce() {
        if (sessionUnregistered.compareAndSet(false, true)) {
            ProjectMNative.destroySession(sessionId)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        handleSurfaceCreated { super.surfaceCreated(holder) }
    }

    private fun handleSurfaceCreated(callSuper: () -> Unit) {
        if (!isDestroyed) {
            isSurfaceTearingDown = false
        }
        hasLoadedPresetInCurrentInstance = false
        callSuper()
        if (!isDestroyed) {
            applySurfaceFrameRateHint(targetFps)
            if (!suspendedByHost && !isGlPaused && !pausedForMemoryPressure) {
                if (currentRenderContinuously && isViewAttached()) {
                    startFrameLoop()
                }
                requestGlRender()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        handleSurfaceDestroyed { super.surfaceDestroyed(holder) }
    }

    private fun handleSurfaceDestroyed(callSuper: () -> Unit) {
        isSurfaceTearingDown = true
        stopFrameLoop()
        presetGeneration.incrementAndGet()
        renderer.initialized = false
        lastLoadedKey = null
        hasLoadedPresetInCurrentInstance = false
        // Queue native teardown BEFORE super.surfaceDestroyed(holder): AOSP GLThread.guardedRun()
        // drains mEventQueue prior to releasing the EGLSurface/EGLContext, guaranteeing native
        // destruction runs on the owner GL thread with zero main-thread blocking.
        // If GLThread is already paused (e.g. ON_PAUSE preceded ON_STOP), release/mark teardown
        // directly without invalidating sessionId so ON_RESUME/surfaceCreated can cleanly recreate.
        if (ProjectMNative.isLoaded) {
            if (!isGlPaused) {
                enqueueGlEvent {
                    try {
                        renderer.initialized = false
                        lastLoadedKey = null
                        hasLoadedPresetInCurrentInstance = false
                        if (ProjectMNative.isLoaded) {
                            ProjectMNative.destroyNativeInstanceForSession(sessionId)
                        }
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError || t is LinkageError) throw t
                        Log.w("ProjectMGLSurfaceView", "surfaceDestroyed native teardown error: ${t.message}")
                    }
                }
            } else {
                ProjectMNative.destroyNativeInstanceForSession(sessionId)
            }
        }
        callSuper()
    }

    override fun onAttachedToWindow() {
        handleAttachedToWindow(
            callSuper = { super.onAttachedToWindow() },
            pauseSuper = { runCatching { super.onPause() } }
        )
    }

    private fun handleAttachedToWindow(callSuper: () -> Unit, pauseSuper: () -> Unit) {
        if (isDestroyed) {
            callSuper()
            pauseSuper()
            return
        }
        // Re-register active ownership if this view was previously temporarily detached and reused.
        if (!ProjectMNative.attachSession(sessionId)) {
            callSuper()
            pauseSuper()
            return
        }
        isSurfaceTearingDown = false
        registerActiveView()
        callSuper()
        if (pausedForMemoryPressure) {
            onResume()
        } else if (!isGlPaused && currentRenderContinuously) {
            startFrameLoop()
        }
    }

    override fun onDetachedFromWindow() {
        handleDetachedFromWindow { super.onDetachedFromWindow() }
    }

    private fun handleDetachedFromWindow(callSuper: () -> Unit) {
        isSurfaceTearingDown = true
        stopFrameLoop()
        presetGeneration.incrementAndGet()
        activeViews.removeAll { it.get() == null || it.get() === this }
        renderer.initialized = false
        lastLoadedKey = null
        hasLoadedPresetInCurrentInstance = false
        callSuper()
        // If permanent destroy() was requested, guarantee exactly-once unregistration (fallback in
        // case GLThread exited before draining the queued destroy event). Otherwise this is a
        // temporary window detach: release native GL resources & yield ownership without permanently
        // invalidating sessionId so the same view can cleanly recover if reattached.
        if (isDestroyed) {
            unregisterSessionOnce()
        } else {
            ProjectMNative.detachSession(sessionId)
        }
    }

    fun refreshTexturePaths(force: Boolean = true) {
        if (isDestroyed) return
        val paths = MilkdropFileStructure.getTextureSearchPaths(context)
        enqueueGlEvent {
            if (!isDestroyed && ProjectMNative.isLoaded) {
                ProjectMNative.safeSetTexturePaths(paths, force = force)
            }
        }
        requestGlRender()
    }

    fun applyRenderBudget(budget: VisualizerRenderBudget) {
        targetMinFrameNanos = budget.minFrameNanos
        val nextFps = budget.targetFps.coerceIn(15, 120)
        if (nextFps != targetFps) {
            targetFps = nextFps
            applySurfaceFrameRateHint(nextFps)
        }
        val newMaxEdge = budget.glMaxEdgePx
        if (kotlin.math.abs(newMaxEdge - maxEdgePx) > 1f) {
            maxEdgePx = newMaxEdge
            applyFixedSurfaceSizeIfNeeded()
        }
        if (budget.effectivePerformanceMode == "disabled") {
            setPlaybackActive(false)
        }
    }

    /**
     * Scales the underlying SurfaceFlinger buffer proportionally to the render budget while
     * keeping exact view aspect ratio, so SurfaceFlinger hardware-composites projectM edge-to-edge
     * across 100% of the screen (including behind the status bar and header) at much lower GPU load.
     */
    private fun applyFixedSurfaceSizeIfNeeded() {
        if (skipGlSurfaceSetupForTesting || glSurfaceHooksForTesting != null || isDestroyed) return
        val w = rawViewWidth
        val h = rawViewHeight
        if (w <= 0 || h <= 0) return
        val longEdge = maxOf(w, h).toFloat()
        // Use 2x budget glMaxEdgePx (clamped 720..1600) so MilkDrop lines remain crisp on high-DPI
        // phones while keeping the EGL buffer well below 2048px and cutting GPU fill-rate by ~55-75%.
        val longEdgeCap = (maxEdgePx * 2f).coerceIn(720f, 1600f)
        val scale = if (longEdge > longEdgeCap) longEdgeCap / longEdge else 1f
        val scaledW = ((w * scale).roundToInt().coerceAtLeast(128)) and 1.inv()
        val scaledH = ((h * scale).roundToInt().coerceAtLeast(128)) and 1.inv()
        if (scaledW != lastFixedSurfaceWidth || scaledH != lastFixedSurfaceHeight) {
            lastFixedSurfaceWidth = scaledW
            lastFixedSurfaceHeight = scaledH
            targetSurfaceWidth = scaledW
            targetSurfaceHeight = scaledH
            runOnMain {
                if (!isDestroyed) {
                    runCatching { holder?.setFixedSize(scaledW, scaledH) }
                }
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            rawViewWidth = w
            rawViewHeight = h
            targetSurfaceWidth = w.coerceAtLeast(128)
            targetSurfaceHeight = h.coerceAtLeast(128)
            applyFixedSurfaceSizeIfNeeded()
        }
    }

    override fun onPause() {
        handlePause { super.onPause() }
    }

    private fun handlePause(callSuper: () -> Unit) {
        isGlPaused = true
        stopFrameLoop()
        callSuper()
    }

    internal fun handleCriticalMemoryPressure() {
        if (isDestroyed) return
        val wasGlPaused = isGlPaused
        pausedForMemoryPressure = true
        isGlPaused = true
        stopFrameLoop()
        presetGeneration.incrementAndGet()
        renderer.initialized = false
        lastLoadedKey = null
        hasLoadedPresetInCurrentInstance = false
        Log.w("ProjectMGLSurfaceView", "Pausing and releasing projectM native state under critical memory pressure (session=$sessionId)")

        val pauseGlSurface = {
            if (glSurfaceHooksForTesting == null) {
                preserveEGLContextOnPause = false
                runCatching { super.onPause() }
            }
        }

        if (ProjectMNative.isLoaded) {
            if (!wasGlPaused && isViewAttached()) {
                enqueueGlEvent {
                    try {
                        renderer.initialized = false
                        lastLoadedKey = null
                        hasLoadedPresetInCurrentInstance = false
                        if (ProjectMNative.isLoaded) {
                            // Respects nativeLock -> pcmLock without permanently invalidating sessionId.
                            ProjectMNative.destroyNativeInstanceForSession(sessionId)
                        }
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError || t is LinkageError) throw t
                        Log.w("ProjectMGLSurfaceView", "Memory-pressure native teardown error: ${t.message}")
                    } finally {
                        runOnMain { pauseGlSurface() }
                    }
                }
            } else {
                ProjectMNative.destroyNativeInstanceForSession(sessionId)
                runOnMain { pauseGlSurface() }
            }
        } else {
            runOnMain { pauseGlSurface() }
        }
    }

    override fun onResume() {
        handleResume { super.onResume() }
    }

    private fun handleResume(callSuper: () -> Unit) {
        if (isDestroyed || suspendedByHost) return
        val recoveringFromMemoryPressure = pausedForMemoryPressure
        pausedForMemoryPressure = false
        if (recoveringFromMemoryPressure && glSurfaceHooksForTesting == null) {
            preserveEGLContextOnPause = true
        }
        callSuper()
        isGlPaused = false
        if (!isDestroyed) {
            if (currentRenderContinuously) {
                startFrameLoop()
            }
            requestGlRender()
        }
    }

    /**
     * Pauses GL rendering and tears down the active native projectM instance cleanly via
     * [ProjectMNative.destroyNativeInstanceForSession] while preserving the session ID so
     * re-opening or resuming can re-initialize native state and reload the active preset.
     */
    fun setHostSuspended(suspended: Boolean) {
        if (isDestroyed) return
        if (suspended) {
            if (suspendedByHost && isGlPaused && !renderer.initialized) return
            suspendedByHost = true
            suspendGlForExit()
        } else {
            if (!suspendedByHost) return
            suspendedByHost = false
            if (!pausedForMemoryPressure && isViewAttached()) {
                if (glSurfaceHooksForTesting == null) {
                    preserveEGLContextOnPause = true
                }
                onResume()
            }
        }
    }

    internal fun suspendGlForExit() {
        if (isDestroyed) return
        val wasGlPaused = isGlPaused
        isGlPaused = true
        stopFrameLoop()
        presetGeneration.incrementAndGet()
        renderer.initialized = false
        lastLoadedKey = null
        hasLoadedPresetInCurrentInstance = false

        val pauseGlSurface = {
            if (glSurfaceHooksForTesting == null) {
                preserveEGLContextOnPause = false
                runCatching { super.onPause() }
            }
        }

        if (ProjectMNative.isLoaded) {
            if (!wasGlPaused && isViewAttached()) {
                enqueueGlEvent {
                    try {
                        renderer.initialized = false
                        lastLoadedKey = null
                        hasLoadedPresetInCurrentInstance = false
                        if (ProjectMNative.isLoaded) {
                            ProjectMNative.destroyNativeInstanceForSession(sessionId)
                        }
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError || t is LinkageError) throw t
                        Log.w("ProjectMGLSurfaceView", "Host-suspend native teardown error: ${t.message}")
                    } finally {
                        runOnMain { pauseGlSurface() }
                    }
                }
            } else {
                ProjectMNative.destroyNativeInstanceForSession(sessionId)
                runOnMain { pauseGlSurface() }
            }
        } else {
            runOnMain { pauseGlSurface() }
        }
    }

    fun setPlaybackActive(active: Boolean) {
        val wasActive = currentRenderContinuously
        currentRenderContinuously = active
        if (suspendedByHost) {
            stopFrameLoop()
            return
        }
        if (active && pausedForMemoryPressure && !isDestroyed && isViewAttached()) {
            onResume()
            return
        }
        if (wasActive != active) {
            if (active && !isGlPaused && !isDestroyed) {
                startFrameLoop()
                requestGlRender()
            } else {
                stopFrameLoop()
            }
        } else if (active && !isGlPaused && !isDestroyed && !frameLoopScheduled && isViewAttached()) {
            startFrameLoop()
        }
    }

    fun setPreset(path: String?, data: String? = null, smooth: Boolean = false) {
        if (isDestroyed) return
        currentPresetPath = path
        currentPresetData = data
        currentSmoothTransition = smooth
        val generation = presetGeneration.incrementAndGet()
        enqueueGlEvent {
            try {
                // Coalesce rapid preset switches: skip any superseded queued preset compile and
                // drop loads if the surface is tearing down or the view was destroyed.
                if (isDestroyed || isSurfaceTearingDown || generation != presetGeneration.get()) {
                    return@enqueueGlEvent
                }
                if (ProjectMNative.isLoaded && renderer.initialized) {
                    loadPresetInternal(currentPresetPath, currentPresetData, currentSmoothTransition)
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                Log.e("ProjectMGLSurfaceView", "setPreset error: ${t.message}")
            }
        }
        requestGlRender()
    }

    fun applyEngineTuning(
        beatSensitivity: Float? = null,
        meshCols: Int? = null,
        meshRows: Int? = null,
        softCutSeconds: Double? = null
    ) {
        if (isDestroyed) return
        enqueueGlEvent {
            if (isDestroyed || !ProjectMNative.isLoaded) return@enqueueGlEvent
            beatSensitivity?.let { ProjectMNative.safeSetBeatSensitivity(it) }
            if (meshCols != null && meshRows != null) {
                ProjectMNative.safeSetMeshSize(meshCols, meshRows)
            }
            softCutSeconds?.let { ProjectMNative.safeSetSoftCutDuration(it) }
        }
    }

    private fun loadPresetInternal(path: String?, data: String?, smooth: Boolean = false) {
        if (!ProjectMNative.isSessionActive(sessionId)) return
        val key = "${path ?: ""}_${data?.hashCode() ?: 0}"
        if (key == lastLoadedKey && !lastLoadedKey.isNullOrBlank()) {
            return
        }
        // Always perform an immediate hard cut on the first preset load of a native instance
        // (and when continuous rendering is paused) so the screen never stalls on the fallback preset.
        val effectiveSmooth = smooth && hasLoadedPresetInCurrentInstance && currentRenderContinuously
        var loaded = false
        val fileName = path?.let { java.io.File(it).name } ?: "memory_preset.milk"

        // F3: Prefer loading the original readable file directly so projectM can resolve
        // adjacent textures and exact preset formatting; fall back to sanitized text on failure.
        if (!path.isNullOrBlank()) {
            val file = java.io.File(path)
            if (file.exists() && file.canRead() && file.length() > 16L) {
                try {
                    loaded = ProjectMNative.safeLoadPreset(file.absolutePath, effectiveSmooth, sessionId)
                } catch (e: Throwable) {
                    if (e is VirtualMachineError || e is LinkageError) throw e
                    Log.w("ProjectMGLSurfaceView", "safeLoadPreset threw: ${e.message} for $fileName")
                }
            }
        }

        if (!loaded && !data.isNullOrBlank()) {
            try {
                loaded = ProjectMNative.safeLoadPresetDataSmooth(data, effectiveSmooth, sessionId)
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                Log.w("ProjectMGLSurfaceView", "safeLoadPresetDataSmooth threw: ${e.message} for $fileName")
            }
        }

        if (loaded) {
            lastLoadedKey = key
            hasLoadedPresetInCurrentInstance = true
            MilkdropFailedPresetStore.clearFailure(context, path)
            ProjectMNative.presetEvents.tryEmit(
                PresetLoadEvent(name = fileName, ok = true, message = "", path = path)
            )
            if (!isDestroyed && !isGlPaused && !suspendedByHost && !pausedForMemoryPressure) {
                requestGlRender()
            }
            Log.i("ProjectMGLSurfaceView", "Loaded preset in projectM: $fileName (smooth=$effectiveSmooth)")
        } else {
            val nativeErr = ProjectMNative.safeGetLastPresetError() ?: "Preset compile or load failed"
            MilkdropFailedPresetStore.markFailed(context, path, nativeErr)
            ProjectMNative.presetEvents.tryEmit(
                PresetLoadEvent(name = fileName, ok = false, message = nativeErr, path = path)
            )
            Log.w("ProjectMGLSurfaceView", "Failed to load preset $fileName: $nativeErr")
            val cb = onPresetErrorCallback
            post { cb?.invoke(nativeErr) }
        }
    }

    fun addPcm(samples: FloatArray, channels: Int) {
        if (isDestroyed || isSurfaceTearingDown || pausedForMemoryPressure) return
        if (ProjectMNative.isLoaded && renderer.initialized && ProjectMNative.isSessionActive(sessionId)) {
            ProjectMNative.safeAddPcmF32(samples, channels, sessionId)
        }
    }

    fun destroy() {
        if (!destroyStarted.compareAndSet(false, true)) return
        isDestroyed = true
        isSurfaceTearingDown = true
        presetGeneration.incrementAndGet()
        stopFrameLoop()
        activeViews.removeAll { it.get() == null || it.get() === this }
        lastLoadedKey = null
        renderer.initialized = false
        onNativeFailureCallback = null
        onPresetErrorCallback = null
        val pauseNativeView = {
            if (glSurfaceHooksForTesting == null) {
                preserveEGLContextOnPause = false
                runCatching { super.onPause() }
            }
            isGlPaused = true
        }
        if (isViewAttached() && !isGlPaused) {
            enqueueGlEvent {
                try {
                    unregisterSessionOnce()
                } catch (t: Throwable) {
                    if (t is VirtualMachineError || t is LinkageError) throw t
                    Log.w("ProjectMGLSurfaceView", "destroy error: ${t.message}")
                } finally {
                    post { pauseNativeView() }
                }
            }
        } else {
            pauseNativeView()
            unregisterSessionOnce()
        }
    }

    internal fun sessionIdForTesting(): Int = sessionId

    internal fun isRendererInitializedForTesting(): Boolean = renderer.initialized

    internal fun isPausedForMemoryPressureForTesting(): Boolean = pausedForMemoryPressure

    internal fun isGlPausedForTesting(): Boolean = isGlPaused

    internal fun isHostSuspendedForTesting(): Boolean = suspendedByHost

    internal fun dispatchAttachedForTesting() {
        handleAttachedToWindow(callSuper = {}, pauseSuper = {})
    }

    internal fun dispatchDetachedForTesting() {
        handleDetachedFromWindow(callSuper = {})
    }

    internal fun dispatchSurfaceCreatedForTesting() {
        handleSurfaceCreated(callSuper = {})
    }

    internal fun dispatchSurfaceDestroyedForTesting() {
        handleSurfaceDestroyed(callSuper = {})
    }

    internal fun dispatchPauseForTesting() {
        handlePause(callSuper = {})
    }

    internal fun dispatchResumeForTesting() {
        handleResume(callSuper = {})
    }

    internal fun dispatchGlSurfaceCreatedForTesting() {
        renderer.onSurfaceCreated(null, null)
    }

    internal fun dispatchGlSurfaceChangedForTesting(width: Int, height: Int) {
        renderer.onSurfaceChanged(null, width, height)
    }

    internal fun dispatchGlDrawFrameForTesting() {
        renderer.onDrawFrame(null)
    }

    private inner class ProjectMRenderer : GLSurfaceView.Renderer {
        @Volatile var initialized = false
        private var failureCount = 0
        private val viewportQuery = IntArray(4)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            if (isDestroyed || pausedForMemoryPressure || suspendedByHost) return
            isSurfaceTearingDown = false
            if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d("ProjectMGLSurfaceView", "onSurfaceCreated (session=$sessionId)")
            try {
                if (ProjectMNative.isLoaded && ProjectMNative.isSessionActive(sessionId)) {
                    lastLoadedKey = null
                    hasLoadedPresetInCurrentInstance = false
                    val queriedViewport = glSurfaceHooksForTesting?.queryViewport(viewportQuery)
                    if (queriedViewport == null) {
                        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewportQuery, 0)
                    }
                    val w = (if (viewportQuery[2] > 0) viewportQuery[2] else targetSurfaceWidth).coerceAtLeast(128)
                    val h = (if (viewportQuery[3] > 0) viewportQuery[3] else targetSurfaceHeight).coerceAtLeast(128)
                    ProjectMNative.safeSetTexturePaths(MilkdropFileStructure.getTextureSearchPaths(context))
                    initialized = ProjectMNative.safeInit(w, h, null, sessionId)
                    if (!initialized) {
                        Log.w("ProjectMGLSurfaceView", "ProjectMNative.safeInit returned false on surfaceCreated; switching to fallback")
                        val cb = onNativeFailureCallback
                        post { cb?.invoke() }
                    } else if (currentPresetPath != null || currentPresetData != null) {
                        loadPresetInternal(currentPresetPath, currentPresetData, currentSmoothTransition)
                    }
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                Log.e("ProjectMGLSurfaceView", "onSurfaceCreated error: ${t.message}")
                val cb = onNativeFailureCallback
                post { cb?.invoke() }
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            if (isDestroyed || isSurfaceTearingDown || pausedForMemoryPressure || suspendedByHost) return
            if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d("ProjectMGLSurfaceView", "onSurfaceChanged: $width x $height (session=$sessionId)")
            try {
                if (ProjectMNative.isLoaded && ProjectMNative.isSessionActive(sessionId)) {
                    val w = width.coerceAtLeast(128)
                    val h = height.coerceAtLeast(128)
                    if (!initialized) {
                        lastLoadedKey = null
                        ProjectMNative.safeSetTexturePaths(MilkdropFileStructure.getTextureSearchPaths(context))
                        initialized = ProjectMNative.safeInit(w, h, null, sessionId)
                        if (!initialized) {
                            Log.w("ProjectMGLSurfaceView", "ProjectMNative.safeInit returned false on surfaceChanged; switching to fallback")
                            val cb = onNativeFailureCallback
                            post { cb?.invoke() }
                        } else if (currentPresetPath != null || currentPresetData != null) {
                            loadPresetInternal(currentPresetPath, currentPresetData, currentSmoothTransition)
                        }
                    } else {
                        ProjectMNative.safeResize(w, h, sessionId)
                        if (lastLoadedKey == null && (currentPresetPath != null || currentPresetData != null)) {
                            loadPresetInternal(currentPresetPath, currentPresetData, currentSmoothTransition)
                        }
                    }
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                Log.e("ProjectMGLSurfaceView", "onSurfaceChanged error: ${t.message}")
                val cb = onNativeFailureCallback
                post { cb?.invoke() }
            }
        }

        // 512 samples per frame at 60fps matches projectM's internal FFT/beat window with reused slice buffer
        private val pcmReadBuffer = FloatArray(512)
        private var pcmDispatchScratch = FloatArray(0)
        private val glSnapshotScratch = VisualizerSnapshot.createScratch()

        override fun onDrawFrame(gl: GL10?) {
            if (isDestroyed || isSurfaceTearingDown || pausedForMemoryPressure || suspendedByHost) return
            try {
                if (ProjectMNative.isLoaded && ProjectMNative.isSessionActive(sessionId)) {
                    if (!initialized || !ProjectMNative.isNativeInitialized) {
                        lastLoadedKey = null
                        val w = targetSurfaceWidth.coerceAtLeast(128)
                        val h = targetSurfaceHeight.coerceAtLeast(128)
                        ProjectMNative.safeSetTexturePaths(MilkdropFileStructure.getTextureSearchPaths(context))
                        initialized = ProjectMNative.safeInit(w, h, null, sessionId)
                        if (initialized) {
                            if (currentPresetPath != null || currentPresetData != null) {
                                loadPresetInternal(currentPresetPath, currentPresetData, currentSmoothTransition)
                            }
                            failureCount = 0
                        } else {
                            failureCount++
                            if (failureCount > 2) {
                                val cb = onNativeFailureCallback
                                post { cb?.invoke() }
                            }
                            return
                        }
                    }
                    val packedPcm = HardwareVisualizerBuffer.consumeFloatPcmPacked(pcmReadBuffer)
                    val pcmCount = packedPcm ushr 8
                    val pcmChannels = packedPcm and 0xFF
                    if (pcmCount > 0) {
                        try {
                            val dispatchArray = if (pcmCount == pcmReadBuffer.size) {
                                pcmReadBuffer
                            } else {
                                if (pcmDispatchScratch.size != pcmCount) {
                                    pcmDispatchScratch = FloatArray(pcmCount)
                                }
                                System.arraycopy(pcmReadBuffer, 0, pcmDispatchScratch, 0, pcmCount)
                                pcmDispatchScratch
                            }
                            ProjectMNative.safeAddPcmF32(dispatchArray, pcmChannels, sessionId)
                        } catch (e: Throwable) {
                            if (e is VirtualMachineError || e is LinkageError) throw e
                            Log.w("ProjectMGLSurfaceView", "Float PCM dispatch notice: ${e.message}")
                        }
                    } else if (!HardwareVisualizerBuffer.hasRecentFloatPcm()) {
                        if (HardwareVisualizerBuffer.readSnapshotInto(glSnapshotScratch) &&
                            glSnapshotScratch.timestampMs > 0L &&
                            (System.currentTimeMillis() - glSnapshotScratch.timestampMs) <= 500L &&
                            glSnapshotScratch.waveform.isNotEmpty()
                        ) {
                            try {
                                ProjectMNative.safeAddPcmF32(glSnapshotScratch.waveform, 1, sessionId)
                            } catch (e: Throwable) {
                                if (e is VirtualMachineError || e is LinkageError) throw e
                                Log.w("ProjectMGLSurfaceView", "Waveform fallback PCM dispatch notice: ${e.message}")
                            }
                        }
                    }
                    ProjectMNative.safeRender(sessionId)
                    failureCount = 0
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                failureCount++
                Log.e("ProjectMGLSurfaceView", "onDrawFrame error ($failureCount): ${t.message}")
                if (failureCount > 3) {
                    initialized = false
                    val cb = onNativeFailureCallback
                    post { cb?.invoke() }
                }
            }
        }
    }
}

@Composable
fun ProjectMVisualizer(
    modifier: Modifier = Modifier,
    isPlaying: Boolean,
    presetPath: String?,
    presetContent: String? = null,
    snapshot: VisualizerSnapshot? = null,
    beatSensitivity: Float? = null,
    meshCols: Int? = null,
    meshRows: Int? = null,
    softCutSeconds: Double? = null,
    smoothPresetTransition: Boolean = false,
    performanceMode: String = "smooth_60",
    fpsLimit: Int = 60,
    presetIR: MilkPresetIR? = null,
    presetName: String = "MilkDrop Preset",
    allowGpuFallback: Boolean = false,
    isGlSuspended: Boolean = false,
    onFallbackRequired: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var viewRef by remember { mutableStateOf<ProjectMGLSurfaceView?>(null) }
    var nativeFailed by remember(presetPath, presetContent) { mutableStateOf(!ProjectMNative.isLoaded) }
    var failureDetail by remember(presetPath, presetContent) { mutableStateOf<String?>(null) }
    var validationResult by remember(presetPath, presetContent) { mutableStateOf<PresetValidationResult?>(null) }
    var validatedPreferredPath by remember(presetPath, presetContent) { mutableStateOf<String?>(null) }
    var hasLoadedOnceOnView by remember(viewRef) { mutableStateOf(false) }

    val liveBudget by DevicePerformanceManager.budgetFlow.collectAsStateWithLifecycle()
    val budget = remember(performanceMode, fpsLimit, liveBudget, context) {
        val tier = DevicePerformanceManager.getDeviceTier(context)
        DevicePerformanceManager.resolveRenderBudget(
            tier = tier,
            requestedPerformanceMode = performanceMode,
            requestedFpsLimit = fpsLimit,
            isScrolling = false,
            runtimeThrottleLevel = DevicePerformanceManager.runtimeThrottleLevel
        )
    }

    val effectiveMeshCols = meshCols ?: budget.meshCols
    val effectiveMeshRows = meshRows ?: budget.meshRows

    val visualizerDemandActive = isPlaying && budget.effectivePerformanceMode != "disabled"
    DisposableEffect(visualizerDemandActive) {
        if (visualizerDemandActive) {
            AudioAnalysisEngine.acquireVisualizerConsumer()
            HardwareVisualizerBuffer.acquireRawPcmConsumer()
        }
        onDispose {
            if (visualizerDemandActive) {
                HardwareVisualizerBuffer.releaseRawPcmConsumer()
                AudioAnalysisEngine.releaseVisualizerConsumer()
            }
        }
    }

    LaunchedEffect(beatSensitivity, effectiveMeshCols, effectiveMeshRows, softCutSeconds, budget, viewRef) {
        viewRef?.applyRenderBudget(budget)
        viewRef?.applyEngineTuning(
            beatSensitivity = beatSensitivity,
            meshCols = effectiveMeshCols,
            meshRows = effectiveMeshRows,
            softCutSeconds = softCutSeconds
        )
    }

    // Inspect, sanitize, and load .milk file text completely off the GL/Main threads
    LaunchedEffect(presetPath, presetContent) {
        if (!ProjectMNative.isLoaded) {
            nativeFailed = true
            onFallbackRequired()
            return@LaunchedEffect
        }

        val (result, resolvedPreferredPath) = withContext(Dispatchers.IO) {
            val validated = MilkdropPresetValidator.validateAndSanitize(context, presetPath, presetContent)
            val preferred = when (validated) {
                is PresetValidationResult.Valid -> presetPath?.takeIf { p ->
                    runCatching { java.io.File(p).let { f -> f.exists() && f.canRead() } }.getOrDefault(false)
                } ?: validated.sanitizedFile?.absolutePath
                is PresetValidationResult.Invalid -> null
            }
            validated to preferred
        }
        validationResult = result
        validatedPreferredPath = resolvedPreferredPath

        when (result) {
            is PresetValidationResult.Valid -> {
                nativeFailed = false
                failureDetail = null
            }
            is PresetValidationResult.Invalid -> {
                Log.w("ProjectMVisualizer", "Preset rejected by validator (${result.reason}); native projectM cannot render this preset")
                failureDetail = result.reason
                MilkdropFailedPresetStore.markFailed(context, presetPath, result.reason)
                ProjectMNative.presetEvents.tryEmit(
                    PresetLoadEvent(name = presetName, ok = false, message = result.reason, path = presetPath)
                )
                nativeFailed = true
                onFallbackRequired()
            }
        }
    }

    // Single authoritative preset loader: waits for both view attachment handle and validated preset,
    // preventing duplicate/unvalidated setPreset races between factory and validation coroutines.
    LaunchedEffect(viewRef, validationResult, budget.isReducedMotion) {
        val v = viewRef ?: return@LaunchedEffect
        val valid = validationResult as? PresetValidationResult.Valid ?: return@LaunchedEffect
        val preferredPath = validatedPreferredPath ?: valid.sanitizedFile?.absolutePath
        val loadedText = valid.sanitizedContent ?: presetContent
        val useSmooth = smoothPresetTransition && hasLoadedOnceOnView && !budget.isReducedMotion
        hasLoadedOnceOnView = true
        v.setPreset(preferredPath, loadedText, smooth = useSmooth)
    }

    LaunchedEffect(isPlaying, budget, viewRef, isGlSuspended) {
        val view = viewRef ?: return@LaunchedEffect
        view.applyRenderBudget(budget)
        view.setHostSuspended(isGlSuspended)
        view.setPlaybackActive(isPlaying && !isGlSuspended && budget.effectivePerformanceMode != "disabled")
    }

    DisposableEffect(lifecycleOwner, viewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> viewRef?.onPause()
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> viewRef?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    if (ProjectMNative.isLoaded && !nativeFailed) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                ProjectMGLSurfaceView(ctx).also {
                    viewRef = it
                    it.applyRenderBudget(budget)
                    it.setHostSuspended(isGlSuspended)
                    it.setPlaybackActive(isPlaying && !isGlSuspended && budget.effectivePerformanceMode != "disabled")
                    it.onNativeFailureCallback = {
                        Log.w("ProjectMVisualizer", "Native projectM runtime error on preset=$presetPath")
                        nativeFailed = true
                        onFallbackRequired()
                    }
                    it.onPresetErrorCallback = { err ->
                        Log.w("ProjectMVisualizer", "Preset error reported: $err; continuing with hardware-safe MilkDrop preset")
                    }
                    if (!isGlSuspended) {
                        it.onResume()
                    }
                }
            },
            update = { view ->
                view.applyRenderBudget(budget)
                view.setHostSuspended(isGlSuspended)
                view.setPlaybackActive(isPlaying && !isGlSuspended && budget.effectivePerformanceMode != "disabled")
            }
        )

        DisposableEffect(Unit) {
            onDispose {
                val v = viewRef
                viewRef = null
                try {
                    v?.preserveEGLContextOnPause = false
                    v?.destroy()
                } catch (t: Throwable) {
                    if (t is VirtualMachineError || t is LinkageError) throw t
                    Log.w("ProjectMVisualizer", "Dispose error: ${t.message}")
                }
            }
        }
    } else if (allowGpuFallback) {
        val reusableTelemetry = remember { AudioTelemetrySnapshot() }
        val reusableSnapshot = remember { VisualizerSnapshot.createScratch() }
        val reusableAudioState = remember { VisualizationState.createScratch() }
        val resolvedFallbackPresetIR = presetIR ?: remember { MilkdropPresetLibrary.getPresetIRById(1) }
        MilkdropGpuCanvas(
            presetIR = resolvedFallbackPresetIR,
            modifier = modifier,
            isPlaying = isPlaying,
            performanceMode = performanceMode,
            fpsLimit = fpsLimit,
            telemetryProvider = {
                HardwareVisualizerBuffer.readSnapshotInto(reusableSnapshot)
                AudioAnalysisEngine.readVisualizationStateInto(reusableAudioState)
                val bands = reusableAudioState.frequencyBands
                reusableTelemetry.bass = if (isPlaying) bands.bass else 0.1f
                reusableTelemetry.mid = if (isPlaying) bands.mid else 0.1f
                reusableTelemetry.treb = if (isPlaying) bands.treble else 0.1f
                reusableTelemetry.bassAtt = if (isPlaying) bands.bass * 0.95f else 0.1f
                reusableTelemetry.midAtt = if (isPlaying) bands.mid * 0.95f else 0.1f
                reusableTelemetry.trebAtt = if (isPlaying) bands.treble * 0.95f else 0.1f
                val activeWaveform = if (reusableAudioState.waveform.isNotEmpty()) reusableAudioState.waveform else reusableSnapshot.waveform
                reusableTelemetry.waveformLeft = activeWaveform
                reusableTelemetry.waveformRight = activeWaveform
                reusableTelemetry
            }
        )
    } else {
        ProjectMUnavailablePlaceholder(
            presetName = presetName,
            detailMessage = failureDetail,
            modifier = modifier
        )
    }
}
