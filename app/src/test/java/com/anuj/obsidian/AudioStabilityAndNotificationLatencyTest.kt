@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.diagnostics.AudioRootCauseCategory
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.ui.dsp.DspRealtimeTelemetry
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.AudioFocusCoordinator
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class AudioStabilityAndNotificationLatencyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioLatencyDiagnosticEngine.resetRuntimeTelemetry()
        DevicePerformanceManager.onForegroundChanged(true)
        DevicePerformanceManager.onScreenInteractiveChanged(true)
    }

    @After
    fun tearDown() {
        AudioLatencyDiagnosticEngine.resetRuntimeTelemetry()
        DevicePerformanceManager.onForegroundChanged(true)
        DevicePerformanceManager.onScreenInteractiveChanged(true)
    }

    // -------------------------------------------------------------------------
    // 1. Device-Aware Audio Buffering Policy
    // -------------------------------------------------------------------------

    @Test
    fun `device-aware buffer policy scales across low-end, balanced, flagship, slow HAL, and underruns`() {
        val lowEnd = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 2048L,
            cpuCores = 4,
            isLowRamDevice = true,
            halFramesPerBuffer = 256,
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 0
        )
        val balanced = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 6144L,
            cpuCores = 8,
            isLowRamDevice = false,
            halFramesPerBuffer = 256,
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 0
        )
        val flagship = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 12288L,
            cpuCores = 8,
            isLowRamDevice = false,
            halFramesPerBuffer = 256,
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 0
        )
        val slowHal = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 12288L,
            cpuCores = 8,
            isLowRamDevice = false,
            halFramesPerBuffer = 960, // 20ms OEM HAL period
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 0
        )
        val escalated = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 12288L,
            cpuCores = 8,
            isLowRamDevice = false,
            halFramesPerBuffer = 256,
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 6
        )

        // Low-end keeps media RAM bounded (20s-50s vs old 45s-120s) and higher PCM safety headroom (320-640ms, 3x)
        assertEquals("Constrained", lowEnd.deviceTierLabel)
        assertEquals(20_000, lowEnd.minBufferMs)
        assertEquals(50_000, lowEnd.maxBufferMs)
        assertEquals(320_000, lowEnd.minPcmBufferDurationUs)
        assertEquals(640_000, lowEnd.maxPcmBufferDurationUs)
        assertEquals(3, lowEnd.pcmBufferMultiplicationFactor)

        // Balanced tier avoids oversized 1000-2000ms (4x) buffers
        assertEquals("Balanced", balanced.deviceTierLabel)
        assertEquals(250_000, balanced.minPcmBufferDurationUs)
        assertEquals(500_000, balanced.maxPcmBufferDurationUs)
        assertEquals(2, balanced.pcmBufferMultiplicationFactor)

        // Flagship gets crisp 200-400ms (2x) PCM headroom and bounded 30s-75s load control
        assertEquals("High-Performance", flagship.deviceTierLabel)
        assertEquals(200_000, flagship.minPcmBufferDurationUs)
        assertEquals(400_000, flagship.maxPcmBufferDurationUs)
        assertEquals(2, flagship.pcmBufferMultiplicationFactor)
        assertTrue(flagship.maxBufferMs < 100_000)

        // Slow 20ms OEM HAL enforces >= 16 periods (320ms) automatically
        assertTrue("Slow HAL must align PCM buffer floor >= 320ms", slowHal.minPcmBufferDurationUs >= 320_000)

        // Live underruns escalate PCM headroom conservatively without reverting to 1000-2000ms
        assertTrue(escalated.minPcmBufferDurationUs > flagship.minPcmBufferDurationUs)
        assertTrue(escalated.maxPcmBufferDurationUs <= 800_000)
        assertEquals(2, escalated.underrunEscalationLevel)
    }

    // -------------------------------------------------------------------------
    // 2. Real-Time DSP Hot Path: Bypass, EQ, Heavy DSP, Concurrent Snapshot Swap
    // -------------------------------------------------------------------------

    private fun buildStereoFloatBuffer(frames: Int, sampleRate: Int = 48_000): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (0.5 * sin(2.0 * Math.PI * 100.0 * i / sampleRate) +
                0.3 * sin(2.0 * Math.PI * 1200.0 * i / sampleRate)).toFloat()
            buf.putFloat(s)
            buf.putFloat(s * 0.9f)
        }
        buf.flip()
        return buf
    }

    @Test
    fun `DSP disabled executes true bit-exact bypass with zero overruns`() {
        val proc = ObsidianPcmDspAudioProcessor()
        proc.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()
        proc.updateState(ObsidianDspState(isMasterEnabled = false))

        val input = buildStereoFloatBuffer(1024)
        val expected = FloatArray(1024 * 2) { idx -> input.getFloat(idx * 4) }

        proc.queueInput(input)
        val out = proc.output
        assertEquals(expected.size * 4, out.remaining())
        for (i in expected.indices) {
            assertEquals("Bit-exact bypass mismatch at $i", expected[i], out.getFloat(), 0f)
        }
        val telemetry = proc.getRealtimeTelemetry()
        assertTrue(telemetry.isNeutralBypass)
        assertEquals(1L, telemetry.processedBuffers)
        assertEquals(0L, telemetry.budgetOverrunCount)
    }

    @Test
    fun `DSP heavy stack with concurrent live state updates stays lock-free, finite, and under real-time budget`() {
        val proc = ObsidianPcmDspAudioProcessor()
        proc.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()

        val heavyState = ObsidianDspState(
            isMasterEnabled = true,
            preampGainDb = -1.5f,
            isEqEnabled = true,
            eqBandMode = 31,
            eqGains = List(31) { idx -> if (idx % 3 == 0) 3.5f else -1.2f },
            isParametricEqEnabled = true,
            parametricBands = listOf(
                ParametricBand(freqHz = 55f, gainDb = 2.5f, q = 1.2f, type = ParametricFilterType.LOW_SHELF, enabled = true),
                ParametricBand(freqHz = 2400f, gainDb = -1.8f, q = 2.0f, type = ParametricFilterType.PEAKING, enabled = true),
                ParametricBand(freqHz = 10000f, gainDb = 2.0f, q = 0.8f, type = ParametricFilterType.HIGH_SHELF, enabled = true)
            ),
            isDdcEnabled = true,
            selectedDdcId = "ddc_harman_2019",
            isTubeEnabled = true,
            tubeDrivePercent = 35f,
            isBassEnabled = true,
            bassGainDb = 4.5f,
            bassFrequencyHz = 70,
            isClarityEnabled = true,
            clarityGainDb = 3.5f,
            isFieldSurroundEnabled = true,
            surroundWidthPercent = 125f,
            haasDelayMs = 4.0f,
            isDynamicSystemEnabled = true,
            dynamicBassProtection = true,
            limiterThresholdDb = -0.5f,
            isConvolverEnabled = true,
            convolverWetPercent = 20f
        )
        proc.updateStateAndBands(heavyState, 31)

        // Concurrently mutate DSP state from a UI thread while audio thread runs 40 consecutive buffers (~853 ms of 48 kHz audio)
        val stopMutator = AtomicBoolean(false)
        val mutatorError = AtomicReference<Throwable?>(null)
        val mutatorStarted = CountDownLatch(1)
        val mutatorThread = Thread {
            mutatorStarted.countDown()
            var step = 0
            try {
                while (!stopMutator.get()) {
                    val shift = ((step % 5) - 2).toFloat()
                    proc.updateStateAndBands(
                        heavyState.copy(
                            preampGainDb = -1.5f + shift * 0.25f,
                            bassGainDb = 4.5f + shift * 0.5f,
                            eqGains = List(31) { idx -> if (idx % 2 == 0) 2.0f + shift * 0.4f else -1.0f }
                        ),
                        31
                    )
                    step++
                }
            } catch (t: Throwable) {
                mutatorError.set(t)
            }
        }
        mutatorThread.start()
        assertTrue(mutatorStarted.await(1, TimeUnit.SECONDS))

        try {
            val framesPerBuffer = 1024 // ~21.3 ms real-time budget at 48 kHz
            var peakSample = 0f
            repeat(40) {
                val input = buildStereoFloatBuffer(framesPerBuffer, 48_000)
                proc.queueInput(input)
                val out = proc.output
                assertEquals(framesPerBuffer * 2 * 4, out.remaining())
                while (out.hasRemaining()) {
                    val s = out.getFloat()
                    assertTrue("Output sample must remain finite under concurrent updates", s.isFinite())
                    val a = abs(s)
                    if (a > peakSample) peakSample = a
                }
            }
            assertTrue("Active heavy DSP output must carry non-silent signal", peakSample > 0.05f)
            assertTrue("Soft limiter must cap peaks <= 0.99", peakSample <= 0.99f)
        } finally {
            stopMutator.set(true)
            mutatorThread.join(2000L)
        }
        assertNull("Concurrent DSP state mutator must never throw", mutatorError.get())

        val telemetry = proc.getRealtimeTelemetry()
        assertFalse(telemetry.isNeutralBypass)
        assertEquals(40L, telemetry.processedBuffers)
        assertTrue("Expected real-time budget ~21333us", telemetry.lastBudgetUs in 20_000L..22_000L)
        assertTrue(
            "Average heavy DSP execution (${telemetry.avgExecUs}us) must stay well under real-time budget (${telemetry.lastBudgetUs}us)",
            telemetry.avgExecUs < telemetry.lastBudgetUs
        )
    }

    @Test
    fun `Dynamic System 3-band leveling persists gain interpolation across odd-sized buffer boundaries without step discontinuities`() {
        val proc = ObsidianPcmDspAudioProcessor()
        proc.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()
        proc.updateState(
            ObsidianDspState(
                isMasterEnabled = true,
                isDynamicSystemEnabled = true,
                dynamicBassProtection = true,
                limiterThresholdDb = -0.1f
            )
        )

        // Feed a continuous 80 Hz + 2000 Hz signal across non-power-of-two buffer boundaries (50 frames each)
        var globalFrame = 0
        var prevLeft = 0f
        var maxSampleDelta = 0f
        repeat(20) {
            val frames = 50
            val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val f = globalFrame++
                val s = (0.75 * sin(2.0 * Math.PI * 80.0 * f / 48_000.0) +
                    0.20 * sin(2.0 * Math.PI * 2000.0 * f / 48_000.0)).toFloat()
                buf.putFloat(s)
                buf.putFloat(s)
            }
            buf.flip()
            proc.queueInput(buf)
            val out = proc.output
            for (i in 0 until frames) {
                val outL = out.getFloat()
                out.getFloat() // R
                if (fIndex(globalFrame, frames, i) > 1) {
                    val delta = abs(outL - prevLeft)
                    if (delta > maxSampleDelta) maxSampleDelta = delta
                }
                prevLeft = outL
            }
        }
        // Without buffer-boundary gain persistence, snapping dynGainLow back to 1.0f every 50 frames produces a sharp step > 0.15f
        assertTrue(
            "Dynamic System buffer boundary sample delta ($maxSampleDelta) must remain smooth (< 0.08f)",
            maxSampleDelta < 0.08f
        )
    }

    private fun fIndex(globalEnd: Int, frames: Int, localIdx: Int): Int = (globalEnd - frames) + localIdx

    // -------------------------------------------------------------------------
    // 3. Background / Gaming / Screen-Off Visualizer Suspension
    // -------------------------------------------------------------------------

    @Test
    fun `backgrounding for a game or turning screen off immediately suspends audio-thread visualizer tapping`() {
        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.PLAYING)
        AudioAnalysisEngine.acquireVisualizerConsumer()
        try {
            DevicePerformanceManager.applySettings("smooth_60", 60, visualizerMasterEnabled = true, context = context)
            DevicePerformanceManager.onForegroundChanged(true)
            DevicePerformanceManager.onScreenInteractiveChanged(true)

            assertTrue(
                "Visualizer PCM tap should be active when foreground + screen on + playing + visible",
                AudioAnalysisEngine.shouldProcessAudioPcm()
            )

            // Simulate user launching a foreground game (Activity ON_STOP -> onForegroundChanged(false))
            DevicePerformanceManager.onForegroundChanged(false)
            assertFalse(
                "Audio thread MUST skip visualizer PCM tapping while app is backgrounded behind a game",
                AudioAnalysisEngine.shouldProcessAudioPcm()
            )

            // Return to foreground, then simulate screen off
            DevicePerformanceManager.onForegroundChanged(true)
            assertTrue(AudioAnalysisEngine.shouldProcessAudioPcm())

            DevicePerformanceManager.onScreenInteractiveChanged(false)
            assertFalse(
                "Audio thread MUST skip visualizer PCM tapping when screen turns off",
                AudioAnalysisEngine.shouldProcessAudioPcm()
            )

            // Screen turns back on
            DevicePerformanceManager.onScreenInteractiveChanged(true)
            assertTrue(AudioAnalysisEngine.shouldProcessAudioPcm())
        } finally {
            AudioAnalysisEngine.releaseVisualizerConsumer()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Notification & MediaButton Immediate Dispatch (Zero 350ms Delay)
    // -------------------------------------------------------------------------

    private fun createSilentWavFixture(name: String, durationSeconds: Int = 4): java.io.File {
        val sampleRate = 8000
        val sampleCount = sampleRate * durationSeconds
        val dataSize = sampleCount * 2
        val wavBuf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        wavBuf.put("RIFF".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(36 + dataSize)
        wavBuf.put("WAVE".toByteArray(Charsets.US_ASCII))
        wavBuf.put("fmt ".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(16)
        wavBuf.putShort(1.toShort())
        wavBuf.putShort(1.toShort())
        wavBuf.putInt(sampleRate)
        wavBuf.putInt(sampleRate * 2)
        wavBuf.putShort(2.toShort())
        wavBuf.putShort(16.toShort())
        wavBuf.put("data".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(dataSize)
        val out = java.io.File(context.cacheDir, name)
        out.writeBytes(wavBuf.array())
        return out
    }

    @Test
    fun `dedicated media transport keys dispatch immediately without 350ms delay while HEADSETHOOK retains multi-tap`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val pm = ObsidianApplication.playerManager
        val wav1 = createSilentWavFixture("test_key_1.wav")
        val wav2 = createSilentWavFixture("test_key_2.wav")
        val wav3 = createSilentWavFixture("test_key_3.wav")
        val t1 = DownloadedTrack(id = 7101L, title = "Track One", artist = "Obsidian", album = "Test", durationSeconds = 180, localFilePath = wav1.absolutePath)
        val t2 = DownloadedTrack(id = 7102L, title = "Track Two", artist = "Obsidian", album = "Test", durationSeconds = 180, localFilePath = wav2.absolutePath)
        val t3 = DownloadedTrack(id = 7103L, title = "Track Three", artist = "Obsidian", album = "Test", durationSeconds = 180, localFilePath = wav3.absolutePath)

        try {
            pm.playPlaylist(listOf(t1, t2, t3), startIndex = 0, isShuffle = false)
            ShadowLooper.idleMainLooper()
            assertEquals(7101L, pm.getCurrentTrack()?.id)

            // 1. KEYCODE_MEDIA_PLAY_PAUSE must toggle IMMEDIATELY (0ms — no 350ms postDelayed!)
            val wasPlayWhenReady = pm.playWhenReady()
            val handledPlayPause = service.dispatchMediaButtonKeyEventForTesting(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            )
            assertTrue("KEYCODE_MEDIA_PLAY_PAUSE must be handled", handledPlayPause)
            ShadowLooper.idleMainLooper()
            assertEquals(
                "KEYCODE_MEDIA_PLAY_PAUSE must immediately toggle playWhenReady without waiting 350ms",
                !wasPlayWhenReady,
                pm.playWhenReady()
            )

            // 2. KEYCODE_MEDIA_NEXT dispatches immediately
            val handledNext = service.dispatchMediaButtonKeyEventForTesting(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)
            )
            assertTrue(handledNext)
            ShadowLooper.idleMainLooper()
            assertEquals("KEYCODE_MEDIA_NEXT must advance track immediately", 7102L, pm.getCurrentTrack()?.id)

            // 3. Verify command latency telemetry stayed instant (well under the 350ms debounce;
            // 150ms tolerates shared-CI wall-clock jitter while still catching a debounce regression)
            val health = AudioLatencyDiagnosticEngine.captureRuntimeHealthSnapshot()
            assertTrue("Command dispatch latency must be < 150ms (was ${health.maxCommandDispatchLatencyMs}ms)", health.maxCommandDispatchLatencyMs < 150L)

            // 4. KEYCODE_HEADSETHOOK retains single-tap delayed dispatch (240ms) and does not fire before window
            pm.pause()
            ShadowLooper.idleMainLooper()
            assertFalse(pm.playWhenReady())
            val handledHook = service.dispatchMediaButtonKeyEventForTesting(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK)
            )
            assertTrue(handledHook)
            // Immediately after tap (before 240ms window), playWhenReady must still be false
            ShadowLooper.idleMainLooper()
            assertFalse("KEYCODE_HEADSETHOOK must wait for multi-tap window before firing", pm.playWhenReady())
            // Advance Robolectric main looper past the 240ms multi-tap window
            ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            assertTrue("Single KEYCODE_HEADSETHOOK tap must toggle play/pause after multi-tap window", pm.playWhenReady())
        } finally {
            pm.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
            wav1.delete()
            wav2.delete()
            wav3.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Rapid Prev/Next, Background Service Actions, WakeLock & Stale Art Guard
    // -------------------------------------------------------------------------

    @Test
    fun `background notification commands work without Activity, handle rapid skips, release WakeLock on pause, and reject stale art`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val pm = ObsidianApplication.playerManager
        val wav1 = createSilentWavFixture("test_notif_1.wav")
        val wav2 = createSilentWavFixture("test_notif_2.wav")
        val wav3 = createSilentWavFixture("test_notif_3.wav")
        val tracks = listOf(
            DownloadedTrack(id = 8101L, title = "Alpha", artist = "Band", album = "LP", durationSeconds = 180, localFilePath = wav1.absolutePath),
            DownloadedTrack(id = 8102L, title = "Beta", artist = "Band", album = "LP", durationSeconds = 180, localFilePath = wav2.absolutePath),
            DownloadedTrack(id = 8103L, title = "Gamma", artist = "Band", album = "LP", durationSeconds = 180, localFilePath = wav3.absolutePath)
        )

        try {
            // Simulate Activity completely destroyed / backgrounded
            DevicePerformanceManager.onForegroundChanged(false)
            pm.playPlaylist(tracks, startIndex = 0, isShuffle = false)
            ShadowLooper.idleMainLooper()

            // Start foreground service once
            service.onStartCommand(Intent(service, ObsidianPlaybackService::class.java), 0, 1)
            ShadowLooper.idleMainLooper()
            assertTrue(ObsidianPlaybackService.isServiceNotificationActive())

            // Warm notification ACTION_NEXT command
            service.onStartCommand(
                Intent(service, ObsidianPlaybackService::class.java).apply {
                    action = ObsidianPlaybackService.ACTION_NEXT
                },
                0,
                2
            )
            ShadowLooper.idleMainLooper()
            assertEquals("ACTION_NEXT must advance to Track 2", 8102L, pm.getCurrentTrack()?.id)

            // Wait just 100ms (> 80ms bounce guard, well below old 450ms drop window) and send second rapid ACTION_NEXT
            Thread.sleep(100L)
            service.onStartCommand(
                Intent(service, ObsidianPlaybackService::class.java).apply {
                    action = ObsidianPlaybackService.ACTION_NEXT
                },
                0,
                3
            )
            ShadowLooper.idleMainLooper()
            assertEquals("Rapid second ACTION_NEXT after 100ms must NOT be dropped", 8103L, pm.getCurrentTrack()?.id)

            // Verify stale artwork from Track 1 (Alpha) CANNOT overwrite Track 3 (Gamma)
            val staleArt = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val freshArt = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            service.onTrackArtworkLoaded(tracks[2], freshArt, isFallback = false)
            service.onTrackArtworkLoaded(tracks[0], staleArt, isFallback = false)
            ShadowLooper.idleMainLooper()
            val pinnedForGamma = service.getPinnedArtworkBitmap(tracks[2])
            assertNotNull("Fresh artwork for current track Gamma must remain pinned", pinnedForGamma)
            assertNull("Stale artwork for Alpha must NOT be pinned", service.getPinnedArtworkBitmap(tracks[0]))

            // Pause playback and verify WakeLock is NOT held indefinitely while paused
            pm.pause()
            ObsidianPlaybackService.updateNotification()
            ShadowLooper.idleMainLooper()
            val wakeLockField = ObsidianPlaybackService::class.java.getDeclaredField("wakeLock").apply { isAccessible = true }
            val wl = wakeLockField.get(service) as? android.os.PowerManager.WakeLock
            if (wl != null) {
                assertFalse("WakeLock must be released when playback is paused", wl.isHeld)
            }
        } finally {
            pm.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
            wav1.delete()
            wav2.delete()
            wav3.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Audio Focus Interruption & Diagnostic Root-Cause Classification
    // -------------------------------------------------------------------------

    @Test
    fun `audio focus coordinator preserves transient resume and permanent pause semantics`() {
        val transientRegains = AtomicInteger(0)
        val permanentLosses = AtomicInteger(0)
        val dualDeck = com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine(context)
        val coordinator = AudioFocusCoordinator(
            context = context,
            dualDeckEngine = dualDeck,
            onPrimaryFocusLost = { permanentLosses.incrementAndGet() },
            onTransientFocusRegained = { transientRegains.incrementAndGet() },
            onHeadsetAutoResumeRequested = {},
            onAudioRouteChangedReattachDsp = {}
        )
        try {
            // Transient interruption (e.g. navigation prompt / call) -> resume on regain
            coordinator.onPlaybackSuppressionReasonChanged(
                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
                primaryPlayWhenReady = true
            )
            assertEquals(0, transientRegains.get())

            coordinator.onPlaybackSuppressionReasonChanged(
                Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                primaryPlayWhenReady = true
            )
            assertEquals(1, transientRegains.get())

            // Permanent loss (e.g. another music/video app taking exclusive focus)
            coordinator.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
            )
            assertEquals(1, permanentLosses.get())
        } finally {
            coordinator.release()
        }
    }

    @Test
    fun `diagnostic root cause classifier distinguishes DSP overload, decoder starvation, CPU scheduling, AudioTrack underrun, and command delay`() {
        val balancedCfg = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 6144L,
            cpuCores = 8
        )
        val healthyDsp = DspRealtimeTelemetry(
            processedBuffers = 100,
            lastExecUs = 1200,
            maxExecUs = 2500,
            avgExecUs = 1400,
            lastBudgetUs = 21333,
            budgetOverrunCount = 0,
            isNeutralBypass = false
        )
        val overloadedDsp = healthyDsp.copy(maxExecUs = 25000, budgetOverrunCount = 3)

        assertEquals(
            AudioRootCauseCategory.HEALTHY,
            AudioLatencyDiagnosticEngine.classifyRootCause(0, 0L, healthyDsp, 8L, balancedCfg)
        )
        assertEquals(
            AudioRootCauseCategory.DSP_OVERLOAD,
            AudioLatencyDiagnosticEngine.classifyRootCause(2, 50L, overloadedDsp, 8L, balancedCfg)
        )
        assertEquals(
            AudioRootCauseCategory.DECODER_STARVATION,
            AudioLatencyDiagnosticEngine.classifyRootCause(2, 600L, healthyDsp, 8L, balancedCfg)
        )
        assertEquals(
            AudioRootCauseCategory.CPU_SCHEDULING_DELAY,
            AudioLatencyDiagnosticEngine.classifyRootCause(2, 180L, healthyDsp, 8L, balancedCfg)
        )
        assertEquals(
            AudioRootCauseCategory.AUDIOTRACK_UNDERRUN,
            AudioLatencyDiagnosticEngine.classifyRootCause(2, 40L, healthyDsp, 8L, balancedCfg)
        )
        assertEquals(
            AudioRootCauseCategory.SERVICE_COMMAND_DELAY,
            AudioLatencyDiagnosticEngine.classifyRootCause(0, 0L, healthyDsp, 350L, balancedCfg)
        )
    }
}
