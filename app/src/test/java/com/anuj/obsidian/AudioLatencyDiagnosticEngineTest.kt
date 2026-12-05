package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.diagnostics.AudioBottleneckFinding
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.diagnostics.AudioLatencySnapshot
import com.anuj.obsidian.audio.diagnostics.BottleneckSeverity
import com.anuj.obsidian.audio.diagnostics.BufferBenchmarkResult
import com.anuj.obsidian.audio.diagnostics.BufferProbeStatus
import com.anuj.obsidian.audio.diagnostics.BufferTestProfile
import com.anuj.obsidian.audio.diagnostics.NativeAudioProbeExecutor
import com.anuj.obsidian.audio.usb.DacClassification
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioLatencyDiagnosticEngineTest {

    private lateinit var context: Context
    private lateinit var originalExecutor: NativeAudioProbeExecutor

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        originalExecutor = AudioLatencyDiagnosticEngine.probeExecutor
    }

    @After
    fun tearDown() {
        AudioLatencyDiagnosticEngine.cancelDiagnostic()
        AudioLatencyDiagnosticEngine.probeExecutor = originalExecutor
    }

    @Test
    fun `buildProfilesForSweep includes 48k 96k and 192k high-resolution buffer profiles`() {
        val fullSweep = AudioLatencyDiagnosticEngine.buildProfilesForSweep(
            halFramesPerBuffer = 256,
            focusFrames = null
        )
        assertTrue(fullSweep.any { it.sampleRateHz == 48000 && it.lowLatencyMode })
        assertTrue(fullSweep.any { it.sampleRateHz == 96000 && it.requestedBufferFrames == 4096 && it.isHighResolution })
        assertTrue(fullSweep.any { it.sampleRateHz == 96000 && it.requestedBufferFrames == 8192 && it.isHighResolution })
        assertTrue(fullSweep.any { it.sampleRateHz == 192000 && it.requestedBufferFrames == 16384 && it.isHighResolution })

        val focusedSweep = AudioLatencyDiagnosticEngine.buildProfilesForSweep(
            halFramesPerBuffer = 256,
            focusFrames = 8192
        )
        assertEquals(5, focusedSweep.size)
        assertTrue(focusedSweep.all { it.requestedBufferFrames == 8192 })
    }

    @Test
    fun `analyzeBottlenecks flags deep queue resampling bluetooth underruns and hi-res write stalls`() {
        val snapshot = AudioLatencySnapshot(
            outputDeviceName = "WH-1000XM5 LDAC",
            routeClassification = DacClassification.BLUETOOTH_HD,
            nativeSampleRateHz = 48000,
            halFramesPerBuffer = 256,
            halPeriodLatencyMs = 5.3f,
            systemOutputLatencyMs = 165f,
            activeSinkSampleRateHz = 96000,
            activeSinkBitDepthLabel = "24-bit",
            configuredExoMinBufferMs = 1000,
            configuredExoMaxBufferMs = 2000,
            lowLatencyPipelineEnabled = true,
            isApi34BitPerfectActive = false,
            observedUnderruns = 3
        )

        val results = listOf(
            BufferBenchmarkResult(
                profileId = "48k_fast_hal",
                label = "48 kHz • PCM 16-bit • HAL Low-Latency (512f)",
                sampleRateHz = 48000,
                encodingLabel = "PCM 16-bit",
                isHighResolution = false,
                minHalBufferFrames = 1920,
                requestedBufferFrames = 512,
                allocatedBufferFrames = 1920,
                bufferPeriodMs = 40f,
                measuredOutputLatencyMs = 42f,
                halCreateLatencyMs = 3.1f,
                avgWriteTimeMs = 4.2f,
                maxWriteTimeMs = 6.0f,
                writeJitterMs = 2.1f,
                dspFrameBudgetMs = 0.2f,
                realtimeDeadlineMs = 10.6f,
                underrunDelta = 0,
                status = BufferProbeStatus.BOTTLENECK,
                bottleneckNote = "HAL upscaled fast buffer to 1920f"
            ),
            BufferBenchmarkResult(
                profileId = "192k_f32_16384",
                label = "192 kHz • PCM 32f • Max Buffer Stress (16384f)",
                sampleRateHz = 192000,
                encodingLabel = "PCM 32f",
                isHighResolution = true,
                minHalBufferFrames = 8192,
                requestedBufferFrames = 16384,
                allocatedBufferFrames = 16384,
                bufferPeriodMs = 85.3f,
                measuredOutputLatencyMs = 112.4f,
                halCreateLatencyMs = 9.4f,
                avgWriteTimeMs = 16.5f,
                maxWriteTimeMs = 24.8f,
                writeJitterMs = 11.2f,
                dspFrameBudgetMs = 4.5f,
                realtimeDeadlineMs = 21.3f,
                underrunDelta = 2,
                status = BufferProbeStatus.BOTTLENECK,
                bottleneckNote = "Native AudioTrack reported 2 underrun(s) at 192 kHz"
            )
        )

        val findings: List<AudioBottleneckFinding> = AudioLatencyDiagnosticEngine.analyzeBottlenecks(snapshot, results)
        val ids = findings.map { it.id }.toSet()

        assertTrue(ids.contains("exo_pcm_buffer_depth"))
        assertTrue(ids.contains("src_resampling_overhead"))
        assertTrue(ids.contains("bluetooth_transport_floor"))
        assertTrue(ids.contains("playback_underruns"))
        assertTrue(ids.contains("hal_fast_path_blocked"))
        assertTrue(ids.contains("hires_buffer_bottleneck"))
        assertTrue(findings.any { it.severity == BottleneckSeverity.CRITICAL })
    }

    @Test
    fun `analyzeBottlenecks reports healthy optimal state when pipeline and hi-res buffers pass`() {
        val cleanSnap = AudioLatencySnapshot(
            outputDeviceName = "USB-C Reference DAC",
            routeClassification = DacClassification.USB_DIRECT,
            nativeSampleRateHz = 96000,
            halFramesPerBuffer = 256,
            halPeriodLatencyMs = 2.7f,
            systemOutputLatencyMs = 12f,
            activeSinkSampleRateHz = 96000,
            activeSinkBitDepthLabel = "32-bit Float",
            configuredExoMinBufferMs = 120,
            configuredExoMaxBufferMs = 300,
            lowLatencyPipelineEnabled = true,
            isApi34BitPerfectActive = true,
            observedUnderruns = 0
        )

        val cleanResults = listOf(
            BufferBenchmarkResult(
                profileId = "96k_f32_4096",
                label = "96 kHz • PCM 32f • Hi-Res (4096f)",
                sampleRateHz = 96000,
                encodingLabel = "PCM 32f",
                isHighResolution = true,
                minHalBufferFrames = 1024,
                requestedBufferFrames = 4096,
                allocatedBufferFrames = 4096,
                bufferPeriodMs = 42.7f,
                measuredOutputLatencyMs = 46.1f,
                halCreateLatencyMs = 2.4f,
                avgWriteTimeMs = 2.1f,
                maxWriteTimeMs = 3.5f,
                writeJitterMs = 1.1f,
                dspFrameBudgetMs = 0.8f,
                realtimeDeadlineMs = 21.3f,
                underrunDelta = 0,
                status = BufferProbeStatus.OPTIMAL
            )
        )

        val findings = AudioLatencyDiagnosticEngine.analyzeBottlenecks(cleanSnap, cleanResults)
        assertEquals(1, findings.size)
        assertEquals("native_layer_optimal", findings.first().id)
        assertEquals(BottleneckSeverity.OPTIMAL, findings.first().severity)
    }

    @Test
    fun `startDiagnostic executes full high-resolution sweep and populates report`() = runBlocking {
        AudioLatencyDiagnosticEngine.probeExecutor = object : NativeAudioProbeExecutor {
            override fun captureSnapshot(
                context: Context,
                lowLatencyPipelineEnabled: Boolean
            ): AudioLatencySnapshot {
                return AudioLatencySnapshot(
                    outputDeviceName = "Test Reference Sink",
                    routeClassification = DacClassification.WIRED_ANALOG,
                    nativeSampleRateHz = 48000,
                    halFramesPerBuffer = 256,
                    halPeriodLatencyMs = 5.3f,
                    systemOutputLatencyMs = 18.0f,
                    activeSinkSampleRateHz = 48000,
                    activeSinkBitDepthLabel = "32-bit Float",
                    configuredExoMinBufferMs = 1000,
                    configuredExoMaxBufferMs = 2000,
                    lowLatencyPipelineEnabled = lowLatencyPipelineEnabled,
                    isApi34BitPerfectActive = false,
                    observedUnderruns = 0
                )
            }

            override suspend fun probeProfile(
                context: Context,
                profile: BufferTestProfile,
                snapshot: AudioLatencySnapshot
            ): BufferBenchmarkResult {
                val periodMs = (profile.requestedBufferFrames * 1000f) / profile.sampleRateHz.toFloat()
                return BufferBenchmarkResult(
                    profileId = profile.id,
                    label = profile.label,
                    sampleRateHz = profile.sampleRateHz,
                    encodingLabel = profile.encodingLabel,
                    isHighResolution = profile.isHighResolution,
                    minHalBufferFrames = 512,
                    requestedBufferFrames = profile.requestedBufferFrames,
                    allocatedBufferFrames = profile.requestedBufferFrames,
                    bufferPeriodMs = periodMs,
                    measuredOutputLatencyMs = periodMs + 8.5f,
                    halCreateLatencyMs = 2.0f,
                    avgWriteTimeMs = 1.5f,
                    maxWriteTimeMs = 2.4f,
                    writeJitterMs = 0.9f,
                    dspFrameBudgetMs = 0.45f,
                    realtimeDeadlineMs = periodMs / 2f,
                    underrunDelta = 0,
                    status = BufferProbeStatus.OPTIMAL
                )
            }
        }

        val job = AudioLatencyDiagnosticEngine.startDiagnostic(
            context = context,
            lowLatencyPipelineEnabled = true,
            focusBufferFrames = null
        )
        job.join()

        val finalState = AudioLatencyDiagnosticEngine.state.value
        assertFalse(finalState.isRunning)
        assertEquals(1.0f, finalState.progressFraction, 0.001f)
        assertEquals(7, finalState.results.size)
        assertTrue(finalState.findings.isNotEmpty())
        assertTrue(finalState.lastCompletedEpochMs > 0L)

        val formatted = AudioLatencyDiagnosticEngine.formatDiagnosticReport(finalState)
        assertTrue(formatted.contains("OBSIDIAN AUDIO OUTPUT LATENCY & BUFFER DIAGNOSTIC"))
        assertTrue(formatted.contains("192 kHz"))
        assertTrue(formatted.contains("16384"))
    }

    @Test
    fun `default Android probe snapshot safely queries Robolectric AudioManager`() {
        AudioLatencyDiagnosticEngine.refreshSnapshot(context, lowLatencyPipelineEnabled = true)
        val snap = AudioLatencyDiagnosticEngine.state.value.snapshot
        assertTrue(snap.nativeSampleRateHz >= 8000)
        assertTrue(snap.halFramesPerBuffer >= 64)
        assertTrue(snap.halPeriodLatencyMs > 0f)
    }
}
