package com.anuj.obsidian.ui.visualizer

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Looper
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.ui.animation.hardwareAccelerated
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * =========================================================================================
 * OBSIDIAN HARDWARE MILKDROP GPU VIEW (GLSurfaceView Compose Wrapper)
 * =========================================================================================
 * Bridges the OpenGL ES 2.0/3.0 MilkdropGpuRenderer into Jetpack Compose with zero overhead,
 * Choreographer-paced RENDERMODE_WHEN_DIRTY rendering, internal FBO resolution scaling, and
 * automatic fallback to the 2D Compose Canvas renderer if OpenGL ES context/FBO init fails.
 * =========================================================================================
 */
@SuppressLint("ViewConstructor")
class MilkdropGLSurfaceView(
    context: Context,
    val renderer: MilkdropGpuRenderer = MilkdropGpuRenderer()
) : GLSurfaceView(context), GLSurfaceView.Renderer {

    @Volatile
    private var audioTelemetryProvider: (() -> AudioTelemetrySnapshot)? = null
    private var targetSurfaceWidth = 512
    private var targetSurfaceHeight = 512
    @Volatile private var currentRenderContinuously = true
    @Volatile private var isGlPaused = false
    @Volatile private var isReleased = false

    @Volatile
    private var maxEdgePx = 720f
    @Volatile
    private var targetMinFrameNanos = 1_000_000_000L / 60L
    @Volatile
    private var targetFps = 60
    @Volatile
    private var allowTransitions = true
    private var lastChoreographerNanos = 0L
    private var frameLoopScheduled = false
    private var consecutiveGlFailures = 0

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!frameLoopScheduled || isReleased || isGlPaused || !currentRenderContinuously) {
                frameLoopScheduled = false
                return
            }
            val motionThrottleMinNanos = if (
                DevicePerformanceManager.isListScrollingActive ||
                DevicePerformanceManager.isSheetAnimatingActive
            ) 50_000_000L else 0L
            val minInterval = maxOf(targetMinFrameNanos, motionThrottleMinNanos)
            if (minInterval <= 0L || lastChoreographerNanos == 0L ||
                frameTimeNanos - lastChoreographerNanos >= minInterval - 2_000_000L
            ) {
                lastChoreographerNanos = frameTimeNanos
                requestRender()
            }
            if (frameLoopScheduled && !isReleased && !isGlPaused && currentRenderContinuously) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                frameLoopScheduled = false
            }
        }
    }

    var onGlFailureCallback: (() -> Unit)? = null

    init {
        DevicePerformanceManager.initialize(context)
        val glesVersion = detectSupportedGlesVersion(context)
        setEGLContextClientVersion(glesVersion)
        setEGLConfigChooser(ResilientEglConfigChooser("MilkdropGLSurfaceView"))
        setEGLContextFactory(
            ResilientEglContextFactory(
                preferredVersion = glesVersion,
                tag = "MilkdropGLSurfaceView",
                onContextCreationFailed = {
                    post { onGlFailureCallback?.invoke() }
                }
            )
        )
        setEGLWindowSurfaceFactory(
            ResilientEglWindowSurfaceFactory(
                tag = "MilkdropGLSurfaceView",
                onSurfaceCreationFailed = {
                    post { onGlFailureCallback?.invoke() }
                }
            )
        )
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else post(action)
    }

    private fun startFrameLoop() {
        runOnMain {
            if (isReleased || isGlPaused || !currentRenderContinuously || !isAttachedToWindow) return@runOnMain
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
                        surface.setFrameRate(
                            fps.coerceIn(15, 120).toFloat(),
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                        )
                    }
                }
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        applySurfaceFrameRateHint(targetFps)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isReleased && !isGlPaused && currentRenderContinuously) {
            startFrameLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopFrameLoop()
        super.onDetachedFromWindow()
    }

    fun applyRenderBudget(budget: VisualizerRenderBudget) {
        renderer.applyRenderBudget(budget)
        targetMinFrameNanos = budget.minFrameNanos
        val nextFps = budget.targetFps.coerceIn(15, 120)
        if (nextFps != targetFps) {
            targetFps = nextFps
            applySurfaceFrameRateHint(nextFps)
        }
        allowTransitions = !budget.isReducedMotion &&
            budget.tier != DevicePerformanceTier.POTATO &&
            budget.effectivePerformanceMode != "minimalist"
        val newMaxEdge = budget.glMaxEdgePx
        if (kotlin.math.abs(newMaxEdge - maxEdgePx) > 1f) {
            maxEdgePx = newMaxEdge
            if (isAttachedToWindow && !isGlPaused && targetSurfaceWidth > 0 && targetSurfaceHeight > 0) {
                queueEvent {
                    runCatching { renderer.resize(targetSurfaceWidth, targetSurfaceHeight) }
                }
            }
        }
        if (budget.effectivePerformanceMode == "disabled") {
            setPlaybackActive(false)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            targetSurfaceWidth = w.coerceAtLeast(64)
            targetSurfaceHeight = h.coerceAtLeast(64)
        }
    }

    override fun onPause() {
        isGlPaused = true
        stopFrameLoop()
        super.onPause()
    }

    override fun onResume() {
        if (isReleased) return
        super.onResume()
        isGlPaused = false
        if (currentRenderContinuously && !isReleased) {
            startFrameLoop()
            requestRender()
        }
    }

    fun setPlaybackActive(active: Boolean) {
        if (currentRenderContinuously != active) {
            currentRenderContinuously = active
            if (active && !isGlPaused && !isReleased) {
                startFrameLoop()
                requestRender()
            } else {
                stopFrameLoop()
            }
        } else if (active && !isGlPaused && !isReleased && !frameLoopScheduled && isAttachedToWindow) {
            startFrameLoop()
        }
    }

    fun setTelemetryProvider(provider: () -> AudioTelemetrySnapshot) {
        audioTelemetryProvider = provider
    }

    fun loadPreset(presetIR: MilkPresetIR) {
        if (isReleased) return
        queueEvent {
            if (isReleased) return@queueEvent
            try {
                if (allowTransitions && renderer.currentPresetIR != null) {
                    val randPattern = (0..3).random()
                    renderer.startTransition(presetIR, durationSec = 3.0f, pattern = randPattern)
                } else {
                    renderer.loadPreset(presetIR)
                }
            } catch (t: Throwable) {
                android.util.Log.w("MilkdropGLSurfaceView", "loadPreset error: ${t.message}")
            }
        }
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (isReleased) return
        try {
            consecutiveGlFailures = 0
            renderer.initGL(targetSurfaceWidth.coerceAtLeast(64), targetSurfaceHeight.coerceAtLeast(64))
        } catch (t: Throwable) {
            android.util.Log.e("MilkdropGLSurfaceView", "onSurfaceCreated error: ${t.message}")
            post { onGlFailureCallback?.invoke() }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        if (isReleased) return
        try {
            val safeW = w.coerceAtLeast(64)
            val safeH = h.coerceAtLeast(64)
            targetSurfaceWidth = safeW
            targetSurfaceHeight = safeH
            renderer.resize(safeW, safeH)
        } catch (t: Throwable) {
            android.util.Log.e("MilkdropGLSurfaceView", "onSurfaceChanged error: ${t.message}")
        }
    }

    private val defaultTelemetry = AudioTelemetrySnapshot(1f, 1f, 1f, 1f, 1f, 1f)

    override fun onDrawFrame(gl: GL10?) {
        if (isReleased) return
        try {
            val telemetry = audioTelemetryProvider?.invoke() ?: defaultTelemetry
            renderer.renderFrame(
                bass = telemetry.bass,
                mid = telemetry.mid,
                treb = telemetry.treb,
                bassAtt = telemetry.bassAtt,
                midAtt = telemetry.midAtt,
                trebAtt = telemetry.trebAtt,
                audioWaveformLeft = telemetry.waveformLeft,
                audioWaveformRight = telemetry.waveformRight
            )
            val rt = renderer.currentRuntime
            if (rt != null && !rt.hasValidFramebuffers) {
                consecutiveGlFailures++
                if (consecutiveGlFailures > 4) {
                    post { onGlFailureCallback?.invoke() }
                }
            } else {
                consecutiveGlFailures = 0
            }
        } catch (t: Throwable) {
            consecutiveGlFailures++
            android.util.Log.w("MilkdropGLSurfaceView", "renderFrame notice: ${t.message}")
            if (consecutiveGlFailures > 4) {
                post { onGlFailureCallback?.invoke() }
            }
        }
    }

    fun releaseAndPause() {
        isReleased = true
        stopFrameLoop()
        audioTelemetryProvider = null
        onGlFailureCallback = null
        if (isAttachedToWindow && !isGlPaused) {
            queueEvent {
                try {
                    renderer.release()
                } catch (t: Throwable) {
                    android.util.Log.w("MilkdropGLSurfaceView", "release notice: ${t.message}")
                } finally {
                    post {
                        runCatching { super.onPause() }
                    }
                }
            }
        } else {
            runCatching { super.onPause() }
        }
    }

    fun release() {
        isReleased = true
        stopFrameLoop()
        queueEvent {
            try {
                renderer.release()
            } catch (t: Throwable) {
                android.util.Log.w("MilkdropGLSurfaceView", "release notice: ${t.message}")
            }
        }
    }
}

class AudioTelemetrySnapshot(
    var bass: Float = 0.1f,
    var mid: Float = 0.1f,
    var treb: Float = 0.1f,
    var bassAtt: Float = 0.1f,
    var midAtt: Float = 0.1f,
    var trebAtt: Float = 0.1f,
    var waveformLeft: FloatArray? = null,
    var waveformRight: FloatArray? = null
)

/**
 * Hardware-accelerated TextureView OpenGL ES 2.0/3.0 host for MilkdropGpuRenderer.
 * Uses Choreographer VSYNC ticks on the main thread to signal the GL render thread so frames
 * are strictly phase-locked to display VSYNC with zero sleep-based pacing.
 */
@SuppressLint("ViewConstructor")
class MilkdropGLTextureView(
    context: Context,
    val renderer: MilkdropGpuRenderer = MilkdropGpuRenderer()
) : android.view.TextureView(context), android.view.TextureView.SurfaceTextureListener {

    @Volatile private var audioTelemetryProvider: (() -> AudioTelemetrySnapshot)? = null
    @Volatile private var targetSurfaceWidth = 512
    @Volatile private var targetSurfaceHeight = 512
    @Volatile private var currentRenderContinuously = true
    @Volatile private var isGlPaused = false
    @Volatile private var isReleased = false
    @Volatile private var maxEdgePx = 720f
    @Volatile private var targetMinFrameNanos = 1_000_000_000L / 60L
    @Volatile private var allowTransitions = true
    @Volatile private var pendingPresetIR: MilkPresetIR? = null

    private var lastChoreographerNanos = 0L
    @Volatile private var frameLoopScheduled = false

    var onGlFailureCallback: (() -> Unit)? = null

    internal interface RenderDriverHook {
        fun initGL(width: Int, height: Int)
        fun resize(width: Int, height: Int)
        fun loadPreset(presetIR: MilkPresetIR)
        fun renderFrame(telemetry: AudioTelemetrySnapshot)
        fun release()
    }

    internal interface EglBridge {
        fun initializeAndMakeCurrent(
            context: Context,
            surfaceTexture: android.graphics.SurfaceTexture
        ): Boolean
        fun swapBuffers(): Boolean
        fun teardown()
    }

    private class AndroidEgl10Bridge : EglBridge {
        private var egl: javax.microedition.khronos.egl.EGL10? = null
        private var display: javax.microedition.khronos.egl.EGLDisplay? = null
        private var contextFactory: ResilientEglContextFactory? = null
        private var eglContext: javax.microedition.khronos.egl.EGLContext = javax.microedition.khronos.egl.EGL10.EGL_NO_CONTEXT
        private var surfaceFactory: ResilientEglWindowSurfaceFactory? = null
        private var eglSurface: javax.microedition.khronos.egl.EGLSurface = javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE

        override fun initializeAndMakeCurrent(
            context: Context,
            surfaceTexture: android.graphics.SurfaceTexture
        ): Boolean {
            val eglLocal = javax.microedition.khronos.egl.EGLContext.getEGL() as? javax.microedition.khronos.egl.EGL10
                ?: return false
            egl = eglLocal

            val displayLocal = eglLocal.eglGetDisplay(javax.microedition.khronos.egl.EGL10.EGL_DEFAULT_DISPLAY)
            if (displayLocal == null || displayLocal == javax.microedition.khronos.egl.EGL10.EGL_NO_DISPLAY) {
                return false
            }
            display = displayLocal

            val version = IntArray(2)
            if (!eglLocal.eglInitialize(displayLocal, version)) {
                return false
            }

            val config = ResilientEglConfigChooser("MilkdropGLTextureView").chooseConfig(eglLocal, displayLocal)
            val glesVersion = detectSupportedGlesVersion(context)
            val ctxFactory = ResilientEglContextFactory(
                preferredVersion = glesVersion,
                tag = "MilkdropGLTextureView"
            )
            contextFactory = ctxFactory
            val ctxLocal = ctxFactory.createContext(eglLocal, displayLocal, config)
            if (ctxLocal == javax.microedition.khronos.egl.EGL10.EGL_NO_CONTEXT) {
                return false
            }
            eglContext = ctxLocal

            val surfFactory = ResilientEglWindowSurfaceFactory("MilkdropGLTextureView")
            surfaceFactory = surfFactory
            val surfLocal = surfFactory.createWindowSurface(eglLocal, displayLocal, config, surfaceTexture)
            if (surfLocal == javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE) {
                return false
            }
            eglSurface = surfLocal

            return eglLocal.eglMakeCurrent(displayLocal, surfLocal, surfLocal, ctxLocal)
        }

        override fun swapBuffers(): Boolean {
            val eglLocal = egl ?: return false
            val displayLocal = display ?: return false
            if (eglSurface == javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE) return false
            return eglLocal.eglSwapBuffers(displayLocal, eglSurface)
        }

        override fun teardown() {
            val eglFinal = egl
            val displayFinal = display
            if (eglFinal != null && displayFinal != null && displayFinal != javax.microedition.khronos.egl.EGL10.EGL_NO_DISPLAY) {
                runCatching {
                    eglFinal.eglMakeCurrent(
                        displayFinal,
                        javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE,
                        javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE,
                        javax.microedition.khronos.egl.EGL10.EGL_NO_CONTEXT
                    )
                }
                if (eglSurface != javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE) {
                    runCatching { surfaceFactory?.destroySurface(eglFinal, displayFinal, eglSurface) }
                    eglSurface = javax.microedition.khronos.egl.EGL10.EGL_NO_SURFACE
                }
                if (eglContext != javax.microedition.khronos.egl.EGL10.EGL_NO_CONTEXT) {
                    runCatching { contextFactory?.destroyContext(eglFinal, displayFinal, eglContext) }
                    eglContext = javax.microedition.khronos.egl.EGL10.EGL_NO_CONTEXT
                }
                // Never call eglTerminate on EGL_DEFAULT_DISPLAY: Android HWUI/Compose shares it process-wide.
            }
        }
    }

    internal var eglBridgeFactory: () -> EglBridge = { AndroidEgl10Bridge() }
    internal var renderDriverHook: RenderDriverHook? = null

    internal fun activeRenderThreadForTesting(): Thread? = renderThread

    @Volatile private var renderThread: RenderThread? = null
    private val mainHandler = android.os.Handler(Looper.getMainLooper())
    private val defaultTelemetry = AudioTelemetrySnapshot(0.18f, 0.15f, 0.12f, 0.16f, 0.14f, 0.11f)

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!frameLoopScheduled || isReleased || isGlPaused || !currentRenderContinuously || renderThread == null) {
                frameLoopScheduled = false
                return
            }
            val motionThrottleNanos = if (
                DevicePerformanceManager.isListScrollingActive ||
                DevicePerformanceManager.isSheetAnimatingActive
            ) 50_000_000L else 0L
            val minInterval = maxOf(targetMinFrameNanos.coerceAtLeast(16_666_667L), motionThrottleNanos)
            if (lastChoreographerNanos == 0L ||
                frameTimeNanos - lastChoreographerNanos >= minInterval - 2_000_000L
            ) {
                lastChoreographerNanos = frameTimeNanos
                renderThread?.signalVsyncFrame()
            }
            if (frameLoopScheduled && !isReleased && !isGlPaused && currentRenderContinuously && renderThread != null) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                frameLoopScheduled = false
            }
        }
    }

    init {
        DevicePerformanceManager.initialize(context)
        isOpaque = false
        setLayerType(LAYER_TYPE_HARDWARE, null)
        surfaceTextureListener = this
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private fun startFrameLoop() {
        runOnMain {
            if (isReleased || isGlPaused || !currentRenderContinuously || renderThread == null) return@runOnMain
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isReleased && !isGlPaused && currentRenderContinuously && renderThread != null) {
            startFrameLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopFrameLoop()
        super.onDetachedFromWindow()
    }

    fun applyRenderBudget(budget: VisualizerRenderBudget) {
        renderer.applyRenderBudget(budget)
        targetMinFrameNanos = budget.minFrameNanos
        allowTransitions = !budget.isReducedMotion &&
            budget.tier != DevicePerformanceTier.POTATO &&
            budget.effectivePerformanceMode != "minimalist"
        maxEdgePx = budget.glMaxEdgePx
        if (budget.effectivePerformanceMode == "disabled") {
            setPlaybackActive(false)
        }
        renderThread?.signalVsyncFrame()
    }

    fun setPlaybackActive(active: Boolean) {
        if (currentRenderContinuously != active) {
            currentRenderContinuously = active
            if (active && !isGlPaused && !isReleased) {
                startFrameLoop()
                renderThread?.signalVsyncFrame()
            } else {
                stopFrameLoop()
            }
        } else if (active && !isGlPaused && !isReleased && !frameLoopScheduled && renderThread != null) {
            startFrameLoop()
        }
    }

    fun setTelemetryProvider(provider: () -> AudioTelemetrySnapshot) {
        audioTelemetryProvider = provider
    }

    fun loadPreset(presetIR: MilkPresetIR) {
        pendingPresetIR = presetIR
        renderThread?.signalVsyncFrame()
    }

    fun onPause() {
        isGlPaused = true
        stopFrameLoop()
        renderThread?.notifyWake()
    }

    fun onResume() {
        if (isReleased) return
        isGlPaused = false
        if (currentRenderContinuously && !isReleased && renderThread != null) {
            startFrameLoop()
            renderThread?.signalVsyncFrame()
        }
    }

    fun releaseAndPause() {
        isReleased = true
        isGlPaused = true
        stopFrameLoop()
        audioTelemetryProvider = null
        onGlFailureCallback = null
        stopRenderThread()
    }

    fun release() {
        isReleased = true
        stopFrameLoop()
        stopRenderThread()
    }

    override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
        if (isReleased) return
        targetSurfaceWidth = width.coerceAtLeast(64)
        targetSurfaceHeight = height.coerceAtLeast(64)
        startRenderThread(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
        targetSurfaceWidth = width.coerceAtLeast(64)
        targetSurfaceHeight = height.coerceAtLeast(64)
        renderThread?.notifyResize(targetSurfaceWidth, targetSurfaceHeight)
    }

    override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
        stopFrameLoop()
        val thread = renderThread
        val exited = stopRenderThread(waitMs = 150L)
        if (!exited && thread != null) {
            // Keep SurfaceTexture alive until RenderThread finishes eglDestroySurface so libEGL never hits UAF
            thread.markReleaseSurfaceTextureOnExit()
            return false
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) = Unit

    private fun startRenderThread(surfaceTexture: android.graphics.SurfaceTexture) {
        if (isReleased) return
        stopRenderThread(waitMs = 150L)
        val thread = RenderThread(surfaceTexture)
        renderThread = thread
        thread.start()
        if (!isReleased && !isGlPaused && currentRenderContinuously) {
            startFrameLoop()
        }
    }

    private fun stopRenderThread(waitMs: Long = 150L): Boolean {
        val thread = renderThread ?: return true
        renderThread = null
        thread.requestStop()
        if (Thread.currentThread() !== thread) {
            try {
                thread.join(waitMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return !thread.isAlive
        }
        return true
    }

    private inner class RenderThread(
        private val surfaceTexture: android.graphics.SurfaceTexture
    ) : Thread("ObsidianMilkdropGLThread") {
        private val lock = Object()
        private val releaseSurfaceTextureOnExit = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile private var running = true
        @Volatile private var sizeChanged = true
        private var frameRequested = true

        fun markReleaseSurfaceTextureOnExit() {
            releaseSurfaceTextureOnExit.set(true)
        }

        fun signalVsyncFrame() {
            synchronized(lock) {
                frameRequested = true
                lock.notifyAll()
            }
        }

        fun notifyWake() {
            synchronized(lock) {
                lock.notifyAll()
            }
        }

        fun notifyResize(w: Int, h: Int) {
            synchronized(lock) {
                sizeChanged = true
                frameRequested = true
                lock.notifyAll()
            }
        }

        fun requestStop() {
            synchronized(lock) {
                running = false
                lock.notifyAll()
            }
        }

        override fun run() {
            val eglBridge = eglBridgeFactory.invoke()
            var rendererInitialized = false

            try {
                if (!eglBridge.initializeAndMakeCurrent(context, surfaceTexture)) {
                    mainHandler.post { onGlFailureCallback?.invoke() }
                    return
                }

                val driverHook = renderDriverHook
                val initW = targetSurfaceWidth.coerceAtLeast(64)
                val initH = targetSurfaceHeight.coerceAtLeast(64)
                if (driverHook != null) {
                    driverHook.initGL(initW, initH)
                } else {
                    renderer.initGL(initW, initH)
                }
                rendererInitialized = true
                pendingPresetIR?.let { ir ->
                    if (driverHook != null) driverHook.loadPreset(ir) else renderer.loadPreset(ir)
                    pendingPresetIR = null
                }

                var consecutiveFailures = 0
                var lastAppliedPreset: MilkPresetIR? = renderer.currentPresetIR

                while (running && !isInterrupted) {
                    synchronized(lock) {
                        while (running && (isGlPaused || !frameRequested)) {
                            try {
                                lock.wait()
                            } catch (e: InterruptedException) {
                                // Exit cleanly on interruption; continuing while interrupted would cause a 100% CPU busy loop
                                running = false
                                Thread.currentThread().interrupt()
                                android.util.Log.d("MilkdropGpuView", "GL wait interrupted; exiting render loop cleanly: ${e.message}")
                                break
                            }
                        }
                        frameRequested = false
                    }
                    if (!running || isInterrupted) break

                    if (sizeChanged) {
                        sizeChanged = false
                        val w = targetSurfaceWidth.coerceAtLeast(64)
                        val h = targetSurfaceHeight.coerceAtLeast(64)
                        runCatching {
                            if (driverHook != null) driverHook.resize(w, h) else renderer.resize(w, h)
                        }
                    }

                    val nextPreset = pendingPresetIR
                    if (nextPreset != null && nextPreset !== lastAppliedPreset) {
                        pendingPresetIR = null
                        lastAppliedPreset = nextPreset
                        runCatching {
                            if (driverHook != null) {
                                driverHook.loadPreset(nextPreset)
                            } else if (allowTransitions && renderer.currentPresetIR != null) {
                                renderer.startTransition(nextPreset, durationSec = 2.5f, pattern = (0..3).random())
                            } else {
                                renderer.loadPreset(nextPreset)
                            }
                        }
                    }

                    try {
                        val telemetry = audioTelemetryProvider?.invoke() ?: defaultTelemetry
                        if (driverHook != null) {
                            driverHook.renderFrame(telemetry)
                        } else {
                            renderer.renderFrame(
                                bass = telemetry.bass,
                                mid = telemetry.mid,
                                treb = telemetry.treb,
                                bassAtt = telemetry.bassAtt,
                                midAtt = telemetry.midAtt,
                                trebAtt = telemetry.trebAtt,
                                audioWaveformLeft = telemetry.waveformLeft,
                                audioWaveformRight = telemetry.waveformRight
                            )
                        }
                        val rt = renderer.currentRuntime
                        if (driverHook == null && rt != null && !rt.hasValidFramebuffers) {
                            consecutiveFailures++
                            if (consecutiveFailures > 5) {
                                mainHandler.post { onGlFailureCallback?.invoke() }
                                break
                            }
                        } else {
                            consecutiveFailures = 0
                        }
                        eglBridge.swapBuffers()
                    } catch (t: Throwable) {
                        if (t is VirtualMachineError || t is LinkageError) throw t
                        android.util.Log.w("MilkdropGpuView", "GL renderFrame warning: ${t.message}")
                        consecutiveFailures++
                        if (consecutiveFailures > 5) {
                            mainHandler.post { onGlFailureCallback?.invoke() }
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                android.util.Log.e("MilkdropGpuView", "GL thread initialization/runtime failure: ${t.message}", t)
                com.anuj.obsidian.ObsidianCrashLogger.logException(t, "MilkdropGpuView.RenderThread")
                mainHandler.post { onGlFailureCallback?.invoke() }
            } finally {
                frameLoopScheduled = false
                if (renderThread === this) {
                    renderThread = null
                }
                if (rendererInitialized) {
                    runCatching {
                        val driverHook = renderDriverHook
                        if (driverHook != null) driverHook.release() else renderer.release()
                    }
                }
                runCatching { eglBridge.teardown() }
                if (releaseSurfaceTextureOnExit.get()) {
                    runCatching { surfaceTexture.release() }
                }
                stopFrameLoop()
            }
        }
    }
}

/**
 * Jetpack Compose Composable hosting the hardware MilkDrop GPU View with automatic fallback
 * to the 2D Compose Canvas visualizer if the device GPU driver cannot initialize OpenGL ES FBOs.
 */
@Composable
fun MilkdropGpuCanvas(
    presetIR: MilkPresetIR?,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    performanceMode: String = "smooth_60",
    fpsLimit: Int = 60,
    telemetryProvider: () -> AudioTelemetrySnapshot
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var glFailed by remember { mutableStateOf(false) }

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

    val effectivePresetIR = presetIR ?: remember { MilkdropPresetLibrary.getPresetIRById(1) }

    if (glFailed) {
        val scratchPad = remember { VisualizerScratchPad() }
        val fallbackPreset = remember(effectivePresetIR) {
            VisualizerLibrary.getPresetById(1)
        }
        val timeState = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(lifecycleOwner, isPlaying, budget) {
            if (!isPlaying || budget.effectivePerformanceMode == "disabled") return@LaunchedEffect
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastFrame = withFrameNanos { it }
                val minFrameNanos = budget.minFrameNanos
                while (isActive) {
                    var sleepMs = 0L
                    withFrameNanos { frameTime ->
                        val elapsed = frameTime - lastFrame
                        if (minFrameNanos == 0L || elapsed >= minFrameNanos - 1_500_000L) {
                            val dt = (elapsed / 1_000_000_000f).coerceIn(0f, 0.1f)
                            timeState.floatValue = (timeState.floatValue + dt * 16.6667f) % 10000f
                            lastFrame = frameTime
                            if (minFrameNanos > 0L) {
                                sleepMs = ((minFrameNanos - 4_000_000L) / 1_000_000L).coerceAtLeast(0L)
                            }
                        } else {
                            val remaining = minFrameNanos - elapsed
                            sleepMs = ((remaining - 3_000_000L) / 1_000_000L).coerceAtLeast(0L)
                        }
                    }
                    if (sleepMs > 0L) {
                        delay(sleepMs)
                    }
                }
            }
        }
        Canvas(
            modifier = modifier
                .fillMaxSize()
                .hardwareAccelerated()
        ) {
            renderObsidianVisualizer(
                preset = fallbackPreset,
                time = timeState.floatValue,
                isPlaying = true,
                progressFraction = 0f,
                performanceMode = budget.effectivePerformanceMode,
                alpha = 1f,
                scratchPad = scratchPad
            )
        }
        return
    }

    val glTextureView = remember {
        runCatching {
            MilkdropGLTextureView(
                context = context,
                renderer = MilkdropGpuRenderer(
                    meshGridX = budget.meshCols,
                    meshGridY = budget.meshRows
                )
            ).apply {
                onGlFailureCallback = {
                    glFailed = true
                }
                setTelemetryProvider(telemetryProvider)
                applyRenderBudget(budget)
                loadPreset(effectivePresetIR)
                setPlaybackActive(isPlaying && budget.effectivePerformanceMode != "disabled")
            }
        }.onFailure {
            glFailed = true
        }.getOrNull()
    }

    if (glTextureView == null) {
        LaunchedEffect(Unit) { glFailed = true }
        return
    }

    LaunchedEffect(effectivePresetIR) {
        glTextureView.loadPreset(effectivePresetIR)
    }

    LaunchedEffect(isPlaying, budget) {
        glTextureView.applyRenderBudget(budget)
        glTextureView.setPlaybackActive(isPlaying && budget.effectivePerformanceMode != "disabled")
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> runCatching { glTextureView.onResume() }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> runCatching { glTextureView.onPause() }
                Lifecycle.Event.ON_DESTROY -> runCatching { glTextureView.release() }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching {
                glTextureView.releaseAndPause()
            }
        }
    }

    AndroidView(
        factory = { glTextureView },
        update = { view ->
            view.onGlFailureCallback = {
                glFailed = true
            }
            view.setTelemetryProvider(telemetryProvider)
            view.applyRenderBudget(budget)
            view.setPlaybackActive(isPlaying && budget.effectivePerformanceMode != "disabled")
        },
        modifier = modifier.fillMaxSize()
    )
}
