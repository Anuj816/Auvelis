package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.ui.visualizer.ProjectMGLSurfaceView
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private class RecordingProjectMNativeBridge(
    private val simulatePcmWorkNanos: Long = 0L
) : ProjectMNative.NativeBridge {
    val initCount = AtomicInteger(0)
    val resizeCount = AtomicInteger(0)
    val renderCount = AtomicInteger(0)
    val pcmCount = AtomicInteger(0)
    val destroyCount = AtomicInteger(0)
    val loadedPresetPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val loadedPresetData: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val loadedSmoothFlags: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    private val activePcmCalls = AtomicInteger(0)
    private val activeGlCalls = AtomicInteger(0)
    private val destroying = AtomicBoolean(false)
    private val nativeAlive = AtomicBoolean(false)
    val raceViolation = AtomicReference<String?>(null)

    private fun recordViolation(msg: String) {
        raceViolation.compareAndSet(null, msg)
    }

    override fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean {
        if (destroying.get()) recordViolation("nativeInit overlapped nativeDestroy")
        activeGlCalls.incrementAndGet()
        try {
            initCount.incrementAndGet()
            nativeAlive.set(true)
            return true
        } finally {
            activeGlCalls.decrementAndGet()
        }
    }

    override fun nativeResize(width: Int, height: Int) {
        if (destroying.get()) recordViolation("nativeResize overlapped nativeDestroy")
        if (!nativeAlive.get()) recordViolation("nativeResize called while native instance not alive")
        resizeCount.incrementAndGet()
    }

    override fun nativeRender() {
        if (destroying.get()) recordViolation("nativeRender overlapped nativeDestroy")
        if (!nativeAlive.get()) recordViolation("nativeRender called while native instance not alive")
        activeGlCalls.incrementAndGet()
        try {
            renderCount.incrementAndGet()
            if (simulatePcmWorkNanos > 0L) {
                Thread.yield()
            }
        } finally {
            activeGlCalls.decrementAndGet()
        }
    }

    override fun nativeAddPcmF32(samples: FloatArray, channels: Int) {
        if (destroying.get()) recordViolation("nativeAddPcmF32 overlapped nativeDestroy")
        if (!nativeAlive.get()) recordViolation("nativeAddPcmF32 called while native instance not alive")
        activePcmCalls.incrementAndGet()
        try {
            pcmCount.incrementAndGet()
            if (simulatePcmWorkNanos > 0L) {
                val end = System.nanoTime() + simulatePcmWorkNanos
                while (System.nanoTime() < end) {
                    Thread.onSpinWait()
                }
            }
            if (destroying.get()) recordViolation("nativeDestroy started while nativeAddPcmF32 was in-flight")
        } finally {
            activePcmCalls.decrementAndGet()
        }
    }

    val texturePathCalls = AtomicInteger(0)
    val lastTextureForceFlag = AtomicBoolean(false)

    override fun nativeSetTextureSearchPaths(paths: Array<String>, force: Boolean) {
        texturePathCalls.incrementAndGet()
        lastTextureForceFlag.set(force)
    }

    override fun nativeLoadPreset(path: String, smooth: Boolean): Boolean {
        if (destroying.get()) recordViolation("nativeLoadPreset overlapped nativeDestroy")
        if (!nativeAlive.get()) recordViolation("nativeLoadPreset called while native instance not alive")
        loadedPresetPaths.add(path)
        loadedSmoothFlags.add(smooth)
        return true
    }

    override fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean {
        if (destroying.get()) recordViolation("nativeLoadPresetDataSmooth overlapped nativeDestroy")
        if (!nativeAlive.get()) recordViolation("nativeLoadPresetDataSmooth called while native instance not alive")
        loadedPresetData.add(data)
        loadedSmoothFlags.add(smooth)
        return true
    }

    override fun nativeSetBeatSensitivity(value: Float) = Unit
    override fun nativeSetMeshSize(width: Int, height: Int) = Unit
    override fun nativeSetSoftCutDuration(seconds: Double) = Unit
    override fun nativeGetLastPresetError(): String? = null

    override fun nativeDestroy() {
        if (!destroying.compareAndSet(false, true)) {
            recordViolation("Concurrent nativeDestroy re-entry")
        }
        try {
            if (activePcmCalls.get() > 0) {
                recordViolation("nativeDestroy entered while ${activePcmCalls.get()} PCM calls were active")
            }
            if (activeGlCalls.get() > 0) {
                recordViolation("nativeDestroy entered while ${activeGlCalls.get()} GL calls were active")
            }
            nativeAlive.set(false)
            destroyCount.incrementAndGet()
        } finally {
            destroying.set(false)
        }
    }
}

private class TestGlSurfaceHarness(
    var attached: Boolean = true,
    var viewportWidth: Int = 720,
    var viewportHeight: Int = 1280
) : ProjectMGLSurfaceView.GlSurfaceTestHooks {
    val eventQueue = ConcurrentLinkedQueue<Runnable>()
    val renderRequests = AtomicInteger(0)

    override fun queueEvent(action: Runnable) {
        eventQueue.add(action)
    }

    override fun requestRender() {
        renderRequests.incrementAndGet()
    }

    override fun isAttached(): Boolean = attached

    override fun queryViewport(outViewport: IntArray): Boolean {
        outViewport[0] = 0
        outViewport[1] = 0
        outViewport[2] = viewportWidth
        outViewport[3] = viewportHeight
        return true
    }

    fun drainQueue(): Int {
        var count = 0
        while (true) {
            val next = eventQueue.poll() ?: break
            next.run()
            count++
        }
        return count
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProjectMLifecycleRegressionTest {

    private lateinit var context: Context
    private lateinit var bridge: RecordingProjectMNativeBridge

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ProjectMNative.resetSessionsForTesting()
        bridge = RecordingProjectMNativeBridge()
        ProjectMNative.nativeBridgeOverride = bridge
        ProjectMNative.isLoadedOverrideForTesting = true
        ProjectMGLSurfaceView.skipGlSurfaceSetupForTesting = true
    }

    @After
    fun tearDown() {
        ProjectMGLSurfaceView.skipGlSurfaceSetupForTesting = false
        ProjectMNative.resetSessionsForTesting()
    }

    private fun createManagedView(): Pair<ProjectMGLSurfaceView, TestGlSurfaceHarness> {
        val view = ProjectMGLSurfaceView(context)
        val harness = TestGlSurfaceHarness(attached = false)
        view.glSurfaceHooksForTesting = harness
        return view to harness
    }

    @Test
    fun `detach and reattach of same ProjectMGLSurfaceView releases native GL resources without invalidating view`() {
        val (view, harness) = createManagedView()
        val sessionId = view.sessionIdForTesting()
        val presetA = "[preset00]\nfDecay=0.98\n// presetA\n"

        // Initial attach + EGL surface creation + preset load + render
        harness.attached = true
        view.dispatchAttachedForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.setPreset(path = null, data = presetA, smooth = false)
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlSurfaceChangedForTesting(720, 1280)
        harness.drainQueue()
        view.dispatchGlDrawFrameForTesting()

        assertTrue(view.isRendererInitializedForTesting())
        assertTrue(ProjectMNative.isNativeInitialized)
        assertTrue(ProjectMNative.isSessionActive(sessionId))
        assertEquals(1, bridge.initCount.get())
        assertEquals(1, bridge.renderCount.get())
        assertEquals(listOf(presetA), bridge.loadedPresetData)

        // Temporary detach (e.g. view moved or detached without permanent destroy())
        view.dispatchSurfaceDestroyedForTesting()
        harness.drainQueue() // Simulates AOSP GLThread draining mEventQueue before EGL teardown
        harness.attached = false
        view.dispatchDetachedForTesting()

        assertFalse("Temporary detach must tear down native GL instance", ProjectMNative.isNativeInitialized)
        assertFalse("Temporary detach must reset renderer initialized state", view.isRendererInitializedForTesting())
        assertEquals(1, bridge.destroyCount.get())
        assertEquals("Temporary detach must yield active ownership", 0, ProjectMNative.activeSessionIdForTesting())
        assertEquals(0, ProjectMNative.attachedSessionCountForTesting())
        assertTrue("Temporary detach must keep session live for reattach", ProjectMNative.isSessionLiveForTesting(sessionId))
        assertEquals("Temporary detach must NOT permanently unregister session", 0, ProjectMNative.totalSessionUnregistrationsForTesting())

        // Reattach the EXACT SAME view instance and recreate EGL context/surface
        harness.attached = true
        view.dispatchAttachedForTesting()
        assertTrue("Reattached view must regain active session ownership", ProjectMNative.isSessionActive(sessionId))
        assertEquals(1, ProjectMNative.attachedSessionCountForTesting())

        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlSurfaceChangedForTesting(720, 1280)
        view.dispatchGlDrawFrameForTesting()

        assertTrue("Reattached view must re-initialize renderer on recreated EGL context", view.isRendererInitializedForTesting())
        assertTrue(ProjectMNative.isNativeInitialized)
        assertEquals(2, bridge.initCount.get())
        assertEquals(2, bridge.renderCount.get())
        assertEquals("Active preset must reload cleanly after reattach", 2, bridge.loadedPresetData.size)
        assertEquals(presetA, bridge.loadedPresetData.last())

        // Permanent destruction unregisters exactly once
        view.destroy()
        harness.drainQueue()
        harness.attached = false
        view.dispatchDetachedForTesting()

        assertFalse(ProjectMNative.isNativeInitialized)
        assertFalse(ProjectMNative.isSessionLiveForTesting(sessionId))
        assertEquals(2, bridge.destroyCount.get())
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
    }

    @Test
    fun `temporary surfaceDestroyed releases native GL resources in active and paused states while keeping view reusable`() {
        val (view, harness) = createManagedView()
        val sessionId = view.sessionIdForTesting()
        val preset = "[preset00]\nfDecay=0.97\n// surface_cycle\n"

        harness.attached = true
        view.dispatchAttachedForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.setPreset(path = null, data = preset, smooth = false)
        view.dispatchGlSurfaceCreatedForTesting()
        harness.drainQueue()
        view.dispatchGlDrawFrameForTesting()
        assertEquals(1, bridge.initCount.get())
        assertEquals(1, bridge.renderCount.get())

        // Case 1: Active surfaceDestroyed -> trailing draw/PCM blocked -> surfaceCreated recovers
        view.dispatchSurfaceDestroyedForTesting()
        // A trailing onDrawFrame or addPcm racing before GL queue drains must NOT re-init or push PCM
        view.dispatchGlDrawFrameForTesting()
        view.addPcm(floatArrayOf(0.25f, -0.25f), 2)
        assertEquals("Trailing draw during surface teardown must not call nativeInit", 1, bridge.initCount.get())
        assertEquals("Trailing draw during surface teardown must not render", 1, bridge.renderCount.get())
        assertEquals("Trailing PCM during surface teardown must be ignored", 0, bridge.pcmCount.get())

        harness.drainQueue()
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(1, bridge.destroyCount.get())
        assertTrue("Temporary surfaceDestroyed must keep session active", ProjectMNative.isSessionActive(sessionId))
        assertEquals(0, ProjectMNative.totalSessionUnregistrationsForTesting())

        // Surface recreated (new EGLContext)
        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlDrawFrameForTesting()
        assertTrue(ProjectMNative.isNativeInitialized)
        assertTrue(view.isRendererInitializedForTesting())
        assertEquals(2, bridge.initCount.get())
        assertEquals(2, bridge.renderCount.get())
        assertEquals(2, bridge.loadedPresetData.size)

        // Case 2: ON_PAUSE precedes ON_STOP/surfaceDestroyed (isGlPaused == true)
        view.dispatchPauseForTesting()
        view.dispatchSurfaceDestroyedForTesting()

        assertFalse("Paused surfaceDestroyed must still release native state immediately", ProjectMNative.isNativeInitialized)
        assertFalse(view.isRendererInitializedForTesting())
        assertEquals(2, bridge.destroyCount.get())
        assertTrue("Paused surfaceDestroyed must keep session active for ON_RESUME", ProjectMNative.isSessionActive(sessionId))
        assertEquals(0, ProjectMNative.totalSessionUnregistrationsForTesting())

        // Resume + surfaceCreated recovers cleanly
        view.dispatchResumeForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlDrawFrameForTesting()
        assertTrue(ProjectMNative.isNativeInitialized)
        assertEquals(3, bridge.initCount.get())
        assertEquals(3, bridge.renderCount.get())

        view.destroy()
        harness.drainQueue()
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
    }

    @Test
    fun `permanent destroy unregisters session exactly once across all destroy and detach orderings`() {
        // Ordering A: destroy() while attached -> GL queue runs -> onDetachedFromWindow() -> duplicate destroy()
        val (viewA, harnessA) = createManagedView()
        val idA = viewA.sessionIdForTesting()
        harnessA.attached = true
        viewA.dispatchAttachedForTesting()
        viewA.dispatchSurfaceCreatedForTesting()
        viewA.dispatchGlSurfaceCreatedForTesting()

        viewA.destroy()
        harnessA.drainQueue()
        harnessA.attached = false
        viewA.dispatchDetachedForTesting()
        viewA.destroy()
        assertFalse(ProjectMNative.destroySession(idA))
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertEquals(1, bridge.destroyCount.get())

        // Ordering B: destroy() queues GL event -> onDetachedFromWindow() runs BEFORE queue drains -> queue runs later
        val (viewB, harnessB) = createManagedView()
        val idB = viewB.sessionIdForTesting()
        harnessB.attached = true
        viewB.dispatchAttachedForTesting()
        viewB.dispatchSurfaceCreatedForTesting()
        viewB.dispatchGlSurfaceCreatedForTesting()

        viewB.destroy()
        harnessB.attached = false
        viewB.dispatchDetachedForTesting() // Runs fallback unregisterSessionOnce()
        harnessB.drainQueue()              // Queued unregisterSessionOnce() must be a no-op
        assertFalse(ProjectMNative.destroySession(idB))
        assertEquals(2, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertEquals(2, bridge.destroyCount.get())

        // Ordering C: onDetachedFromWindow() first -> destroy() -> duplicate destroy() -> attempted reattach blocked
        val (viewC, harnessC) = createManagedView()
        val idC = viewC.sessionIdForTesting()
        harnessC.attached = true
        viewC.dispatchAttachedForTesting()
        viewC.dispatchSurfaceCreatedForTesting()
        viewC.dispatchGlSurfaceCreatedForTesting()

        harnessC.attached = false
        viewC.dispatchDetachedForTesting()
        assertEquals("Temporary detach must not count as permanent unregistration", 2, ProjectMNative.totalSessionUnregistrationsForTesting())
        viewC.destroy()
        viewC.destroy()
        assertEquals(3, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertEquals(3, bridge.destroyCount.get())

        // Attempting to reattach or render a permanently destroyed view must remain a no-op
        harnessC.attached = true
        viewC.dispatchAttachedForTesting()
        viewC.dispatchSurfaceCreatedForTesting()
        viewC.dispatchGlSurfaceCreatedForTesting()
        viewC.dispatchGlDrawFrameForTesting()
        assertFalse(ProjectMNative.isSessionActive(idC))
        assertFalse(ProjectMNative.isSessionLiveForTesting(idC))
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(3, bridge.initCount.get())
        assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
    }

    @Test
    fun `repeated open and close and overlapping view handoff stay balanced without leaked sessions`() {
        val pcmSamples = floatArrayOf(0.2f, -0.2f, 0.4f, -0.4f)
        repeat(6) { idx ->
            val (view, harness) = createManagedView()
            harness.attached = true
            view.dispatchAttachedForTesting()
            view.dispatchSurfaceCreatedForTesting()
            view.setPreset(null, "[preset00]\nfDecay=0.95\n// open_close_$idx\n", smooth = false)
            view.dispatchGlSurfaceCreatedForTesting()
            harness.drainQueue()
            view.addPcm(pcmSamples, 2)
            view.dispatchGlDrawFrameForTesting()

            view.dispatchSurfaceDestroyedForTesting()
            harness.drainQueue()
            view.destroy()
            harness.attached = false
            view.dispatchDetachedForTesting()
        }

        assertEquals(6, bridge.initCount.get())
        assertEquals(6, bridge.destroyCount.get())
        assertEquals(6, bridge.renderCount.get())
        assertEquals(6, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
        assertEquals(0, ProjectMNative.attachedSessionCountForTesting())
        assertEquals(0, ProjectMNative.activeSessionIdForTesting())

        // Overlapping views: View A active -> View B opens -> View B detaches -> View A recovers -> View B reattaches -> both destroy
        val (viewA, harnessA) = createManagedView()
        val idA = viewA.sessionIdForTesting()
        harnessA.attached = true
        viewA.dispatchAttachedForTesting()
        viewA.dispatchSurfaceCreatedForTesting()
        viewA.setPreset(null, "[preset00]\n// viewA\n", smooth = false)
        viewA.dispatchGlSurfaceCreatedForTesting()
        harnessA.drainQueue()
        viewA.dispatchGlDrawFrameForTesting()
        assertTrue(ProjectMNative.isSessionActive(idA))

        val (viewB, harnessB) = createManagedView()
        val idB = viewB.sessionIdForTesting()
        harnessB.attached = true
        viewB.dispatchAttachedForTesting()
        viewB.dispatchSurfaceCreatedForTesting()
        viewB.setPreset(null, "[preset00]\n// viewB\n", smooth = false)
        viewB.dispatchGlSurfaceCreatedForTesting()
        harnessB.drainQueue()
        assertTrue(ProjectMNative.isSessionActive(idB))
        assertFalse(ProjectMNative.isSessionActive(idA))

        // Temporary detach of View B hands ownership cleanly back to View A
        viewB.dispatchSurfaceDestroyedForTesting()
        harnessB.drainQueue()
        harnessB.attached = false
        viewB.dispatchDetachedForTesting()
        assertTrue("Detaching View B must hand ownership back to attached View A", ProjectMNative.isSessionActive(idA))
        viewA.dispatchGlDrawFrameForTesting()
        assertTrue("View A must recover native rendering after View B detaches", ProjectMNative.isNativeInitialized)

        // Reattaching View B takes ownership again
        harnessB.attached = true
        viewB.dispatchAttachedForTesting()
        assertTrue(ProjectMNative.isSessionActive(idB))
        viewB.dispatchSurfaceCreatedForTesting()
        viewB.dispatchGlSurfaceCreatedForTesting()
        assertTrue(ProjectMNative.isNativeInitialized)

        // Permanently destroy View B then View A
        viewB.destroy()
        harnessB.drainQueue()
        harnessB.attached = false
        viewB.dispatchDetachedForTesting()
        assertTrue(ProjectMNative.isSessionActive(idA))

        viewA.destroy()
        harnessA.drainQueue()
        harnessA.attached = false
        viewA.dispatchDetachedForTesting()
        assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
        assertEquals(0, ProjectMNative.attachedSessionCountForTesting())
        assertEquals(0, ProjectMNative.activeSessionIdForTesting())
    }

    @Test
    fun `rapid preset switching coalesces superseded compiles and drops stale loads on teardown or destroy`() {
        val (view, harness) = createManagedView()
        harness.attached = true
        view.dispatchAttachedForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        harness.drainQueue()

        // Burst 25 rapid preset switches before GL thread drains
        val totalBurst = 25
        for (i in 1..totalBurst) {
            view.setPreset(path = null, data = "[preset00]\nfDecay=0.9${i % 10}\n// burst_$i\n", smooth = true)
        }
        val drained = harness.drainQueue()
        assertEquals(totalBurst, drained)
        assertEquals(
            "Rapid preset switching must coalesce superseded compiles and load only the newest preset",
            1,
            bridge.loadedPresetData.size
        )
        assertTrue(bridge.loadedPresetData.single().contains("burst_$totalBurst"))

        // Queue 10 more switches, then hit surfaceDestroyed BEFORE GL thread drains
        for (i in 1..10) {
            view.setPreset(path = null, data = "[preset00]\n// before_surface_destroy_$i\n", smooth = false)
        }
        view.dispatchSurfaceDestroyedForTesting()
        harness.drainQueue()
        assertEquals(
            "Stale queued preset switches must be dropped once surfaceDestroyed begins",
            1,
            bridge.loadedPresetData.size
        )

        // Recover surface (loads latest preset #10 once on surfaceCreated)
        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        assertEquals(2, bridge.loadedPresetData.size)
        assertTrue(bridge.loadedPresetData.last().contains("before_surface_destroy_10"))

        // Queue 10 more switches, then permanently destroy BEFORE GL thread drains
        for (i in 1..10) {
            view.setPreset(path = null, data = "[preset00]\n// before_destroy_$i\n", smooth = false)
        }
        view.destroy()
        harness.drainQueue()
        assertEquals(
            "Queued preset switches must be dropped after destroy()",
            2,
            bridge.loadedPresetData.size
        )
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
    }

    @Test
    fun `concurrent native teardown cannot race with GL rendering or PCM ingestion`() {
        // Use a dedicated bridge that introduces tiny work inside PCM to widen any race window
        val stressBridge = RecordingProjectMNativeBridge(simulatePcmWorkNanos = 50_000L)
        ProjectMNative.nativeBridgeOverride = stressBridge
        val sessionId = ProjectMNative.createSession()
        assertTrue(ProjectMNative.safeInit(720, 1280, null, sessionId))

        val stopSignal = AtomicBoolean(false)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(3)
        val unexpectedError = AtomicReference<Throwable?>(null)

        val pcmThread = Thread({
            try {
                startGate.await(5, TimeUnit.SECONDS)
                val samples = FloatArray(256) { if (it % 2 == 0) 0.3f else -0.3f }
                while (!stopSignal.get()) {
                    ProjectMNative.safeAddPcmF32(samples, 2, sessionId)
                }
            } catch (t: Throwable) {
                unexpectedError.compareAndSet(null, t)
            } finally {
                doneLatch.countDown()
            }
        }, "TestProjectMPcmThread")

        val renderThread = Thread({
            try {
                startGate.await(5, TimeUnit.SECONDS)
                while (!stopSignal.get()) {
                    ProjectMNative.safeRender(sessionId)
                    ProjectMNative.safeLoadPresetDataSmooth("[preset00]\n// stress\n", false, sessionId)
                }
            } catch (t: Throwable) {
                unexpectedError.compareAndSet(null, t)
            } finally {
                doneLatch.countDown()
            }
        }, "TestProjectMRenderThread")

        val lifecycleThread = Thread({
            try {
                startGate.await(5, TimeUnit.SECONDS)
                repeat(120) {
                    ProjectMNative.destroyNativeInstanceForSession(sessionId)
                    ProjectMNative.safeInit(720, 1280, null, sessionId)
                    if (it % 10 == 0) Thread.yield()
                }
                val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while ((stressBridge.pcmCount.get() == 0 || stressBridge.renderCount.get() == 0) &&
                    System.nanoTime() < deadlineNs
                ) {
                    Thread.yield()
                }
                ProjectMNative.destroySession(sessionId)
            } catch (t: Throwable) {
                unexpectedError.compareAndSet(null, t)
            } finally {
                stopSignal.set(true)
                doneLatch.countDown()
            }
        }, "TestProjectMLifecycleThread")

        pcmThread.start()
        renderThread.start()
        lifecycleThread.start()
        startGate.countDown()

        assertTrue("Concurrent stress threads timed out (possible deadlock)", doneLatch.await(15, TimeUnit.SECONDS))
        assertNullOrThrow(unexpectedError.get())
        assertEquals("Native race violation detected: ${stressBridge.raceViolation.get()}", null, stressBridge.raceViolation.get())
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
        assertTrue("Expected concurrent PCM and render calls to actually run", stressBridge.pcmCount.get() > 0 && stressBridge.renderCount.get() > 0)
    }

    @Test
    fun `host suspend on immersive exit pauses GL tears down native and reinitializes cleanly on reopen`() {
        val (view, harness) = createManagedView()
        val sessionId = view.sessionIdForTesting()
        val preset = "[preset00]\nfDecay=0.96\n// immersive_exit_reopen\n"

        harness.attached = true
        view.dispatchAttachedForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.setPreset(path = null, data = preset, smooth = false)
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlSurfaceChangedForTesting(720, 1280)
        harness.drainQueue()
        view.dispatchGlDrawFrameForTesting()

        assertEquals(1, bridge.initCount.get())
        assertEquals(1, bridge.renderCount.get())
        assertEquals(1, bridge.loadedPresetData.size)
        assertTrue(ProjectMNative.isNativeInitialized)
        assertTrue(view.isRendererInitializedForTesting())

        // Exit immersive visualizer: host suspends GL -> drains GL teardown -> native destroyed, session preserved
        view.setHostSuspended(true)
        harness.drainQueue()

        assertTrue(view.isHostSuspendedForTesting())
        assertTrue(view.isGlPausedForTesting())
        assertFalse(view.isRendererInitializedForTesting())
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(1, bridge.destroyCount.get())
        assertTrue(ProjectMNative.isSessionLiveForTesting(sessionId))

        // Spurious resume, playback activation, or draw calls while host-suspended must stay idle
        view.dispatchResumeForTesting()
        view.setPlaybackActive(true)
        view.dispatchGlDrawFrameForTesting()
        assertTrue(view.isGlPausedForTesting())
        assertEquals(1, bridge.initCount.get())
        assertEquals(1, bridge.renderCount.get())

        // Re-open immersive visualizer -> unsuspends GL, recreates surface, reloads active preset cleanly
        view.setHostSuspended(false)
        assertFalse(view.isHostSuspendedForTesting())
        assertFalse(view.isGlPausedForTesting())
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlSurfaceChangedForTesting(720, 1280)
        view.dispatchGlDrawFrameForTesting()

        assertTrue(view.isRendererInitializedForTesting())
        assertTrue(ProjectMNative.isNativeInitialized)
        assertEquals(2, bridge.initCount.get())
        assertEquals(2, bridge.renderCount.get())
        assertEquals(2, bridge.loadedPresetData.size)
        assertEquals(preset, bridge.loadedPresetData.last())

        // Critical memory pressure teardown still functions cleanly after exit/reopen cycle
        ProjectMGLSurfaceView.onCriticalMemoryPressure()
        harness.drainQueue()
        assertTrue(view.isPausedForMemoryPressureForTesting())
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(2, bridge.destroyCount.get())

        view.destroy()
        harness.drainQueue()
        harness.attached = false
        view.dispatchDetachedForTesting()
        assertEquals(1, ProjectMNative.totalSessionUnregistrationsForTesting())
    }

    @Test
    fun `first preset load forces hard cut and paused preset selection still requests render`() {
        val (view, harness) = createManagedView()
        val presetA = "[preset00]\nfDecay=0.96\n// first_preset\n"
        val presetB = "[preset00]\nfDecay=0.97\n// second_preset\n"

        harness.attached = true
        view.dispatchAttachedForTesting()
        view.setPlaybackActive(false)
        view.dispatchSurfaceCreatedForTesting()
        val renderRequestsAfterSurfaceCreated = harness.renderRequests.get()
        assertTrue(
            "surfaceCreated must request an initial render even before continuous playback loop starts",
            renderRequestsAfterSurfaceCreated >= 1
        )

        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlSurfaceChangedForTesting(720, 1280)

        // First preset requested with smooth=true must still hard-cut (smooth=false) on fresh native instance
        val requestsBeforeFirstPreset = harness.renderRequests.get()
        view.setPreset(path = null, data = presetA, smooth = true)
        harness.drainQueue()
        assertEquals(listOf(false), bridge.loadedSmoothFlags.toList())
        assertTrue(
            "Paused preset switch must request GL render",
            harness.renderRequests.get() > requestsBeforeFirstPreset
        )

        // While paused, selecting a second preset also hard-cuts so the static frame updates immediately
        view.setPreset(path = null, data = presetB, smooth = true)
        harness.drainQueue()
        assertEquals(listOf(false, false), bridge.loadedSmoothFlags.toList())

        // Once continuous playback is active, subsequent preset switches honor smooth=true
        view.setPlaybackActive(true)
        view.setPreset(path = null, data = presetA, smooth = true)
        harness.drainQueue()
        assertEquals(listOf(false, false, true), bridge.loadedSmoothFlags.toList())

        view.destroy()
        harness.drainQueue()
        harness.attached = false
        view.dispatchDetachedForTesting()
    }

    @Test
    fun `milkdrop preset parser and custom manager compute identical stable IDs and preserve presets on resync`() {
        val fileName = "md_regression_test.milk"
        val rawMilk = "[preset00]\nfDecay=0.960000\nper_frame_1=zoom=1.02;\n"
        val tempFile = java.io.File(context.cacheDir, fileName).apply { writeText(rawMilk) }
        try {
            val parsedIr = com.anuj.obsidian.ui.visualizer.MilkdropPresetParser.parse(
                content = rawMilk,
                fallbackTitle = "Regression Test",
                sourceFile = tempFile
            )
            val managerId = com.anuj.obsidian.ui.visualizer.CustomMilkdropManager.computeStableId(
                name = "Ignored Display Name",
                sourceFileName = fileName
            )
            assertEquals(managerId, parsedIr.metadata.id)

            com.anuj.obsidian.ui.visualizer.CustomMilkdropManager.resyncToVisualizerLibrary(context)
            com.anuj.obsidian.ui.visualizer.CustomMilkdropManager.syncToVisualizerLibrary(
                context = context,
                folder = context.cacheDir,
                presets = listOf(
                    com.anuj.obsidian.ui.visualizer.MilkdropCustomPresetData.fromMilkFileContent(
                        fileName = fileName,
                        content = rawMilk,
                        assignedId = managerId
                    )
                )
            )
            val libraryPreset = com.anuj.obsidian.ui.visualizer.VisualizerLibrary.getPresetById(managerId)
            assertEquals(managerId, libraryPreset.id)
        } finally {
            tempFile.delete()
        }
    }

    private fun assertNullOrThrow(error: Throwable?) {
        if (error != null) {
            throw AssertionError("Unexpected thread failure", error)
        }
    }
}
