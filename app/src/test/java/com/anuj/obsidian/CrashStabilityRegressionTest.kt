@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import android.graphics.SurfaceTexture
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.components.FastScrollAdapter
import com.anuj.obsidian.ui.components.computeNavDragSlotFromPointerX
import com.anuj.obsidian.ui.components.executeFastScrollToTarget
import com.anuj.obsidian.ui.components.resolveNavDragSettleIndex
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.AudioPlayerManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.player.PlaybackServiceArtworkCoordinator
import com.anuj.obsidian.ui.visualizer.AudioTelemetrySnapshot
import com.anuj.obsidian.ui.visualizer.MilkPresetIR
import com.anuj.obsidian.ui.visualizer.MilkdropCustomPresetData
import com.anuj.obsidian.ui.visualizer.MilkdropGLTextureView
import com.anuj.obsidian.ui.visualizer.MilkdropPresetLibrary
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import org.robolectric.Robolectric
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sin

private class RecordingEglBridge(
    private val failInitialize: Boolean = false,
    private val throwOnInitialize: Boolean = false
) : MilkdropGLTextureView.EglBridge {
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val initCount = AtomicInteger(0)
    val swapCount = AtomicInteger(0)
    val teardownCount = AtomicInteger(0)

    override fun initializeAndMakeCurrent(
        context: Context,
        surfaceTexture: SurfaceTexture
    ): Boolean {
        initCount.incrementAndGet()
        events.add("eglInitAndMakeCurrent")
        if (throwOnInitialize) {
            throw IllegalStateException("Simulated EGL driver failure")
        }
        return !failInitialize
    }

    override fun swapBuffers(): Boolean {
        swapCount.incrementAndGet()
        return true
    }

    override fun teardown() {
        teardownCount.incrementAndGet()
        events.add("eglTeardown")
    }
}

private fun createCountingDriverHook(
    firstFrameLatch: CountDownLatch = CountDownLatch(1),
    releaseLatch: CountDownLatch = CountDownLatch(1),
    initCount: AtomicInteger = AtomicInteger(0),
    releaseCount: AtomicInteger = AtomicInteger(0),
    loadedPresetCount: AtomicInteger = AtomicInteger(0),
    events: MutableList<String>? = null
): MilkdropGLTextureView.RenderDriverHook = object : MilkdropGLTextureView.RenderDriverHook {
    override fun initGL(width: Int, height: Int) {
        initCount.incrementAndGet()
        events?.add("rendererInitGL")
    }

    override fun resize(width: Int, height: Int) = Unit

    override fun loadPreset(presetIR: MilkPresetIR) {
        loadedPresetCount.incrementAndGet()
    }

    override fun renderFrame(telemetry: AudioTelemetrySnapshot) {
        firstFrameLatch.countDown()
    }

    override fun release() {
        releaseCount.incrementAndGet()
        events?.add("rendererRelease")
        releaseLatch.countDown()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashStabilityRegressionTest {

    // 1. Repeated MilkDrop open/close
    @Test
    fun `repeated MilkDrop open and close cleans up threads and blocks post-release zombie starts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)
        val totalEglInits = AtomicInteger(0)
        val totalEglTeardowns = AtomicInteger(0)

        repeat(5) { cycle ->
            val firstFrame = CountDownLatch(1)
            val released = CountDownLatch(1)
            val bridge = RecordingEglBridge()
            val view = MilkdropGLTextureView(context)
            view.eglBridgeFactory = { bridge }
            view.renderDriverHook = createCountingDriverHook(
                firstFrameLatch = firstFrame,
                releaseLatch = released,
                initCount = initCount,
                releaseCount = releaseCount
            )
            val st = SurfaceTexture(cycle + 1)
            view.onSurfaceTextureAvailable(st, 320, 240)
            assertTrue("Cycle $cycle should render first frame", firstFrame.await(3, TimeUnit.SECONDS))

            val destroyedImmediately = view.onSurfaceTextureDestroyed(st)
            assertTrue("Cycle $cycle render thread should exit cleanly before surface release", destroyedImmediately)
            assertTrue("Cycle $cycle renderer should release on GL thread", released.await(3, TimeUnit.SECONDS))
            view.releaseAndPause()
            assertNull("Cycle $cycle must clear renderThread reference", view.activeRenderThreadForTesting())

            // Verify late onSurfaceTextureAvailable after release does NOT start a zombie thread
            view.onSurfaceTextureAvailable(st, 320, 240)
            assertNull("Released view must never spawn a new render thread", view.activeRenderThreadForTesting())

            totalEglInits.addAndGet(bridge.initCount.get())
            totalEglTeardowns.addAndGet(bridge.teardownCount.get())
            st.release()
        }

        assertEquals(5, initCount.get())
        assertEquals(5, releaseCount.get())
        assertEquals(5, totalEglInits.get())
        assertEquals(5, totalEglTeardowns.get())
    }

    // 2. ProjectM native session destruction
    @Test
    fun `ProjectMNative session registration, handoff, and idempotent destroy never leak sessions`() {
        ProjectMNative.resetSessionsForTesting()
        try {
            val s1 = ProjectMNative.createSession()
            assertTrue(ProjectMNative.isSessionActive(s1))
            assertEquals(1, ProjectMNative.registeredSessionCountForTesting())

            val s2 = ProjectMNative.createSession()
            assertFalse("Older session must yield active ownership to newest session", ProjectMNative.isSessionActive(s1))
            assertTrue(ProjectMNative.isSessionActive(s2))
            assertEquals(2, ProjectMNative.registeredSessionCountForTesting())

            // Transient surfaceDestroyed helper keeps session registered
            ProjectMNative.destroyNativeInstanceForSession(s2)
            assertTrue("Transient instance teardown must keep session registered for ON_RESUME", ProjectMNative.isSessionActive(s2))
            assertEquals(2, ProjectMNative.registeredSessionCountForTesting())

            // Permanent destroySession hands active ownership back to s1
            ProjectMNative.destroySession(s2)
            assertTrue("Destroying newest session must hand ownership back to previous live session", ProjectMNative.isSessionActive(s1))
            assertEquals(1, ProjectMNative.registeredSessionCountForTesting())

            // Idempotent duplicate destroy of s2 is safe
            ProjectMNative.destroySession(s2)
            assertEquals(s1, ProjectMNative.activeSessionIdForTesting())
            assertEquals(1, ProjectMNative.registeredSessionCountForTesting())

            ProjectMNative.destroySession(s1)
            assertEquals(0, ProjectMNative.registeredSessionCountForTesting())
            assertEquals(0, ProjectMNative.activeSessionIdForTesting())
        } finally {
            ProjectMNative.resetSessionsForTesting()
        }
    }

    // 3. EGL initialization and cleanup order (renderer released before EGL teardown, never calls eglTerminate)
    @Test
    fun `MilkdropGLTextureView releases GL renderer before EGL teardown and source never terminates shared EGL display`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bridge = RecordingEglBridge()
        val firstFrame = CountDownLatch(1)
        val released = CountDownLatch(1)

        val view = MilkdropGLTextureView(context)
        view.eglBridgeFactory = { bridge }
        view.renderDriverHook = createCountingDriverHook(
            firstFrameLatch = firstFrame,
            releaseLatch = released,
            events = bridge.events
        )

        val st = SurfaceTexture(77)
        view.onSurfaceTextureAvailable(st, 480, 480)
        assertTrue(firstFrame.await(3, TimeUnit.SECONDS))
        view.onSurfaceTextureDestroyed(st)
        assertTrue(released.await(3, TimeUnit.SECONDS))
        st.release()

        val eglInitIdx = bridge.events.indexOf("eglInitAndMakeCurrent")
        val rendererInitIdx = bridge.events.indexOf("rendererInitGL")
        val rendererReleaseIdx = bridge.events.indexOf("rendererRelease")
        val eglTeardownIdx = bridge.events.indexOf("eglTeardown")

        assertTrue("EGL init must occur before renderer initGL", eglInitIdx in 0 until rendererInitIdx)
        assertTrue("Renderer release must occur before EGL context/surface teardown", rendererReleaseIdx in (rendererInitIdx + 1) until eglTeardownIdx)

        // Regression guard: verify MilkdropGpuView.kt never calls eglTerminate on shared EGL_DEFAULT_DISPLAY
        val srcFile = File("src/main/java/com/anuj/obsidian/ui/visualizer/MilkdropGpuView.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/anuj/obsidian/ui/visualizer/MilkdropGpuView.kt")
        if (srcFile.exists()) {
            val codeWithoutComments = srcFile.readLines()
                .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .joinToString("\n")
            assertFalse(
                "MilkdropGpuView.kt must NEVER call eglTerminate on Android's shared EGL_DEFAULT_DISPLAY",
                codeWithoutComments.contains("eglTerminate(")
            )
        }
    }

    // 4. Render-thread interruption
    @Test
    fun `MilkdropGLTextureView RenderThread exits cleanly on interruption without busy-looping and releases resources`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bridge = RecordingEglBridge()
        val firstFrame = CountDownLatch(1)
        val released = CountDownLatch(1)

        val view = MilkdropGLTextureView(context)
        view.eglBridgeFactory = { bridge }
        view.renderDriverHook = createCountingDriverHook(firstFrame, released)

        val st = SurfaceTexture(88)
        view.onSurfaceTextureAvailable(st, 320, 240)
        assertTrue(firstFrame.await(3, TimeUnit.SECONDS))

        // Pause so RenderThread parks inside synchronized(lock) { lock.wait() }
        view.onPause()
        val thread = view.activeRenderThreadForTesting()
        assertNotNull("RenderThread should be active before interruption", thread)

        // Interrupt while parked in lock.wait()
        thread!!.interrupt()
        thread.join(2000L)

        assertFalse("Interrupted RenderThread must exit instead of busy-looping", thread.isAlive)
        assertTrue("Interrupted RenderThread must still release GL renderer", released.await(2, TimeUnit.SECONDS))
        assertNull("Interrupted RenderThread must clear renderThread reference in finally", view.activeRenderThreadForTesting())
        assertEquals(1, bridge.teardownCount.get())
        st.release()
    }

    // 5. Rapid preset switching & hostile .milk parsing
    @Test
    fun `rapid MilkDrop preset switching and malformed NaN milk content remain finite and crash-free`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bridge = RecordingEglBridge()
        val firstFrame = CountDownLatch(1)
        val released = CountDownLatch(1)
        val loadedPresetCount = AtomicInteger(0)

        val view = MilkdropGLTextureView(context)
        view.eglBridgeFactory = { bridge }
        view.renderDriverHook = createCountingDriverHook(
            firstFrameLatch = firstFrame,
            releaseLatch = released,
            loadedPresetCount = loadedPresetCount
        )

        val st = SurfaceTexture(99)
        view.onSurfaceTextureAvailable(st, 320, 240)
        assertTrue(firstFrame.await(3, TimeUnit.SECONDS))

        // Rapidly switch presets across the built-in catalog
        for (id in 1..10) {
            val ir = MilkdropPresetLibrary.getPresetIRById(id)
            view.loadPreset(ir)
        }
        view.onSurfaceTextureDestroyed(st)
        assertTrue(released.await(3, TimeUnit.SECONDS))
        st.release()

        // Also validate hostile .milk input with NaN / Infinity / overflow values
        val hostileMilk = """
            [preset00]
            fDecay=NaN
            fWaveScale=Infinity
            fZoom=-Infinity
            fRot=not_a_number
            fWarp=NaN
            fDx=Infinity
            fDy=-Infinity
            fWaveR=NaN
            fWaveG=Infinity
            fWaveB=-Infinity
            nWaveMode=invalid_int
            shape_sides=9999999999999
            shape_rad=NaN
        """.trimIndent()

        val parsed = MilkdropCustomPresetData.fromMilkFileContent(
            fileName = "hostile_test.milk",
            content = hostileMilk,
            assignedId = 999
        )

        assertTrue(parsed.decay.isFinite())
        assertTrue(parsed.waveScale.isFinite())
        assertTrue(parsed.zoomBase.isFinite())
        assertTrue(parsed.rotSpeed.isFinite())
        assertTrue(parsed.warpAmount.isFinite())
        assertTrue(parsed.dxSpeed.isFinite())
        assertTrue(parsed.dySpeed.isFinite())
        assertTrue(parsed.shapeRadius.isFinite())
        assertTrue(parsed.waveMode in 0..4)
        assertTrue(parsed.shapeSides in 3..32)
        assertTrue(parsed.primaryColorHex.startsWith("#"))
        assertTrue(parsed.secondaryColorHex.startsWith("#"))
    }

    // 6. Playback manager release during active operations
    @Test
    fun `AudioPlayerManager release during active queue and seek operations is thread-safe and idempotent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = AudioPlayerManager(context, scope)
        val sampleTracks = listOf(
            DownloadedTrack(id = 101L, title = "Track A", artist = "Artist", album = "Album", durationSeconds = 180),
            DownloadedTrack(id = 102L, title = "Track B", artist = "Artist", album = "Album", durationSeconds = 200)
        )

        manager.addToQueue(sampleTracks)
        manager.seekTo(42.5f, isScrubbing = true)

        // Release from a background thread while main-thread operations are also invoked
        val workerError = AtomicBoolean(false)
        val releaseThread = Thread {
            try {
                manager.release()
            } catch (_: Throwable) {
                workerError.set(true)
            }
        }
        releaseThread.start()
        manager.seekTo(12f, isScrubbing = false)
        manager.pause()
        releaseThread.join(3000L)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertFalse("AudioPlayerManager.release() must not throw during concurrent activity", workerError.get())

        // Post-release calls and duplicate release must remain completely safe
        manager.play()
        manager.pause()
        manager.seekTo(0f, isScrubbing = false)
        assertEquals(0L, manager.getCurrentPositionMs().coerceAtLeast(0L))
        manager.release()
    }

    // 7. Cancellation propagation & fatal JVM error non-suppression
    @Test
    fun `CancellationException propagates cleanly and fatal JVM Errors are never hidden`() = runBlocking {
        assertTrue(ObsidianCrashLogger.isGlRenderThreadName("GLThread 42"))
        assertTrue(ObsidianCrashLogger.isGlRenderThreadName("ObsidianMilkdropGLThread"))
        assertFalse(ObsidianCrashLogger.isGlRenderThreadName("main"))
        assertTrue(ObsidianCrashLogger.shouldIsolateUncaughtGlException("GLThread 1", IllegalStateException("recoverable")))
        assertTrue(ObsidianCrashLogger.shouldIsolateUncaughtGlException("ObsidianMilkdropGLThread", RuntimeException("driver glitch")))
        assertFalse(
            "OutOfMemoryError must NEVER be silently isolated even on GLThread",
            ObsidianCrashLogger.shouldIsolateUncaughtGlException("GLThread 1", OutOfMemoryError("OOM"))
        )
        assertFalse(
            "LinkageError must NEVER be silently isolated even on GLThread",
            ObsidianCrashLogger.shouldIsolateUncaughtGlException("ObsidianMilkdropGLThread", UnsatisfiedLinkError("missing so"))
        )
        assertFalse(
            "AssertionError must NEVER be silently isolated",
            ObsidianCrashLogger.shouldIsolateUncaughtGlException("GLThread 1", AssertionError("broken invariant"))
        )

        val beforeLogs = ObsidianCrashLogger.getLogs().size
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ObsidianCrashLogger.coroutineExceptionHandler("CancelPropTest"))
        val cancelledJob = scope.launch {
            throw CancellationException("expected cancellation")
        }
        cancelledJob.join()
        assertEquals(beforeLogs, ObsidianCrashLogger.getLogs().size)
    }

    // 8. Rapid navigation gestures
    @Test
    fun `bottom navigation drag math handles rapid direction reversals, edge clamping, RTL, and zero width safely`() {
        assertEquals(0f, computeNavDragSlotFromPointerX(Float.NaN, 400f, 4), 0.0001f)
        assertEquals(0f, computeNavDragSlotFromPointerX(120f, 0f, 4), 0.0001f)
        assertEquals(0f, computeNavDragSlotFromPointerX(120f, -10f, 4), 0.0001f)

        assertEquals(0f, computeNavDragSlotFromPointerX(-250f, 400f, 4), 0.0001f)
        assertEquals(3f, computeNavDragSlotFromPointerX(999f, 400f, 4), 0.0001f)

        assertEquals(3f, computeNavDragSlotFromPointerX(10f, 400f, 4, isRtl = true), 0.0001f)
        assertEquals(0f, computeNavDragSlotFromPointerX(390f, 400f, 4, isRtl = true), 0.0001f)

        val quickRight = resolveNavDragSettleIndex(currentSlot = 0.2f, velocityXSlotsPerSec = 8.0f, itemCount = 4, startIndex = 0)
        assertEquals(1, quickRight)

        val quickLeftAtEdge = resolveNavDragSettleIndex(currentSlot = 0.1f, velocityXSlotsPerSec = -12.0f, itemCount = 4, startIndex = 0)
        assertEquals(0, quickLeftAtEdge)

        val rapidReversal = resolveNavDragSettleIndex(currentSlot = 2.15f, velocityXSlotsPerSec = -6.5f, itemCount = 4, startIndex = 2)
        assertEquals(1, rapidReversal)

        val interruptedZeroVel = resolveNavDragSettleIndex(currentSlot = 1.6f, velocityXSlotsPerSec = 0f, itemCount = 4, startIndex = 0)
        assertEquals(2, interruptedZeroVel)

        val nonFiniteInputs = resolveNavDragSettleIndex(currentSlot = Float.NaN, velocityXSlotsPerSec = Float.POSITIVE_INFINITY, itemCount = 4, startIndex = 99)
        assertTrue(nonFiniteInputs in 0..3)
    }

    // 9. Fast-scroller cancellation during dataset changes
    @Test
    fun `fast scroller clamps targets when dataset shrinks mid-drag and propagates CancellationException`() = runBlocking {
        var liveCount = 500
        var lastScrolledIndex = -1
        val scrollEntered = CompletableDeferred<Unit>()
        val blockScroll = CompletableDeferred<Unit>()

        val adapter = object : FastScrollAdapter {
            override val totalItemsCount: Int get() = liveCount
            override val visibleItemsCount: Int get() = liveCount.coerceAtMost(12)
            override val firstVisibleItemIndex: Int get() = 0
            override val firstVisibleItemScrollOffset: Int get() = 0
            override val firstVisibleItemMainAxisSizePx: Int get() = 100
            override val canScrollForward: Boolean get() = liveCount > 12
            override val canScrollBackward: Boolean get() = false
            override val isScrollInProgress: Boolean get() = false

            override suspend fun scrollToIndex(index: Int) {
                if (index < 0 || index >= liveCount) {
                    throw IndexOutOfBoundsException("Out of range $index for $liveCount")
                }
                lastScrolledIndex = index
            }
        }

        liveCount = 8
        executeFastScrollToTarget(adapter, targetIdx = 420)
        assertEquals("Target index must clamp to shrunk dataset upper bound", 7, lastScrolledIndex)

        lastScrolledIndex = -1
        liveCount = 0
        executeFastScrollToTarget(adapter, targetIdx = 50)
        assertEquals(-1, lastScrolledIndex)

        liveCount = 100
        val suspendingAdapter = object : FastScrollAdapter by adapter {
            override suspend fun scrollToIndex(index: Int) {
                scrollEntered.complete(Unit)
                blockScroll.await()
            }
        }
        val cancellationObserved = AtomicBoolean(false)
        val job = launch {
            try {
                executeFastScrollToTarget(suspendingAdapter, targetIdx = 50)
            } catch (ce: CancellationException) {
                cancellationObserved.set(true)
                throw ce
            }
        }
        scrollEntered.await()
        job.cancelAndJoin()
        assertTrue("executeFastScrollToTarget MUST propagate CancellationException", cancellationObserved.get())
    }

    // 10. Recovery after renderer initialization failure
    @Test
    fun `MilkdropGLTextureView cleans up thread state and invokes fallback callback when EGL initialization fails`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Case A: initializeAndMakeCurrent returns false
        run {
            val failingBridge = RecordingEglBridge(failInitialize = true)
            val failureNotified = AtomicBoolean(false)
            val view = MilkdropGLTextureView(context)
            view.eglBridgeFactory = { failingBridge }
            view.onGlFailureCallback = { failureNotified.set(true) }

            val st = SurfaceTexture(120)
            view.onSurfaceTextureAvailable(st, 320, 240)
            val thread = view.activeRenderThreadForTesting()
            thread?.join(2000L)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue("EGL init failure must invoke fallback callback", failureNotified.get())
            assertNull("Failed RenderThread must clear renderThread reference in finally", view.activeRenderThreadForTesting())
            assertEquals(1, failingBridge.teardownCount.get())
            st.release()
        }

        // Case B: initializeAndMakeCurrent throws an EGL/driver exception
        run {
            val throwingBridge = RecordingEglBridge(throwOnInitialize = true)
            val failureNotified = AtomicBoolean(false)
            val view = MilkdropGLTextureView(context)
            view.eglBridgeFactory = { throwingBridge }
            view.onGlFailureCallback = { failureNotified.set(true) }

            val st = SurfaceTexture(121)
            view.onSurfaceTextureAvailable(st, 320, 240)
            val thread = view.activeRenderThreadForTesting()
            thread?.join(2000L)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue("EGL init exception must invoke fallback callback", failureNotified.get())
            assertNull("Throwing RenderThread must clear renderThread reference in finally", view.activeRenderThreadForTesting())
            assertEquals(1, throwingBridge.teardownCount.get())
            st.release()
        }
    }

    @Test
    fun `ObsidianPcmDspAudioProcessor survives NaN and Infinite DSP state parameters`() {
        val processor = ObsidianPcmDspAudioProcessor()
        processor.configure(
            AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        )
        processor.flush()
        processor.updateState(
            ObsidianDspState(
                isMasterEnabled = true,
                isBassEnabled = true,
                bassGainDb = Float.NaN,
                isClarityEnabled = true,
                clarityGainDb = Float.POSITIVE_INFINITY,
                isTubeEnabled = true,
                tubeDrivePercent = Float.NaN,
                isFieldSurroundEnabled = true,
                haasDelayMs = Float.NaN,
                surroundWidthPercent = Float.POSITIVE_INFINITY,
                isConvolverEnabled = true,
                convolverWetPercent = Float.NaN,
                preampGainDb = Float.NaN,
                limiterThresholdDb = Float.NEGATIVE_INFINITY
            )
        )

        val frames = 256
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val sample = (sin(i * 0.1) * 12000.0).toInt().toShort()
            input.putShort(sample)
            input.putShort(sample)
        }
        input.flip()

        processor.queueInput(input)
        val out = processor.output
        assertEquals(frames * 4, out.remaining())

        var hasNonZeroSample = false
        while (out.remaining() >= 2) {
            val s = out.short
            if (s != 0.toShort()) {
                hasNonZeroSample = true
                break
            }
        }
        assertTrue("Processed output must preserve valid audio signal when DSP params contain NaN", hasNonZeroSample)
        processor.reset()
    }

    @Test
    fun `AudioPlayerManager getExoPlayerOrNull returns null after release without resurrecting zombie player`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = AudioPlayerManager(context, scope)

        val livePlayer = manager.getExoPlayerOrNull()
        assertNotNull("Fresh AudioPlayerManager should create an ExoPlayer", livePlayer)

        manager.release()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("isReleased must remain true after release()", manager.isReleased)
        assertNull("getExoPlayerOrNull() must return null after release()", manager.getExoPlayerOrNull())
        assertTrue("getExoPlayerOrNull() must NOT clear isReleased flag", manager.isReleased)
    }

    @Test
    fun `ObsidianPlaybackService dismiss followed immediately by resume cancels pending close broadcast`() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        try {
            shadowOf(context).clearBroadcastIntents()
            service.dismissNotificationAndPause()
            // Resume action arrives before main looper executes the posted dismissRunnable
            service.onStartCommand(
                Intent(ObsidianPlaybackService.ACTION_PLAY_PAUSE),
                0,
                1
            )
            shadowOf(Looper.getMainLooper()).idle()

            val broadcasts = shadowOf(context).broadcastIntents
            val closeBroadcastFired = broadcasts.any { it.action == ObsidianPlaybackService.ACTION_CLOSE_APP }
            assertFalse("Pending dismissRunnable must be cancelled when playback resumes", closeBroadcastFired)
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `UsbDacOutputManager underrun counter is atomic under contention and release is idempotent`() {
        val initial = UsbDacOutputManager.dacInfo.value.audioUnderrunCount
        val threads = 4
        val incrementsPerThread = 250
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        repeat(threads) {
            Thread {
                startGate.await()
                repeat(incrementsPerThread) {
                    UsbDacOutputManager.recordAudioUnderrun()
                }
                doneGate.countDown()
            }.start()
        }
        startGate.countDown()
        assertTrue(doneGate.await(5, TimeUnit.SECONDS))

        val after = UsbDacOutputManager.dacInfo.value.audioUnderrunCount
        assertEquals(initial + threads * incrementsPerThread, after)

        // Idempotent release without init must not throw
        UsbDacOutputManager.release()
        UsbDacOutputManager.release()
    }

    @Test
    fun `PlaybackServiceArtworkCoordinator thread-safe pin prevents fallback from overwriting real art`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val coordinator = PlaybackServiceArtworkCoordinator(
            context = context,
            serviceScope = scope,
            notificationProviderSupplier = { null },
            scheduleCoalescedNotificationUpdate = {},
            forceUpdateNotification = {}
        )
        val track = DownloadedTrack(id = 77L, title = "Velvet", artist = "Anuj", album = "Auvelis", durationSeconds = 180)
        val identity = coordinator.buildTrackArtIdentity(track)
        val realBmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val fallbackBmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

        coordinator.pinTrackArtwork(identity, realBmp, isFallback = false, track = track)
        val resultAfterFallback = coordinator.pinTrackArtwork(identity, fallbackBmp, isFallback = true, track = track)
        assertEquals("Real artwork must never be overwritten by fallback", realBmp.width, resultAfterFallback?.width)
        assertFalse(coordinator.cachedArtIsFallback)
        assertNotNull(coordinator.getPinnedArtworkBitmap(track))

        coordinator.clear()
        assertNull(coordinator.getPinnedArtworkBitmap(track))
    }

    @Test
    fun `ObsidianCrashLogger concurrent warning and exception logging preserves entries without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ObsidianCrashLogger.init(context)
        ObsidianCrashLogger.clearLogs()
        val before = ObsidianCrashLogger.getLogs().size
        val workers = 4
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(workers)
        val error = AtomicBoolean(false)

        repeat(workers) { idx ->
            Thread {
                try {
                    startGate.await()
                    ObsidianCrashLogger.logWarning("StressWarn#$idx", "ConcurrentTest")
                    ObsidianCrashLogger.logException(IllegalStateException("StressErr#$idx"), "ConcurrentTest")
                } catch (_: Throwable) {
                    error.set(true)
                } finally {
                    doneGate.countDown()
                }
            }.start()
        }
        startGate.countDown()
        assertTrue(doneGate.await(5, TimeUnit.SECONDS))
        assertFalse("Concurrent CrashLogger writes must not throw", error.get())
        assertTrue("CrashLogger should capture concurrent log entries", ObsidianCrashLogger.getLogs().size > before)
    }

    @Test
    fun `ObsidianDualDeckEngine applyPreferredAudioDevice off main thread posts cleanly to Main`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = ObsidianDualDeckEngine(context)
        val workerThrew = AtomicBoolean(false)
        val done = CountDownLatch(1)
        Thread {
            try {
                engine.applyPreferredAudioDevice(null)
            } catch (_: Throwable) {
                workerThrew.set(true)
            } finally {
                done.countDown()
            }
        }.start()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("applyPreferredAudioDevice from background thread must not throw", workerThrew.get())
    }

    @Test
    fun `projectM native JNI sanitizes preset error strings and reclaims cross-context instances`() {
        val cppFile = File("src/main/cpp/obsidian_projectm_jni.cpp")
            .takeIf { it.exists() }
            ?: File("app/src/main/cpp/obsidian_projectm_jni.cpp")
        if (cppFile.exists()) {
            val source = cppFile.readText()
            assertTrue(
                "JNI must define sanitize_jni_utf8 to prevent NewStringUTF ART SIGABRT",
                source.contains("sanitize_jni_utf8(")
            )
            assertTrue(
                "create_or_recreate_instance_locked must allow cross-context instance reclaim",
                source.contains("destroy_instance_locked(true)")
            )
        }
    }
}
