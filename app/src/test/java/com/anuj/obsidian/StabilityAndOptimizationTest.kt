@file:Suppress("DEPRECATION")
@file:OptIn(coil.annotation.ExperimentalCoilApi::class)
package com.anuj.obsidian

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.remote.NetworkFailureCategory
import com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.AudioOffloadController
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.theme.AudioPaletteHelper
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.FreeVisualizerFactory
import com.anuj.obsidian.ui.visualizer.FreeVisualizerType
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.ui.visualizer.buildPreferredGlesVersions
import com.anuj.obsidian.ui.visualizer.detectSupportedGlesVersion
import com.anuj.obsidian.ui.visualizer.selectGlesVersionFromReq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.UnknownHostException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StabilityAndOptimizationTest {

    @After
    fun tearDown() {
        DevicePerformanceManager.onForegroundChanged(true)
        DevicePerformanceManager.resetRuntimeThrottle()
        AudioAnalysisEngine.updatePerformanceCadence(enabled = true, frameDelayMs = 16L)
        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
    }

    @Test
    fun `pcm processor flushes tap buffer mid-loop on oversized frames without losing samples`() {
        AudioAnalysisEngine.acquireVisualizerConsumer()
        HardwareVisualizerBuffer.acquireRawPcmConsumer()
        try {
            val processor = ObsidianPcmDspAudioProcessor()
            processor.updateState(ObsidianDspState(isMasterEnabled = false))
            processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
            processor.flush()

            // 4096 stereo frames = 8192 samples (far larger than 1024-sample tap buffer)
            val totalFrames = 4096
            val byteSize = totalFrames * 4
            val input = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
            for (i in 0 until totalFrames) {
                val sample = ((i % 64) * 400).toShort()
                input.putShort(sample)
                input.putShort((-sample).toShort())
            }
            input.flip()

            processor.queueInput(input)
            assertEquals(0, input.remaining())

            val output = processor.getOutput()
            assertEquals(byteSize, output.remaining())
            assertTrue(HardwareVisualizerBuffer.hasRecentFloatPcm())

            val tapDrain = FloatArray(1024)
            val packed = HardwareVisualizerBuffer.consumeFloatPcmPacked(tapDrain)
            assertTrue(packed != 0)
            assertEquals(2, packed and 0xFF)
            assertTrue((packed ushr 8) > 0)
            processor.reset()
        } finally {
            HardwareVisualizerBuffer.releaseRawPcmConsumer()
            AudioAnalysisEngine.releaseVisualizerConsumer()
        }
    }

    @Test
    fun `pcm processor flushes tap buffer mid-loop with active DSP processing enabled`() {
        AudioAnalysisEngine.acquireVisualizerConsumer()
        HardwareVisualizerBuffer.acquireRawPcmConsumer()
        try {
            val processor = ObsidianPcmDspAudioProcessor()
            processor.updateState(
                ObsidianDspState(
                    isMasterEnabled = true,
                    isEqEnabled = true,
                    eqGains = List(10) { 2.5f }
                )
            )
            processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            processor.flush()

            val totalFrames = 3072
            val byteSize = totalFrames * 4
            val input = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
            for (i in 0 until totalFrames) {
                input.putShort(12000)
                input.putShort(-12000)
            }
            input.flip()

            processor.queueInput(input)
            val output = processor.getOutput()
            assertEquals(byteSize, output.remaining())
            assertTrue(HardwareVisualizerBuffer.hasRecentFloatPcm())
            processor.reset()
        } finally {
            HardwareVisualizerBuffer.releaseRawPcmConsumer()
            AudioAnalysisEngine.releaseVisualizerConsumer()
        }
    }

    @Test
    fun `gles version selection and fallback preference order covers ES3 and legacy ES2 GPUs`() {
        assertEquals(2, selectGlesVersionFromReq(0))
        assertEquals(2, selectGlesVersionFromReq(0x00020000))
        assertEquals(3, selectGlesVersionFromReq(0x00030000))
        assertEquals(3, selectGlesVersionFromReq(0x00030002))

        assertArrayEquals(intArrayOf(3, 2), buildPreferredGlesVersions(3))
        assertArrayEquals(intArrayOf(2), buildPreferredGlesVersions(2))
        assertArrayEquals(intArrayOf(2), buildPreferredGlesVersions(0))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val version = detectSupportedGlesVersion(context)
        assertTrue(version == 2 || version == 3)
    }

    @Test
    fun `viewModel librarySortMode and descending direction persist across instances`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val prefs = app.getSharedPreferences("obsidian_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val store1 = ViewModelStore()
        try {
            val vm1 = ViewModelProvider(
                store1,
                ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            )[ObsidianViewModel::class.java]

            assertEquals("DATE_ADDED", vm1.librarySortMode.value)
            assertTrue(vm1.librarySortDescending.value)

            vm1.setLibrarySortMode("ARTIST")
            vm1.setLibrarySortDescending(false)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals("ARTIST", vm1.librarySortMode.value)
            assertFalse(vm1.librarySortDescending.value)
        } finally {
            store1.clear()
        }

        val store2 = ViewModelStore()
        try {
            val vm2 = ViewModelProvider(
                store2,
                ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            )[ObsidianViewModel::class.java]

            assertEquals("ARTIST", vm2.librarySortMode.value)
            assertFalse(vm2.librarySortDescending.value)
        } finally {
            store2.clear()
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun `device performance manager foreground and dynamic frame health lifecycle updates budget`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        DevicePerformanceManager.initialize(app)
        DevicePerformanceManager.onForegroundChanged(true)
        assertTrue(DevicePerformanceManager.isAppForeground)

        val highBudget = DevicePerformanceManager.applySettings(
            performanceMode = "smooth_60",
            fpsLimit = 60,
            visualizerMasterEnabled = true,
            context = app
        )
        assertNotNull(highBudget)
        assertEquals(highBudget, DevicePerformanceManager.budgetFlow.value)

        // Thermal/jank window drops FPS when app is foreground & visualizer active
        DevicePerformanceManager.reportFrameWindow(avgFrameMs = 38.0f, jankRatio = 0.60f)
        if (highBudget.tier != DevicePerformanceTier.POTATO) {
            assertTrue(DevicePerformanceManager.runtimeThrottleLevel > 0)
            assertTrue(DevicePerformanceManager.budgetFlow.value.targetFps <= 30)
        }

        // Background pause toggles foreground state cleanly
        DevicePerformanceManager.onForegroundChanged(false)
        assertFalse(DevicePerformanceManager.isAppForeground)
    }

    @Test
    fun `audio fingerprint computeSpectrumBands handles empty silent and short buffers safely`() {
        val emptyBands = AudioFingerprintRecognizer.computeSpectrumBands(ShortArray(0), count = 0, bandCount = 24)
        assertEquals(24, emptyBands.size)
        assertTrue(emptyBands.all { it == 0f })

        val silentBands = AudioFingerprintRecognizer.computeSpectrumBands(ShortArray(1024), count = 1024, bandCount = 16)
        assertEquals(16, silentBands.size)
        assertTrue(silentBands.all { it == 0f })

        val shortSignal = ShortArray(128) { i -> (kotlin.math.sin(i * 0.25) * 16000.0).toInt().toShort() }
        val activeBands = AudioFingerprintRecognizer.computeSpectrumBands(shortSignal, count = shortSignal.size, bandCount = 12)
        assertEquals(12, activeBands.size)
        assertTrue(activeBands.all { it.isFinite() && it in 0f..1f })
        assertTrue(activeBands.any { it > 0f })
    }

    @Test
    fun `audio palette helper harmonizes dark and light studio palettes cleanly`() {
        val darkPalette = AudioPaletteHelper.createHarmonizedThemePalette(
            primary = Color(0xFF00E5FF),
            secondary = Color(0xFF7C4DFF),
            bg = Color(0xFF060E14)
        )
        assertEquals(Color(0xFFF8FAFC), darkPalette.textPrimary)
        assertEquals(Color(0xFF060E14), darkPalette.background)
        assertTrue(darkPalette.surfaceCard != darkPalette.background)
        assertTrue(darkPalette.surfaceElevated != darkPalette.background)

        val lightPalette = AudioPaletteHelper.createHarmonizedThemePalette(
            primary = Color(0xFF0066CC),
            secondary = Color(0xFF6200EE),
            bg = Color(0xFFF6F8FA)
        )
        assertEquals(Color(0xFF0F172A), lightPalette.textPrimary)
        assertEquals(Color(0xFFF6F8FA), lightPalette.background)
        assertTrue(lightPalette.surfaceCard != lightPalette.background)
    }

    @Test
    fun `free visualizer library renders safely on zero-area tiny and normal canvases`() {
        val factory = FreeVisualizerFactory()
        val sampleData = ByteArray(64) { ((it * 7) and 0xFF).toByte() }
        val sizes = listOf(1 to 1, 2 to 2, 160 to 80)

        for (type in FreeVisualizerType.entries) {
            val visualizer = factory.createVisualizer(type)
            visualizer.setSpeed(Float.NaN)
            visualizer.setColors(Color(0xFF00E5FF), Color(0xFFFF4081), Color(0xFFFFD740))

            for ((w, h) in sizes) {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(bmp)
                    visualizer.render(canvas, null, null)
                    visualizer.render(canvas, ByteArray(0), ByteArray(0))
                    visualizer.render(canvas, sampleData, sampleData)
                } finally {
                    bmp.recycle()
                }
            }
        }
    }

    @Test
    fun `visualizer library getPresetById returns valid fallback for unknown preset ids`() {
        val preset = VisualizerLibrary.getPresetById(-999999)
        assertNotNull(preset)
        assertTrue(preset.name.isNotBlank())
    }

    @Test
    fun `audio analysis engine wait-free pcm feed produces valid snapshot and toggles cadence safely`() {
        AudioAnalysisEngine.updatePerformanceCadence(enabled = false, frameDelayMs = 66L)
        assertFalse(AudioAnalysisEngine.isVisualizerSamplingEnabled())

        AudioAnalysisEngine.updatePerformanceCadence(enabled = true, frameDelayMs = 16L)
        assertTrue(AudioAnalysisEngine.isVisualizerSamplingEnabled())

        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.PLAYING)
        val stereoSignal = FloatArray(1024) { i ->
            kotlin.math.sin(i * 0.18).toFloat() * 0.8f
        }
        AudioAnalysisEngine.feedPcmSamples(stereoSignal, count = stereoSignal.size, channels = 2)
        Thread.sleep(60L)

        val state = AudioAnalysisEngine.getVisualizationState()
        assertEquals(AudioAnalysisEngine.BANDS_COUNT, state.normalizedBins.size)
        assertEquals(AudioAnalysisEngine.WAVEFORM_COUNT, state.waveform.size)
        assertTrue(state.normalizedBins.all { it.isFinite() && it in 0f..1f })
        assertTrue(state.waveform.all { it.isFinite() && it in -1f..1f })
    }

    @Test
    fun `provider network diagnostics unwraps deep cause chains safely without throwing`() {
        var deep: Throwable = UnknownHostException("api.saavn.dev")
        repeat(12) { idx ->
            deep = IOException("wrapper_$idx", deep)
        }
        val category = ProviderNetworkDiagnostics.classifyNetworkFailure(deep)
        assertEquals(NetworkFailureCategory.IO_FAILURE, category)

        var shallow: Throwable = UnknownHostException("Unable to resolve host")
        repeat(4) { idx ->
            shallow = IOException("wrapper_$idx", shallow)
        }
        assertEquals(NetworkFailureCategory.DNS_RESOLUTION_FAILURE, ProviderNetworkDiagnostics.classifyNetworkFailure(shallow))
    }

    @Test
    fun `audio offload controller enforces software tap exclusions strictly`() {
        assertTrue(
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = true,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = true,
                isProjectMActive = false,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = true,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = false
            )
        )
    }

    @Test
    fun `projectM native session stack restores prior session when overlay session destroys`() {
        val baseSession = ProjectMNative.createSession()
        assertTrue(ProjectMNative.isSessionActive(baseSession))

        val studioSession = ProjectMNative.createSession()
        assertTrue(ProjectMNative.isSessionActive(studioSession))
        assertFalse(ProjectMNative.isSessionActive(baseSession))

        ProjectMNative.destroySession(studioSession)
        assertFalse(ProjectMNative.isSessionActive(studioSession))
        assertTrue(ProjectMNative.isSessionActive(baseSession))

        ProjectMNative.destroySession(baseSession)
        assertFalse(ProjectMNative.isSessionActive(baseSession))
    }

    @Test
    fun `audio player manager scrubbing defers seek until finger release and holds target during settle window`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val manager = AudioPlayerManager(context, scope)
        try {
            // Active finger scrub: must mark isUserSeeking without committing ExoPlayer seek yet
            manager.seekTo(42.5f, isScrubbing = true)
            assertTrue(manager.isUserSeeking)
            assertTrue(manager.isSettlingSeek())
            assertEquals(42500L, manager.getCurrentPositionMs())
            assertEquals(0L, manager.lastSeekCommitTimeMs)

            // Finger release: commits seek target; once ExoPlayer reaches 75000ms, settling completes
            manager.seekTo(75.0f, isScrubbing = false)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(manager.isUserSeeking)
            assertTrue(manager.lastSeekCommitTimeMs > 0L)
            assertEquals(75000L, manager.getCurrentPositionMs())
            assertFalse(manager.isSettlingSeek())

            // Simulate ExoPlayer asynchronously lagging behind a fresh seek commit (>1200ms delta inside 1200ms window)
            manager.lastSeekTargetPositionMs = 95000L
            manager.lastSeekCommitTimeMs = System.currentTimeMillis()
            assertTrue(manager.isSettlingSeek())
            assertEquals(95000L, manager.getCurrentPositionMs())

            // Non-finite or negative seek inputs clamp cleanly to >= 0
            manager.seekTo(Float.NaN, isScrubbing = false)
            assertEquals(0L, manager.getCurrentPositionMs())
            manager.seekTo(-25.0f, isScrubbing = false)
            assertEquals(0L, manager.getCurrentPositionMs())
        } finally {
            manager.release()
            scope.cancel()
        }
    }

    @Test
    fun `dsp processor and convolver handle concurrent config updates and queueInput without throwing`() {
        val processor = ObsidianPcmDspAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        processor.convolverEngine.generateSyntheticImpulse(decayTimeMs = 250, sampleRate = 44100)

        val stopFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val writerThread = Thread {
            var toggle = false
            while (!stopFlag.get()) {
                toggle = !toggle
                processor.setEqBandCount(if (toggle) 31 else 10)
                processor.updateState(
                    ObsidianDspState(
                        isMasterEnabled = true,
                        isEqEnabled = true,
                        eqGains = List(31) { if (toggle) 2.0f else -1.5f },
                        isTubeEnabled = toggle,
                        isBassEnabled = true,
                        bassGainDb = 3.0f,
                        isConvolverEnabled = toggle,
                        convolverWetPercent = 25f
                    )
                )
                processor.convolverEngine.generateSyntheticImpulse(decayTimeMs = if (toggle) 200 else 350, sampleRate = 44100)
                Thread.yield()
            }
        }

        writerThread.start()
        try {
            val frames = 512
            val byteSize = frames * 4
            repeat(15) {
                val input = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
                for (f in 0 until frames) {
                    val sample = (kotlin.math.sin(f * 0.1) * 10000.0).toInt().toShort()
                    input.putShort(sample)
                    input.putShort(sample)
                }
                input.flip()
                processor.queueInput(input)
                val out = processor.getOutput()
                assertEquals(byteSize, out.remaining())
            }
        } finally {
            stopFlag.set(true)
            writerThread.join(2000L)
            processor.reset()
        }
    }

    @Test
    fun `crash loop manager tracks consecutive startup crashes and recovers non-destructively`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        CrashLoopManager.restartWithoutWiping(app)
        CrashLoopManager.markHealthyLaunch(
            context = app,
            elapsedSinceStartMs = CrashLoopManager.STARTUP_CRASH_WINDOW_MS,
            criticalStartupCompleted = true
        )
        val initial = CrashLoopManager.readState(app)
        assertFalse(initial.isCrashLoopActive)
        assertEquals(0, initial.consecutiveStartupCrashes)

        val t0 = 1_000_000L
        CrashLoopManager.recordStartupCrash(app, "Boot failure 1", nowMs = t0)
        assertFalse(CrashLoopManager.readState(app).isCrashLoopActive)
        CrashLoopManager.recordStartupCrash(app, "Boot failure 2", nowMs = t0 + 2_000L)
        assertFalse(CrashLoopManager.readState(app).isCrashLoopActive)
        CrashLoopManager.recordStartupCrash(app, "Boot failure 3", nowMs = t0 + 4_000L)

        val active = CrashLoopManager.readState(app)
        assertTrue(active.isCrashLoopActive)
        assertEquals(3, active.consecutiveStartupCrashes)
        assertEquals("Boot failure 3", active.crashMessage)

        CrashLoopManager.restartWithoutWiping(app)
        val restarted = CrashLoopManager.readState(app)
        assertFalse(restarted.isCrashLoopActive)
        assertEquals(0, restarted.consecutiveStartupCrashes)
    }

    @Test
    fun `milkdrop shader compiler emits gles2 derivative fallback stubs after precision declaration`() {
        val diagnostics = mutableListOf<com.anuj.obsidian.ui.visualizer.PresetDiagnostic>()
        val hlsl = listOf(
            "shader_body {",
            "float2 dx = ddx(uv);",
            "float2 dy = ddy(uv);",
            "ret = tex2D(sampler_main, uv + dx * 0.1 + dy * 0.1);",
            "}"
        )
        val ir = com.anuj.obsidian.ui.visualizer.MilkdropShaderCompiler.compileShaderBlock(
            rawLines = hlsl,
            isWarp = true,
            diagnostics = diagnostics
        )
        assertTrue(ir.isValid)
        val precisionIdx = ir.glslSource.indexOf("precision mediump float;")
        val ifndefIdx = ir.glslSource.indexOf("#ifndef GL_OES_standard_derivatives")
        assertTrue(precisionIdx >= 0)
        assertTrue(ifndefIdx > precisionIdx)
        assertTrue(ir.glslSource.contains("vec2 dFdx(vec2 v)"))
        assertTrue(ir.glslSource.contains("vec2 dFdy(vec2 v)"))
    }

    @Test
    fun `shuffle manager handles empty context and out of bounds queue operations safely`() {
        val manager = com.anuj.obsidian.ui.player.ShuffleManager()
        manager.setPlaybackContext(
            context = com.anuj.obsidian.data.model.PlaybackContext(),
            startIndex = 5,
            shuffle = true
        )
        assertTrue(manager.getShuffledEntries().isEmpty())

        for (mode in com.anuj.obsidian.ui.player.ShuffleMode.entries) {
            manager.setShuffleMode(mode, currentTrack = null)
        }
        assertEquals(null, manager.removeTrackAtIndex(-1))
        assertEquals(null, manager.removeTrackAtIndex(99))
        assertFalse(manager.moveTrackInQueue(0, 1))
        assertFalse(manager.swapQueueTracks(0, 2))
        assertTrue(manager.clearQueueAfterIndex(0).isEmpty())
    }

    @Test
    fun `milkdrop gpu renderer computes even scaled offscreen fbo dimensions within budget cap`() {
        val renderer = com.anuj.obsidian.ui.visualizer.MilkdropGpuRenderer(meshGridX = 24, meshGridY = 18)
        val (fboW, fboH) = renderer.computeScaledFboDimensions(w = 1440, h = 3200, capEdgePx = 640f)
        assertTrue(fboW in 64..640)
        assertTrue(fboH in 64..640)
        assertEquals(0, fboW % 2)
        assertEquals(0, fboH % 2)
        assertEquals(640, maxOf(fboW, fboH))

        val (tinyW, tinyH) = renderer.computeScaledFboDimensions(w = 0, h = -10, capEdgePx = 360f)
        assertEquals(64, tinyW)
        assertEquals(64, tinyH)
    }

    @Test
    fun `playback engine core fromId honors LEGACY_MEDIA3 and OBSIDIAN_ENGINE selections`() {
        assertEquals(
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.LEGACY_MEDIA3,
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.fromId("LEGACY_MEDIA3")
        )
        assertEquals(
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.LEGACY_MEDIA3,
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.fromId("legacy_media3")
        )
        assertEquals(
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.OBSIDIAN_ENGINE,
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.fromId("OBSIDIAN_ENGINE")
        )
        assertEquals(
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.OBSIDIAN_ENGINE,
            com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore.fromId(null)
        )
    }

    @Test
    fun `hardware visualizer buffer consumes back-to-back sub-millisecond pcm frames via sequence counter`() {
        val sampleA = FloatArray(128) { 0.25f }
        val sampleB = FloatArray(128) { -0.5f }
        val out = FloatArray(128)

        HardwareVisualizerBuffer.publishFloatPcm(sampleA, 128, 2)
        val packedA = HardwareVisualizerBuffer.consumeFloatPcmPacked(out)
        assertTrue(packedA != 0)
        assertEquals(0.25f, out[0], 0.001f)

        // Second immediate publish within the same millisecond must still be consumed
        HardwareVisualizerBuffer.publishFloatPcm(sampleB, 128, 2)
        val packedB = HardwareVisualizerBuffer.consumeFloatPcmPacked(out)
        assertTrue(packedB != 0)
        assertEquals(-0.5f, out[0], 0.001f)

        // Repeated consume without a new publish returns 0
        assertEquals(0, HardwareVisualizerBuffer.consumeFloatPcmPacked(out))
    }

    @Test
    fun `pcm processor and dj eq processor preserve unaligned trailing bytes smaller than one frame`() {
        val pcmProcessor = ObsidianPcmDspAudioProcessor()
        pcmProcessor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        pcmProcessor.flush()

        // 4 bytes per stereo 16-bit frame; pass 10 bytes = 2 full frames (8 bytes) + 2 leftover bytes
        val mixedBypassInput = ByteBuffer.allocateDirect(10).order(ByteOrder.nativeOrder())
        repeat(5) { mixedBypassInput.putShort((it + 1).toShort()) }
        mixedBypassInput.flip()

        pcmProcessor.updateState(ObsidianDspState(isMasterEnabled = false))
        pcmProcessor.queueInput(mixedBypassInput)
        assertEquals(2, mixedBypassInput.remaining())
        assertEquals(8, pcmProcessor.getOutput().remaining())

        // Sub-frame input (< 4 bytes) must remain unconsumed
        val tinyInput = ByteBuffer.allocateDirect(2).order(ByteOrder.nativeOrder())
        tinyInput.putShort(123)
        tinyInput.flip()
        pcmProcessor.queueInput(tinyInput)
        assertEquals(2, tinyInput.remaining())

        // Active DSP path must also leave the 2 trailing bytes unconsumed
        val mixedActiveInput = ByteBuffer.allocateDirect(10).order(ByteOrder.nativeOrder())
        repeat(5) { mixedActiveInput.putShort(((it + 1) * 200).toShort()) }
        mixedActiveInput.flip()
        pcmProcessor.updateState(ObsidianDspState(isMasterEnabled = true, isEqEnabled = true, eqGains = List(10) { 2.0f }))
        pcmProcessor.queueInput(mixedActiveInput)
        assertEquals(2, mixedActiveInput.remaining())
        assertEquals(8, pcmProcessor.getOutput().remaining())
        pcmProcessor.reset()

        val djProcessor = com.anuj.obsidian.audio.dj.DjThreeBandEqProcessor()
        djProcessor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        djProcessor.flush()

        val djInput = ByteBuffer.allocateDirect(10).order(ByteOrder.nativeOrder())
        repeat(5) { djInput.putShort(((it + 1) * 150).toShort()) }
        djInput.flip()
        djProcessor.setBandGains(1.25f, 1.0f, 0.9f)
        djProcessor.queueInput(djInput)
        assertEquals(2, djInput.remaining())
        assertEquals(8, djProcessor.getOutput().remaining())
        djProcessor.reset()
    }

    @Test
    fun `dual deck engine updates active and secondary deck references cleanly on swap and release`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine(context)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
        val initialPrimary = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
        val deckB = engine.getOrCreateSecondaryDeck(mediaSourceFactory)
        try {
            assertEquals(com.anuj.obsidian.audio.dualdeck.ObsidianDeckId.DECK_A, engine.activeDeck)
            assertTrue(engine.secondaryDeckPlayer === deckB)

            engine.markCueStarted(42L)
            val newActive = engine.swapDecks(initialPrimary)
            assertEquals(com.anuj.obsidian.audio.dualdeck.ObsidianDeckId.DECK_B, newActive)
            assertTrue(engine.secondaryDeckPlayer === initialPrimary)
            assertEquals(-1L, engine.cuedRequestTrackId)
        } finally {
            engine.releaseSecondaryDeck()
            deckB.release()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `permission helper launch intents always target MainActivity with optional tile resume extra`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val regularIntent = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityIntent(
            context = context,
            resumeFromTile = false
        )
        assertEquals(MainActivity::class.java.name, regularIntent.component?.className)
        assertEquals(android.content.Intent.ACTION_MAIN, regularIntent.action)
        assertTrue(regularIntent.categories.orEmpty().contains(android.content.Intent.CATEGORY_LAUNCHER))
        assertFalse(regularIntent.getBooleanExtra("obsidian_tile_resume", false))

        val tileResumeIntent = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityIntent(
            context = context,
            resumeFromTile = true
        )
        assertEquals(MainActivity::class.java.name, tileResumeIntent.component?.className)
        assertTrue(tileResumeIntent.getBooleanExtra("obsidian_tile_resume", false))

        val settingsIntent = com.anuj.obsidian.util.ObsidianPermissionHelper.createAppSettingsIntent(context)
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settingsIntent.action)

        val pendingLaunch = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
            context = context,
            requestCode = 0,
            resumeFromTile = true
        )
        assertNotNull(pendingLaunch)
    }

    @Test
    fun `music api service normalizes metadata only flags strictly from playable providers and stream urls`() {
        val lazySpotify = com.anuj.obsidian.data.model.SearchResultItem(
            id = "spotify_track_1",
            title = "Night Drive",
            artist = "Obsidian Artist",
            album = "Neon",
            durationSeconds = 215,
            coverUrl = "",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Spotify",
            isrc = "",
            releaseYear = "2024",
            streamUrl = "",
            isMetadataOnly = true
        )
        val lazyYtm = lazySpotify.copy(id = "ytm_999", provider = "YouTube Music", isMetadataOnly = true)
        val directStream = lazySpotify.copy(
            id = "saavn_123",
            provider = "JioSaavn",
            streamUrl = "https://aac.saavncdn.com/123/full_320.mp4",
            isMetadataOnly = true
        )

        val streamEnabled = setOf("jiosaavn", "deezer", "spotify-web")
        assertTrue(com.anuj.obsidian.data.remote.MusicApiService.canResolveStreamsOnDemand(streamEnabled))
        val normalizedWithStream = com.anuj.obsidian.data.remote.MusicApiService.normalizeItemsPlayability(
            items = listOf(lazySpotify, lazyYtm, directStream),
            enabledIds = streamEnabled
        )
        assertTrue(normalizedWithStream.none { it.isMetadataOnly })

        val metaOnlyEnabled = setOf("deezer", "spotify-web")
        assertFalse(com.anuj.obsidian.data.remote.MusicApiService.canResolveStreamsOnDemand(metaOnlyEnabled))
        val normalizedMetaOnly = com.anuj.obsidian.data.remote.MusicApiService.normalizeItemsPlayability(
            items = listOf(lazySpotify, lazyYtm, directStream),
            enabledIds = metaOnlyEnabled
        )
        assertTrue(normalizedMetaOnly[0].isMetadataOnly)
        assertTrue(normalizedMetaOnly[1].isMetadataOnly)
        assertFalse(normalizedMetaOnly[2].isMetadataOnly)
    }

    @Test
    fun `audio analysis scanner goertzel power isolates target frequency and guards edge inputs`() {
        val sampleRate = 44100.0
        val n = 2048
        val targetFreq = 440.0
        val tone = FloatArray(n) { i ->
            kotlin.math.sin(2.0 * Math.PI * targetFreq * i / sampleRate).toFloat()
        }

        val onFreqPower = com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.goertzelPower(
            samples = tone,
            offset = 0,
            length = n,
            targetFreqHz = targetFreq,
            sampleRate = sampleRate
        )
        val offFreqPower = com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.goertzelPower(
            samples = tone,
            offset = 0,
            length = n,
            targetFreqHz = 880.0,
            sampleRate = sampleRate
        )
        assertTrue(onFreqPower.isFinite() && onFreqPower > 1000.0)
        assertTrue(onFreqPower > offFreqPower * 100.0)

        assertEquals(
            0.0,
            com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.goertzelPower(tone, 0, 1, targetFreq, sampleRate),
            0.0001
        )
        assertEquals(
            0.0,
            com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.goertzelPower(tone, 0, n, targetFreq, 0.0),
            0.0001
        )
        assertEquals(
            0.0,
            com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.goertzelPower(tone, n - 10, 64, targetFreq, sampleRate),
            0.0001
        )
    }

    @Test
    fun `audio analysis engine handles multi-channel surround pcm feed cleanly without crashing`() {
        AudioAnalysisEngine.updatePerformanceCadence(enabled = true, frameDelayMs = 16L)
        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.PLAYING)

        // 5.1 surround interleaved (6 channels * 256 frames = 1536 floats)
        val surroundPcm = FloatArray(1536) { idx ->
            kotlin.math.sin((idx / 6) * 0.12).toFloat() * 0.6f
        }
        AudioAnalysisEngine.feedPcmSamples(surroundPcm, count = surroundPcm.size, channels = 6)
        Thread.sleep(50L)

        val state = AudioAnalysisEngine.getVisualizationState()
        assertEquals(AudioAnalysisEngine.BANDS_COUNT, state.normalizedBins.size)
        assertTrue(state.normalizedBins.all { it.isFinite() && it in 0f..1f })
        assertTrue(state.waveform.all { it.isFinite() && it in -1f..1f })
    }

    @Test
    fun `alac decoder fast-rejects non-alac formats and corrupt paths without throwing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nonAlacPaths = listOf(
            "/nonexistent/track.mp3",
            "/nonexistent/master.flac",
            "/nonexistent/audio.wav",
            "/nonexistent/stream.ogg",
            "/nonexistent/voice.opus",
            "/nonexistent/sacd.dsf",
            ""
        )
        for (path in nonAlacPaths) {
            assertFalse(com.anuj.obsidian.util.AlacAudioDecoder.isAlacFile(context, path))
        }

        // Corrupt .m4a file without valid ftyp box must also be rejected cleanly
        val tempDir = java.io.File(context.cacheDir, "alac_test").apply { mkdirs() }
        val fakeM4a = java.io.File(tempDir, "corrupt.m4a")
        try {
            fakeM4a.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08))
            assertFalse(com.anuj.obsidian.util.AlacAudioDecoder.isAlacFile(context, fakeM4a.absolutePath))
        } finally {
            fakeM4a.delete()
            tempDir.delete()
        }
    }

    @Test
    fun `jaudiotagger helper safely handles missing empty corrupt and unsupported files without decoding bitmaps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = java.io.File(context.cacheDir, "jtag_test").apply { mkdirs() }
        val emptyFlac = java.io.File(tempDir, "empty.flac")
        val corruptMp3 = java.io.File(tempDir, "corrupt.mp3")
        val opusFile = java.io.File(tempDir, "voice.opus")
        try {
            emptyFlac.writeBytes(ByteArray(0))
            corruptMp3.writeBytes(ByteArray(256) { (it * 13).toByte() })
            opusFile.writeBytes("OggS\u0000\u0002OpusHead".toByteArray())

            val missingMeta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = java.io.File(tempDir, "does_not_exist.flac").absolutePath,
                decodeArtworkBitmap = false
            )
            assertEquals(null, missingMeta.artworkBitmap)

            val emptyMeta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = emptyFlac.absolutePath,
                decodeArtworkBitmap = false
            )
            assertEquals(null, emptyMeta.artworkBitmap)

            val corruptMeta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = corruptMp3.absolutePath,
                decodeArtworkBitmap = false
            )
            assertEquals(null, corruptMeta.artworkBitmap)

            val opusMeta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = opusFile.absolutePath,
                decodeArtworkBitmap = false
            )
            assertEquals(null, opusMeta.artworkBitmap)
        } finally {
            emptyFlac.delete()
            corruptMp3.delete()
            opusFile.delete()
            tempDir.delete()
        }
    }

    @Test
    fun `saveOptimizedAlbumArt handles empty corrupt and valid images atomically without leaving temp files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = java.io.File(context.cacheDir, "art_opt_test").apply { mkdirs() }
        val targetCorrupt = java.io.File(tempDir, "corrupt.jpg")
        val targetValid = java.io.File(tempDir, "valid.jpg")
        try {
            // Empty bytes: no crash, no file written
            com.anuj.obsidian.data.local.AudioMetadataExtractor.saveOptimizedAlbumArt(ByteArray(0), targetCorrupt)
            assertFalse(targetCorrupt.exists())

            // Corrupt non-image bytes: no crash, no leftover .tmp files
            com.anuj.obsidian.data.local.AudioMetadataExtractor.saveOptimizedAlbumArt(
                ByteArray(128) { 0x5A },
                targetCorrupt
            )
            assertTrue(tempDir.listFiles()?.none { it.name.endsWith(".tmp") } == true)

            // Valid bitmap bytes: atomic output written cleanly
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val validBytes = java.io.ByteArrayOutputStream().use { baos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                bmp.recycle()
                baos.toByteArray()
            }
            com.anuj.obsidian.data.local.AudioMetadataExtractor.saveOptimizedAlbumArt(validBytes, targetValid)
            assertTrue(targetValid.exists() && targetValid.length() > 64L)
            assertTrue(tempDir.listFiles()?.none { it.name.endsWith(".tmp") } == true)
        } finally {
            targetCorrupt.delete()
            targetValid.delete()
            tempDir.delete()
        }
    }

    @Test
    fun `audio analysis scanner clamps extreme sample rates and edge pcm buffers cleanly`() {
        val zeroResult = com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.analyzePcmWindow(
            leftSamples = FloatArray(0),
            sampleRate = 0
        )
        assertTrue(zeroResult.loudnessLufs.isFinite())
        assertTrue(zeroResult.truePeakDb.isFinite())

        val hiResWindow = FloatArray(8192) { i ->
            (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 48000.0) * 0.5).toFloat()
        }
        val extremeRateResult = com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.analyzePcmWindow(
            leftSamples = hiResWindow,
            sampleRate = 999_999_999,
            rightSamples = hiResWindow
        )
        assertTrue(extremeRateResult.loudnessLufs.isFinite())
        assertTrue(extremeRateResult.truePeakDb.isFinite())
        assertTrue(extremeRateResult.bpm.isFinite())
    }

    @Test
    fun `launch main activity pending intent omits forbidden background start mode on Android 15`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val regularPi = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
            context = context,
            requestCode = 0,
            resumeFromTile = false
        )
        assertNotNull(regularPi)
        val shadowPi = shadowOf(regularPi)
        val savedIntent = shadowPi.savedIntent
        assertEquals(MainActivity::class.java.name, savedIntent.component?.className)
        assertFalse(savedIntent.getBooleanExtra("obsidian_tile_resume", false))
        // Android 15+ throws IllegalArgumentException if ActivityOptions bundle with
        // pendingIntentBackgroundActivityStartMode is attached at PendingIntent creation time.
        val creationOptions = shadowPi.options
        assertTrue(
            creationOptions == null ||
                !creationOptions.containsKey("android.pendingIntent.backgroundActivityAllowed")
        )
    }

    @Test
    fun `library collapsible header scroll math clamps offsets computes progress and snaps cleanly`() {
        val headerHeight = 240f

        // Scroll down collapses smoothly and consumes exact delta
        val (afterDown1, consumedDown1) = com.anuj.obsidian.ui.screens.computeCollapsibleHeaderOffset(
            currentOffsetPx = 0f,
            deltaY = -100f,
            maxHeightPx = headerHeight
        )
        assertEquals(-100f, afterDown1, 0.01f)
        assertEquals(-100f, consumedDown1, 0.01f)

        // Scrolling past full collapse clamps at -headerHeight and only consumes remainder
        val (afterDown2, consumedDown2) = com.anuj.obsidian.ui.screens.computeCollapsibleHeaderOffset(
            currentOffsetPx = afterDown1,
            deltaY = -300f,
            maxHeightPx = headerHeight
        )
        assertEquals(-240f, afterDown2, 0.01f)
        assertEquals(-140f, consumedDown2, 0.01f)
        assertEquals(1f, com.anuj.obsidian.ui.screens.computeCollapsibleHeaderProgress(afterDown2, headerHeight), 0.001f)

        // Further downward scroll consumes 0 so LazyColumn scrolls uninterrupted
        val (afterDown3, consumedDown3) = com.anuj.obsidian.ui.screens.computeCollapsibleHeaderOffset(
            currentOffsetPx = afterDown2,
            deltaY = -80f,
            maxHeightPx = headerHeight
        )
        assertEquals(-240f, afterDown3, 0.01f)
        assertEquals(0f, consumedDown3, 0.01f)

        // Scrolling up quick-returns smoothly back toward 0
        val (afterUp1, consumedUp1) = com.anuj.obsidian.ui.screens.computeCollapsibleHeaderOffset(
            currentOffsetPx = afterDown3,
            deltaY = 90f,
            maxHeightPx = headerHeight
        )
        assertEquals(-150f, afterUp1, 0.01f)
        assertEquals(90f, consumedUp1, 0.01f)

        // Zero or invalid height / NaN deltas never produce non-finite offsets
        val (zeroOut, zeroConsumed) = com.anuj.obsidian.ui.screens.computeCollapsibleHeaderOffset(
            currentOffsetPx = -50f,
            deltaY = Float.NaN,
            maxHeightPx = 0f
        )
        assertEquals(0f, zeroOut, 0.01f)
        assertEquals(0f, zeroConsumed, 0.01f)

        // Fling snap respects velocity and 50% threshold
        assertEquals(-headerHeight, com.anuj.obsidian.ui.screens.computeCollapsibleHeaderSnapTarget(-60f, headerHeight, -600f), 0.01f)
        assertEquals(0f, com.anuj.obsidian.ui.screens.computeCollapsibleHeaderSnapTarget(-190f, headerHeight, 600f), 0.01f)
        assertEquals(-headerHeight, com.anuj.obsidian.ui.screens.computeCollapsibleHeaderSnapTarget(-130f, headerHeight, 0f), 0.01f)
        assertEquals(0f, com.anuj.obsidian.ui.screens.computeCollapsibleHeaderSnapTarget(-90f, headerHeight, 0f), 0.01f)
    }

    @Test
    fun `library controls overlay auto collapses on scroll without consuming scroll delta`() {
        val state = com.anuj.obsidian.ui.screens.LibraryControlsOverlayState(initialExpanded = false)
        assertFalse(state.isExpanded)

        // Toggling opens the anchored overlay
        state.toggle()
        assertTrue(state.isExpanded)

        // Micro-jitter below threshold does not collapse
        val jitterConsumed = state.nestedScrollConnection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, -2f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput
        )
        assertEquals(androidx.compose.ui.geometry.Offset.Zero, jitterConsumed)
        assertTrue(state.isExpanded)

        // Scrolling the library list auto-collapses the overlay AND consumes zero scroll delta
        val scrollConsumed = state.nestedScrollConnection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, -24f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput
        )
        assertEquals(androidx.compose.ui.geometry.Offset.Zero, scrollConsumed)
        assertFalse(state.isExpanded)

        // Scrolling upward when collapsed NEVER re-expands or shifts the list down
        val upConsumed = state.nestedScrollConnection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, 60f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput
        )
        assertEquals(androidx.compose.ui.geometry.Offset.Zero, upConsumed)
        assertFalse(state.isExpanded)

        // Non-finite inputs are safely ignored
        assertFalse(com.anuj.obsidian.ui.screens.shouldAutoCollapseOverlayOnScroll(true, Float.NaN))
    }

    @Test
    fun `audio player manager position and playback state reads are safe from background threads and isolate repeat mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main
        )
        val manager = com.anuj.obsidian.ui.player.AudioPlayerManager(context, testScope)
        try {
            // Verify ExoPlayer repeat mode isolation prevents single-item Dual-Deck infinite looping
            assertEquals(
                androidx.media3.common.Player.REPEAT_MODE_ONE,
                manager.resolveExoPlayerRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ONE)
            )
            assertEquals(
                androidx.media3.common.Player.REPEAT_MODE_OFF,
                manager.resolveExoPlayerRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ALL)
            )
            assertEquals(
                androidx.media3.common.Player.REPEAT_MODE_OFF,
                manager.resolveExoPlayerRepeatMode(androidx.media3.common.Player.REPEAT_MODE_OFF)
            )

            // Simulate active seek settling window and call getCurrentPositionMs + getExoPlayerPlaybackState
            // from a worker thread to verify zero off-main-thread ExoPlayer IllegalStateException.
            manager.lastSeekCommitTimeMs = System.currentTimeMillis()
            manager.lastSeekTargetPositionMs = 15_000L

            var workerError: Throwable? = null
            var workerPos = -1L
            var workerState = -1
            val latch = java.util.concurrent.CountDownLatch(1)
            val thread = Thread {
                try {
                    workerPos = manager.getCurrentPositionMs()
                    workerState = manager.getExoPlayerPlaybackState()
                } catch (t: Throwable) {
                    workerError = t
                } finally {
                    latch.countDown()
                }
            }
            thread.start()
            assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("Background thread read must not throw: $workerError", workerError == null)
            assertTrue(workerPos >= 0L)
            assertTrue(workerState >= androidx.media3.common.Player.STATE_IDLE)
        } finally {
            manager.release()
            testScope.cancel()
        }
    }

    @Test
    fun `shuffle manager exposes entire shuffled library uncapped and hydrates single-track contexts`() {
        val total = 350
        val library = (1..total).map { idx ->
            com.anuj.obsidian.data.model.DownloadedTrack(
                id = idx.toLong(),
                title = "Track $idx",
                artist = "Artist ${idx % 17}",
                album = "Album ${idx % 9}",
                durationSeconds = 180 + (idx % 60),
                format = "FLAC",
                bitDepth = "24-bit",
                sampleRate = "96.0 kHz",
                bitrateKbps = 2400,
                albumArtUrl = "",
                localFilePath = "/music/track_$idx.flac",
                bpm = 90f + (idx % 60)
            )
        }

        val manager = com.anuj.obsidian.ui.player.ShuffleManager()
        manager.setLibraryTracks(library)

        // 1. Full 350-track context with shuffle enabled must show all 349 remaining tracks uncapped
        val fullContext = com.anuj.obsidian.data.model.PlaybackContext(
            sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ALL_SONGS,
            sourceId = "all_songs",
            sourceTitle = "All Songs",
            tracks = library
        )
        manager.setPlaybackContext(fullContext, startIndex = 0, shuffle = true)
        val upcomingFull = manager.getUpcomingQueueEntries()
        assertEquals(total - 1, upcomingFull.size)
        assertEquals(total - 1, upcomingFull.map { it.track.id }.toSet().size)

        // 2. Playing an upcoming track via findUpcomingEntryForTrack + commitEntryTransition preserves shuffled order
        val targetEntry = upcomingFull[10]
        val resolved = manager.findUpcomingEntryForTrack(targetEntry.track)
        assertNotNull(resolved)
        manager.commitEntryTransition(resolved!!)
        val remainingAfterJump = manager.getUpcomingQueueEntries()
        assertEquals(total - 12, remainingAfterJump.size)

        // 3. Single-track context must hydrate full library pool when shuffle is toggled ON
        val singleContext = com.anuj.obsidian.data.model.PlaybackContext(
            sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.SEARCH,
            sourceId = "single",
            sourceTitle = "Single",
            tracks = listOf(library.first())
        )
        manager.setPlaybackContext(singleContext, startIndex = 0, shuffle = false)
        assertEquals(0, manager.getUpcomingQueueEntries().size)
        manager.setShuffleEnabled(true, currentTrack = library.first())
        val hydratedUpcoming = manager.getUpcomingQueueEntries()
        assertEquals(total - 1, hydratedUpcoming.size)

        // 4. All ShuffleModes execute cleanly on large libraries without dropping tracks
        for (mode in com.anuj.obsidian.ui.player.ShuffleMode.entries) {
            manager.setShuffleMode(mode, currentTrack = library.first())
            val entries = manager.getUpcomingQueueEntries()
            assertEquals("Mode $mode must expose all remaining tracks", total - 1, entries.size)
        }
    }

    @Test
    fun `audio metadata extractor guards malformed flac vorbis comments oversized strings and stale temp cleanup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Text sanitizer strips NUL bytes and caps huge strings to prevent SQLite CursorWindow crashes
        val giant = "A\u0000B".repeat(50_000)
        val clampedTag = com.anuj.obsidian.data.local.AudioMetadataExtractor.sanitizeExtractedText(giant)
        assertEquals(com.anuj.obsidian.data.local.AudioMetadataExtractor.MAX_TAG_FIELD_CHARS, clampedTag.length)
        assertFalse(clampedTag.contains('\u0000'))
        val clampedLyrics = com.anuj.obsidian.data.local.AudioMetadataExtractor.sanitizeExtractedText(
            giant,
            com.anuj.obsidian.data.local.AudioMetadataExtractor.MAX_LYRICS_CHARS
        )
        assertEquals(com.anuj.obsidian.data.local.AudioMetadataExtractor.MAX_LYRICS_CHARS, clampedLyrics.length)

        // 2. Malformed FLAC Vorbis comment block with huge commentCount (0x7FFFFFFF) must not hang or OOM
        val maliciousPayload = java.io.ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            // Last block (0x80) | VORBIS_COMMENT (0x04) = 0x84, length = 12 bytes
            write(byteArrayOf(0x84.toByte(), 0x00, 0x00, 0x0C))
            val bb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(0) // vendorLen = 0
            bb.putInt(Int.MAX_VALUE) // malicious commentCount
            bb.putInt(-42) // negative comment length
            write(bb.array())
        }.toByteArray()
        val maliciousParsed = com.anuj.obsidian.data.local.AudioMetadataExtractor.parseFlacVorbisCommentsFromStream(
            java.io.ByteArrayInputStream(maliciousPayload)
        )
        assertTrue(maliciousParsed.isEmpty())

        // 3. Valid FLAC Vorbis comment stream parses cleanly
        val commentStr = "TITLE=Midnight Resonance"
        val commentBytes = commentStr.toByteArray(Charsets.UTF_8)
        val bodyLen = 4 + 4 + 4 + commentBytes.size
        val validStream = java.io.ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0x84.toByte(), ((bodyLen shr 16) and 0xFF).toByte(), ((bodyLen shr 8) and 0xFF).toByte(), (bodyLen and 0xFF).toByte()))
            val bb = ByteBuffer.allocate(bodyLen).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(0) // vendorLen
            bb.putInt(1) // commentCount
            bb.putInt(commentBytes.size)
            bb.put(commentBytes)
            write(bb.array())
        }.toByteArray()
        val validParsed = com.anuj.obsidian.data.local.AudioMetadataExtractor.parseFlacVorbisCommentsFromStream(
            java.io.ByteArrayInputStream(validStream)
        )
        assertEquals("Midnight Resonance", validParsed["TITLE"])

        // 4. Stale temp file cleanup removes old extraction temp files safely
        val tempDir = java.io.File(context.cacheDir, "obsidian_tag_extract").apply { mkdirs() }
        val stale = java.io.File(tempDir, "tag_stale_test.tmp").apply {
            writeText("stale")
            setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L)
        }
        com.anuj.obsidian.data.local.JaudiotaggerHelper.cleanupStaleTempFiles(context, maxAgeMs = 10_000L)
        assertFalse(stale.exists())
    }

    @Test
    fun `sliding liquid glass bottom nav math clamps rubber band proximity and lens scale safely`() {
        // Rubber band resists past ends smoothly and stays finite on NaN
        assertEquals(1.5f, com.anuj.obsidian.ui.components.computeNavRubberBandSlot(1.5f, 3f), 0.001f)
        val leftOver = com.anuj.obsidian.ui.components.computeNavRubberBandSlot(-1.0f, 3f)
        assertTrue(leftOver < 0f && leftOver > -0.25f)
        val rightOver = com.anuj.obsidian.ui.components.computeNavRubberBandSlot(4.0f, 3f)
        assertTrue(rightOver > 3f && rightOver < 3.25f)
        assertEquals(0f, com.anuj.obsidian.ui.components.computeNavRubberBandSlot(Float.NaN, 3f), 0.001f)

        // Tab proximity peaks at 1.0 when centered and drops to 0.0 one slot away
        assertEquals(1f, com.anuj.obsidian.ui.components.computeNavTabProximity(2.0f, 2), 0.001f)
        assertEquals(0.5f, com.anuj.obsidian.ui.components.computeNavTabProximity(1.5f, 2), 0.001f)
        assertEquals(0f, com.anuj.obsidian.ui.components.computeNavTabProximity(0.0f, 2), 0.001f)
        assertEquals(0f, com.anuj.obsidian.ui.components.computeNavTabProximity(Float.NaN, 2), 0.001f)

        // Magnifying glass lens scale inflates smoothly during drag/glide and handles NaN safely
        val (restX, restY) = com.anuj.obsidian.ui.components.computeNavLensScale(
            pos = 1.0f,
            velocitySlotsPerSec = 0f,
            maxSlot = 3f,
            inflateScale = 1.0f
        )
        val (glideX, glideY) = com.anuj.obsidian.ui.components.computeNavLensScale(
            pos = 1.5f,
            velocitySlotsPerSec = 6f,
            maxSlot = 3f,
            inflateScale = 1.095f
        )
        val (nanX, nanY) = com.anuj.obsidian.ui.components.computeNavLensScale(
            pos = Float.NaN,
            velocitySlotsPerSec = Float.NaN,
            maxSlot = 3f,
            inflateScale = 1.0f
        )
        assertEquals(1f, restX, 0.001f)
        assertEquals(1f, restY, 0.001f)
        assertTrue(glideX > restX && glideX <= 1.32f)
        assertTrue(glideY > 0.85f && glideY <= 1.24f)
        assertEquals(1f, nanX, 0.001f)
        assertEquals(1f, nanY, 0.001f)

        // Dock edge-zoom overscroll activates cleanly at left/right boundaries and stays neutral inside
        val neutralDock = com.anuj.obsidian.ui.components.computeNavDockEdgeZoom(1.5f, 3f, 0f)
        assertEquals(1f, neutralDock.scaleX, 0.001f)
        assertEquals(0f, neutralDock.leftEdgeIntensity, 0.001f)
        val leftDock = com.anuj.obsidian.ui.components.computeNavDockEdgeZoom(-0.22f, 3f, 0f)
        assertEquals(1f, leftDock.pivotFractionX, 0.001f)
        assertTrue(leftDock.scaleX > 1f && leftDock.leftEdgeIntensity > 0f)
        val rightDock = com.anuj.obsidian.ui.components.computeNavDockEdgeZoom(3.22f, 3f, 0f)
        assertEquals(0f, rightDock.pivotFractionX, 0.001f)
        assertTrue(rightDock.scaleX > 1f && rightDock.rightEdgeIntensity > 0f)

        // Pager edge-anchored switch zoom and boundary overscroll zoom
        val centerPage = com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform(0f)
        assertEquals(1f, centerPage.scaleX, 0.001f)
        assertEquals(0, centerPage.cornerDp)
        val swipedRightPage = com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform(0.5f)
        assertEquals(1f, swipedRightPage.pivotFractionX, 0.001f)
        assertTrue(swipedRightPage.scaleX < 1f && swipedRightPage.cornerDp > 0)
        val swipedLeftPage = com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform(-0.5f)
        assertEquals(0f, swipedLeftPage.pivotFractionX, 0.001f)
        assertTrue(swipedLeftPage.scaleX < 1f)
        val nanPage = com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform(Float.NaN)
        assertEquals(1f, nanPage.scaleX, 0.001f)

        val leftEdgeOver = com.anuj.obsidian.ui.animation.computePagerEdgeOverscrollZoom(-0.5f)
        assertTrue(leftEdgeOver.isLeftEdge && leftEdgeOver.scaleX > 1f && leftEdgeOver.pivotFractionX == 0f)
        val rightEdgeOver = com.anuj.obsidian.ui.animation.computePagerEdgeOverscrollZoom(0.5f)
        assertTrue(!rightEdgeOver.isLeftEdge && rightEdgeOver.scaleX > 1f && rightEdgeOver.pivotFractionX == 1f)
        val nanEdgeOver = com.anuj.obsidian.ui.animation.computePagerEdgeOverscrollZoom(Float.NaN)
        assertEquals(1f, nanEdgeOver.scaleX, 0.001f)
    }

    @Test
    fun `material3 defaults enable liquid glass and keep progressive blur disabled`() {
        val defaults = com.anuj.obsidian.data.model.AppSettings()
        assertTrue(defaults.liquidGlassEnabled)
        assertEquals(0.8f, defaults.liquidGlassIntensity, 0.0001f)
        assertFalse(defaults.progressiveBlurEnabled)

        val tintedPalette = com.anuj.obsidian.ui.theme.getActiveThemePalette(
            defaults.copy(themeMode = "tinted", themePreset = "velvet")
        )
        assertTrue(tintedPalette.surfaceCard != tintedPalette.background)
        assertTrue(tintedPalette.surfaceElevated != tintedPalette.surfaceCard)

        val oledPalette = com.anuj.obsidian.ui.theme.getActiveThemePalette(
            defaults.copy(themeMode = "pitch_black", themePreset = "velvet")
        )
        assertEquals(androidx.compose.ui.graphics.Color.Black, oledPalette.background)
        assertTrue(oledPalette.surfaceCard != oledPalette.background)
    }

    @Test
    fun `preset theme catalog maintains unique ids readable contrast across the curated set`() {
        val presets = com.anuj.obsidian.ui.theme.PRESET_THEMES
        val ids = presets.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.contains("auvelis"))
        assertTrue(ids.contains("velvet"))
        assertTrue(ids.contains("monochrome"))
        assertTrue(ids.contains("daylight"))

        presets.forEach { preset ->
            val bgLum = 0.299f * preset.background.red + 0.587f * preset.background.green + 0.114f * preset.background.blue
            val textLum = 0.299f * preset.textPrimary.red + 0.587f * preset.textPrimary.green + 0.114f * preset.textPrimary.blue
            assertTrue("Preset ${preset.id} must maintain strong text contrast", kotlin.math.abs(textLum - bgLum) > 0.55f)

            val primaryLum = 0.299f * preset.primary.red + 0.587f * preset.primary.green + 0.114f * preset.primary.blue
            val onPrimaryLum = 0.299f * preset.onPrimary.red + 0.587f * preset.onPrimary.green + 0.114f * preset.onPrimary.blue
            assertTrue("Preset ${preset.id} primary/onPrimary contrast", kotlin.math.abs(primaryLum - onPrimaryLum) > 0.30f)
        }
    }

    @Test
    fun `audio buffer config evaluator provides snappy startup and valid media3 buffer ordering`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cfg = com.anuj.obsidian.util.AudioBufferConfigEvaluator.evaluate(context)
        assertTrue("Startup playback buffer should be responsive", cfg.bufferForPlaybackMs in 300..900)
        assertTrue(cfg.bufferForPlaybackMs <= cfg.bufferForPlaybackAfterRebufferMs)
        assertTrue(cfg.bufferForPlaybackAfterRebufferMs <= cfg.minBufferMs)
        assertTrue(cfg.minBufferMs <= cfg.maxBufferMs)
        assertTrue(cfg.allocatorChunkSize >= 32768)
    }

    @Test
    fun `library categories precompute representative artwork track and deterministic stable keys`() {
        val noArt = com.anuj.obsidian.data.model.DownloadedTrack(id = 0L, title = "Intro", artist = "Artist A", album = "LP 1", durationSeconds = 60, albumArtUrl = "NO_ART", localFilePath = "")
        val withArt = com.anuj.obsidian.data.model.DownloadedTrack(id = 42L, title = "Track Two", artist = "Artist A", album = "LP 1", durationSeconds = 210, albumArtUrl = "https://cdn.example/art.jpg", localFilePath = "/music/t2.flac")
        val album = com.anuj.obsidian.data.model.AlbumInfo(
            title = "LP 1",
            artist = "Artist A",
            coverArtUrl = "",
            year = "2025",
            tracks = listOf(noArt, withArt)
        )
        assertEquals(withArt, album.primaryArtTrack)
        assertTrue(album.stableKey.contains("LP 1"))

        val artist = com.anuj.obsidian.data.model.ArtistInfo(
            name = "Artist A",
            albumCount = 1,
            tracks = listOf(noArt, withArt)
        )
        assertEquals(withArt, artist.primaryArtTrack)
        assertTrue(artist.stableKey.contains("Artist A"))

        val genre = com.anuj.obsidian.data.model.GenreInfo(name = "Jazz", tracks = listOf(withArt))
        assertTrue(genre.stableKey.contains("Jazz"))
    }

    @Test
    fun `lock-free artwork availability cache tracks missing and cleared entries accurately`() {
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearAll()
        val track = com.anuj.obsidian.data.model.DownloadedTrack(id = 909L, title = "Song", artist = "Band", album = "Rec", durationSeconds = 180, localFilePath = "/music/song.flac")
        assertFalse(com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isTrackKnownMissing(track))
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.markTrackMissing(track)
        assertTrue(com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isTrackKnownMissing(track))
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
        assertFalse(com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isTrackKnownMissing(track))

        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.markMissing("/missing/cover.jpg")
        assertTrue(com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isKnownMissing("/missing/cover.jpg"))
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearMissing("/missing/cover.jpg")
        assertFalse(com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isKnownMissing("/missing/cover.jpg"))
    }

    @Test
    fun `double precision biquad filter stays stable and crackle free at hi-res low frequencies`() {
        val filter = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter()
        for (sampleRate in intArrayOf(48_000, 96_000, 192_000)) {
            filter.reset()
            filter.configure(
                type = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter.Type.PEAKING,
                centerFreqHz = 31f,
                sampleRate = sampleRate.toFloat(),
                gainDb = 6.0f,
                q = 1.4f
            )
            var peak = 0f
            for (i in 0 until 8192) {
                val input = (kotlin.math.sin(2.0 * kotlin.math.PI * 31.0 * i / sampleRate) * 0.45).toFloat()
                val outL = filter.processLeft(input)
                val outR = filter.processRight(-input)
                assertTrue("Left output must stay finite at ${sampleRate}Hz", outL.isFinite())
                assertTrue("Right output must stay finite at ${sampleRate}Hz", outR.isFinite())
                peak = maxOf(peak, kotlin.math.abs(outL))
            }
            assertTrue("Peaking EQ boost at 31Hz should remain bounded and active (peak=$peak)", peak in 0.45f..1.5f)
        }
    }

    @Test
    fun `audio analysis engine gates pcm processing on active visualizer consumer ref count`() {
        AudioAnalysisEngine.updatePerformanceCadence(enabled = true, frameDelayMs = 16L)
        assertFalse("Normal playback with zero visualizers must skip PCM tapping", AudioAnalysisEngine.shouldProcessAudioPcm())

        AudioAnalysisEngine.acquireVisualizerConsumer()
        try {
            assertTrue("Visualizer consumer mounted must enable on-demand PCM tapping", AudioAnalysisEngine.shouldProcessAudioPcm())
            AudioAnalysisEngine.acquireVisualizerConsumer()
            AudioAnalysisEngine.releaseVisualizerConsumer()
            assertTrue("Remaining consumer must keep PCM tapping active", AudioAnalysisEngine.shouldProcessAudioPcm())
        } finally {
            AudioAnalysisEngine.releaseVisualizerConsumer()
        }
        assertFalse("Releasing last consumer must disable PCM tapping cleanly", AudioAnalysisEngine.shouldProcessAudioPcm())
    }

    @Test
    fun `device performance manager setListScrolling updates volatile scroll flag without emitting budgetFlow`() {
        val beforeBudget = DevicePerformanceManager.budgetFlow.value
        DevicePerformanceManager.setListScrolling(true)
        try {
            assertTrue(DevicePerformanceManager.isListScrollingActive)
            assertTrue(DevicePerformanceManager.currentBudget.isListScrolling)
            // budgetFlow must remain untouched to prevent scroll-start Compose recomposition storms
            assertEquals(beforeBudget, DevicePerformanceManager.budgetFlow.value)
        } finally {
            DevicePerformanceManager.setListScrolling(false)
        }
        assertFalse(DevicePerformanceManager.isListScrollingActive)
    }

    @Test
    fun `network providers rethrow CancellationException when caller coroutine is cancelled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        fun assertPropagatesCancellation(label: String, block: suspend () -> Unit) {
            var caughtCancellation = false
            kotlinx.coroutines.runBlocking {
                val job = kotlinx.coroutines.Job()
                job.cancel(kotlinx.coroutines.CancellationException("Audit test cancellation: $label"))
                try {
                    kotlinx.coroutines.withContext(job) {
                        block()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    caughtCancellation = true
                }
            }
            assertTrue("$label must propagate CancellationException instead of swallowing it", caughtCancellation)
        }

        assertPropagatesCancellation("LyricsProvider.fetchSyncedLyrics") {
            com.anuj.obsidian.data.remote.providers.LyricsProvider.fetchSyncedLyrics("Track", "Artist")
        }
        assertPropagatesCancellation("AmazonMusicProvider.searchAmazonMusic") {
            com.anuj.obsidian.data.remote.providers.AmazonMusicProvider.searchAmazonMusic("Obsidian")
        }
        assertPropagatesCancellation("JioSaavnProvider.searchTracks") {
            com.anuj.obsidian.data.remote.providers.JioSaavnProvider.searchTracks("Obsidian")
        }
        assertPropagatesCancellation("ExtensionRegistryService.fetchRegistryWithResult") {
            com.anuj.obsidian.data.remote.ExtensionRegistryService.fetchRegistryWithResult(listOf("https://example.invalid/registry.json"))
        }
        assertPropagatesCancellation("MusicApiService.searchTracks") {
            com.anuj.obsidian.data.remote.MusicApiService.searchTracks("Obsidian")
        }
    }

    @Test
    fun `projectM native repeated session cycling and rapid track queue switching remain deterministic`() {
        // 1. Repeatedly open, stack, switch, and close ProjectM sessions
        val activeIds = mutableListOf<Int>()
        repeat(10) {
            val s1 = ProjectMNative.createSession()
            val s2 = ProjectMNative.createSession()
            assertTrue(ProjectMNative.isSessionActive(s2))
            assertFalse(ProjectMNative.isSessionActive(s1))
            activeIds.add(s1)
            activeIds.add(s2)
            ProjectMNative.destroySession(s2)
            assertTrue(ProjectMNative.isSessionActive(s1))
            ProjectMNative.destroySession(s1)
            assertFalse(ProjectMNative.isSessionActive(s1))
        }
        assertEquals(20, activeIds.toSet().size)

        // 2. Rapid track switching across a 50-track queue maintains consistent active index & bounds
        val tracks = (1L..50L).map { id ->
            com.anuj.obsidian.data.model.DownloadedTrack(
                id = id,
                title = "Track $id",
                artist = "Artist ${(id % 5) + 1}",
                album = "Album ${(id % 3) + 1}",
                durationSeconds = 200,
                localFilePath = "/storage/emulated/0/Music/Album_${(id % 3) + 1}/track_$id.flac"
            )
        }
        val shuffleManager = com.anuj.obsidian.ui.player.ShuffleManager()
        shuffleManager.setPlaybackContext(
            context = com.anuj.obsidian.data.model.PlaybackContext(
                tracks = tracks,
                contextPosition = 0
            ),
            startIndex = 0,
            shuffle = true
        )
        assertEquals(50, shuffleManager.getShuffledEntries().size)
        repeat(25) { step ->
            val targetIdx = ((step * 7) % (tracks.size - 1))
            shuffleManager.reorderUpcomingTrack(0, targetIdx)
            assertEquals(50, shuffleManager.getShuffledEntries().size)
        }
        shuffleManager.addToExplicitQueue(tracks.take(10))
        repeat(10) { step ->
            val targetIdx = ((step * 3) % 9) + 1
            assertTrue(shuffleManager.moveTrackInQueue(0, targetIdx))
            assertEquals(10, shuffleManager.getExplicitQueue().size)
        }
    }

    @Test
    fun `obsidianApplication custom Coil ImageLoader configures dedicated disk cache and bounded memory cache`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val loader = app.newImageLoader()
        try {
            val diskCache = loader.diskCache
            assertNotNull("Custom ImageLoader must configure a dedicated disk cache", diskCache)
            assertEquals("image_cache", diskCache!!.directory.toFile().name)
            assertTrue(diskCache.maxSize in (48L * 1024L * 1024L)..(128L * 1024L * 1024L))

            val memoryCache = loader.memoryCache
            assertNotNull("Custom ImageLoader must configure a bounded memory cache", memoryCache)
            assertTrue(
                "Memory cache maxSize (${memoryCache!!.maxSize}) must stay within 6MB..48MB cap",
                memoryCache.maxSize in (6 * 1024 * 1024)..(48 * 1024 * 1024)
            )
            assertTrue("Defaults must allow RGB_565 for high-res album artwork memory efficiency", loader.defaults.allowRgb565)
            assertEquals(coil.size.Precision.INEXACT, loader.defaults.precision)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun `computeStaggeredEntranceDelayMs returns monotonic capped stagger delays for batch download and queue rows`() {
        assertEquals(0L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = -1, maxAnimatedIndex = 8))
        assertEquals(0L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 0, maxAnimatedIndex = 8))
        assertEquals(18L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 1, maxAnimatedIndex = 8))
        assertEquals(36L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 2, maxAnimatedIndex = 8))
        assertEquals(108L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 7, maxAnimatedIndex = 8))
        // Indices >= maxAnimatedIndex return 0L so off-screen / deep rows enter immediately
        assertEquals(0L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 8, maxAnimatedIndex = 8))
        assertEquals(0L, com.anuj.obsidian.ui.animation.computeStaggeredEntranceDelayMs(index = 50, maxAnimatedIndex = 10))
    }

    @Test
    fun `smart shuffle priority queue avoids repeating artists within short track window and balances skewed pools`() {
        val manager = com.anuj.obsidian.ui.player.ShuffleManager()
        val artists = listOf("Radiohead", "Daft Punk", "Massive Attack", "Portishead", "Boards of Canada")
        val tracks = (1..25).map { idx ->
            val artist = artists[(idx - 1) % artists.size]
            com.anuj.obsidian.data.model.DownloadedTrack(
                id = idx.toLong(),
                title = "Track $idx",
                artist = artist,
                album = "$artist Album",
                durationSeconds = 210,
                localFilePath = "/storage/emulated/0/Music/track_$idx.flac"
            )
        }

        manager.setLibraryTracks(tracks)
        manager.setPlaybackContext(
            context = com.anuj.obsidian.data.model.PlaybackContext(tracks = tracks, contextPosition = 0),
            startIndex = 0,
            shuffle = false
        )
        manager.setShuffleMode(com.anuj.obsidian.ui.player.ShuffleMode.SMART_SHUFFLE, currentTrack = tracks.first())
        assertEquals(com.anuj.obsidian.ui.player.ShuffleMode.SMART_SHUFFLE, manager.getSmartShuffleMode())

        val shuffled = manager.getShuffledEntries().map { it.track }
        assertEquals(25, shuffled.size)
        assertEquals(tracks.map { it.id }.toSet(), shuffled.map { it.id }.toSet())

        // With 5 distinct artists (5 tracks each) and a 3-track cooldown window,
        // no artist should repeat within any window of 3 consecutive tracks (distance < 4).
        val window = com.anuj.obsidian.ui.player.ShuffleManager.DEFAULT_ARTIST_COOLDOWN_WINDOW
        for (i in shuffled.indices) {
            for (j in (i + 1)..minOf(shuffled.lastIndex, i + window)) {
                assertNotEquals(
                    "Artist '${shuffled[i].artist}' repeated at indices $i and $j within window=$window",
                    shuffled[i].artist,
                    shuffled[j].artist
                )
            }
        }
    }

    @Test
    fun `computeBatchNodeSyncSummary tracks decentralized node handshaking streaming and completion phases`() {
        val handshaking = com.anuj.obsidian.ui.screens.computeBatchNodeSyncSummary(
            listOf(
                com.anuj.obsidian.data.model.DownloadTask(
                    taskId = 1L,
                    title = "Song A",
                    artist = "Artist A",
                    album = "Album A",
                    status = com.anuj.obsidian.data.model.DownloadStatus.CONNECTING_PROVIDER,
                    provider = "node_alpha"
                ),
                com.anuj.obsidian.data.model.DownloadTask(
                    taskId = 2L,
                    title = "Song B",
                    artist = "Artist B",
                    album = "Album B",
                    status = com.anuj.obsidian.data.model.DownloadStatus.FETCHING_METADATA,
                    provider = "node_beta"
                )
            )
        )
        assertEquals(com.anuj.obsidian.ui.screens.DecentralizedNodeSyncPhase.HANDSHAKING_NODES, handshaking.phase)
        assertEquals(2, handshaking.connectedNodeCount)
        assertTrue(handshaking.isPulsing)
        assertTrue(handshaking.aggregateProgress > 0f)

        val streaming = com.anuj.obsidian.ui.screens.computeBatchNodeSyncSummary(
            listOf(
                com.anuj.obsidian.data.model.DownloadTask(
                    taskId = 1L,
                    title = "Song A",
                    artist = "Artist A",
                    album = "Album A",
                    progress = 0.5f,
                    speedKbps = 2048f,
                    status = com.anuj.obsidian.data.model.DownloadStatus.DOWNLOADING_STREAM,
                    provider = "node_alpha"
                ),
                com.anuj.obsidian.data.model.DownloadTask(
                    taskId = 2L,
                    title = "Song B",
                    artist = "Artist B",
                    album = "Album B",
                    progress = 1.0f,
                    status = com.anuj.obsidian.data.model.DownloadStatus.COMPLETED,
                    provider = "node_beta"
                )
            )
        )
        assertEquals(com.anuj.obsidian.ui.screens.DecentralizedNodeSyncPhase.SYNCING_STREAM, streaming.phase)
        assertEquals(2, streaming.connectedNodeCount)
        assertEquals(1, streaming.activeStreamCount)
        assertEquals(1, streaming.completedCount)
        assertTrue(streaming.isPulsing)
        assertEquals(0.75f, streaming.aggregateProgress, 0.01f)
    }

    @Test
    fun `dynamic download concurrency gate respects configured limit and clamps out of bounds values`() = runBlocking {
        var maxLimit = 2
        val gate = com.anuj.obsidian.data.repository.DynamicDownloadConcurrencyGate { maxLimit }
        val activeNow = java.util.concurrent.atomic.AtomicInteger(0)
        val peakSeen = java.util.concurrent.atomic.AtomicInteger(0)

        val jobs = (1..5).map {
            async(Dispatchers.Default) {
                gate.acquire()
                try {
                    val cur = activeNow.incrementAndGet()
                    peakSeen.accumulateAndGet(cur) { prev, next -> maxOf(prev, next) }
                    delay(35L)
                } finally {
                    activeNow.decrementAndGet()
                    gate.release()
                }
            }
        }
        jobs.forEach { it.await() }
        assertTrue("Expected peak concurrent downloads <= 2, was ${peakSeen.get()}", peakSeen.get() <= 2)
        assertEquals(0, activeNow.get())

        maxLimit = 99 // Should clamp to 5 cleanly
        gate.acquire()
        gate.release()

        // Verify cancelling an active download releases its permit in finally (NonCancellable)
        maxLimit = 1
        val cancelledJob = async(Dispatchers.Default) {
            gate.acquire()
            try {
                delay(5_000L)
            } finally {
                gate.release()
            }
        }
        delay(25L)
        cancelledJob.cancel()
        runCatching { cancelledJob.await() }

        val reacquired = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
            gate.acquire()
            gate.release()
            true
        }
        assertTrue("Gate permit leaked after coroutine cancellation", reacquired == true)
    }

    @Test
    fun `settings repository persists and clamps download engine preferences across reload`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val db = com.anuj.obsidian.data.local.AppDatabase.getDatabase(context, scope)
        try {
            val repo1 = com.anuj.obsidian.data.repository.SettingsRepository(context, db.trackDao(), scope)
            repo1.persistDownloadEngineSettings(
                concurrentThreads = 9,
                wifiOnly = true,
                autoRetryFailed = false,
                destinationMode = "SYSTEM_MUSIC"
            )
            assertEquals(5, repo1.settings.value.downloadConcurrentThreads)
            assertTrue(repo1.settings.value.downloadOverWifiOnly)
            assertFalse(repo1.settings.value.autoRetryFailed)
            assertEquals("SYSTEM_MUSIC", repo1.settings.value.downloadDestinationMode)

            val repo2 = com.anuj.obsidian.data.repository.SettingsRepository(context, db.trackDao(), scope)
            assertEquals(5, repo2.settings.value.downloadConcurrentThreads)
            assertTrue(repo2.settings.value.downloadOverWifiOnly)
            assertFalse(repo2.settings.value.autoRetryFailed)
            assertEquals("SYSTEM_MUSIC", repo2.settings.value.downloadDestinationMode)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `audio focus coordinator invokes disconnect fade out callback when enabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dualDeck = com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine(context)
        var fadedMs = -1L
        var immediateFocusLostCalled = false
        val coordinator = com.anuj.obsidian.ui.player.AudioFocusCoordinator(
            context = context,
            dualDeckEngine = dualDeck,
            onPrimaryFocusLost = { immediateFocusLostCalled = true },
            onTransientFocusRegained = {},
            onHeadsetAutoResumeRequested = {},
            onAudioRouteChangedReattachDsp = {},
            onHeadsetDisconnectFadeOutRequested = { ms -> fadedMs = ms },
            isPrimaryPlayingProvider = { true }
        )
        try {
            coordinator.updateHeadsetPolicy(autoresume = true, fadeOut = true, fadeOutDurSec = 2.2f)
            coordinator.onPlayWhenReadyChanged(
                playWhenReady = false,
                reason = androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            )
            assertEquals(2200L, fadedMs)
            assertFalse(immediateFocusLostCalled)
        } finally {
            coordinator.release()
        }
    }
}





