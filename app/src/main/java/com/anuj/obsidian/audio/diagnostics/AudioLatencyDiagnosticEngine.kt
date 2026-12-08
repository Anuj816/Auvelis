package com.anuj.obsidian.audio.diagnostics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import androidx.compose.runtime.Immutable
import com.anuj.obsidian.audio.usb.DacClassification
import com.anuj.obsidian.audio.usb.UsbDacInfo
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.dsp.DspRealtimeTelemetry
import com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.util.AudioBufferConfig
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

enum class AudioRootCauseCategory(val label: String) {
    HEALTHY("Healthy"),
    DECODER_STARVATION("Decoder / Source Starvation"),
    AUDIOTRACK_UNDERRUN("AudioTrack Sink Underrun"),
    DSP_OVERLOAD("DSP Real-Time Budget Overload"),
    CPU_SCHEDULING_DELAY("CPU Scheduling / Multitasking Contention"),
    SERVICE_COMMAND_DELAY("MediaService / Notification Dispatch Delay")
}

@Immutable
data class AudioRuntimeHealthSnapshot(
    val totalUnderruns: Int = 0,
    val lastUnderrunBufferMs: Long = 0L,
    val lastUnderrunElapsedSinceFeedMs: Long = 0L,
    val configuredPcmMinBufferMs: Int = 250,
    val configuredPcmMaxBufferMs: Int = 500,
    val configuredPcmMultiplier: Int = 2,
    val configuredLoadMinMs: Int = 25_000,
    val configuredLoadMaxMs: Int = 60_000,
    val deviceTierLabel: String = "Balanced",
    val dspLastExecUs: Long = 0L,
    val dspMaxExecUs: Long = 0L,
    val dspAvgExecUs: Long = 0L,
    val dspBudgetUs: Long = 0L,
    val dspBudgetOverrunCount: Long = 0L,
    val lastCommandDispatchLatencyMs: Long = 0L,
    val maxCommandDispatchLatencyMs: Long = 0L,
    val lastCommandAction: String = "",
    val lastTrackTransitionLatencyMs: Long = 0L,
    val rootCause: AudioRootCauseCategory = AudioRootCauseCategory.HEALTHY
)

enum class BufferProbeStatus(val label: String) {
    OPTIMAL("OPTIMAL"),
    BOTTLENECK("BOTTLENECK"),
    UNSUPPORTED("UNSUPPORTED")
}

enum class BottleneckSeverity(val label: String) {
    OPTIMAL("HEALTHY"),
    WARNING("WARNING"),
    CRITICAL("BOTTLENECK")
}

@Immutable
data class BufferTestProfile(
    val id: String,
    val label: String,
    val sampleRateHz: Int,
    val encoding: Int,
    val encodingLabel: String,
    val requestedBufferFrames: Int,
    val lowLatencyMode: Boolean,
    val isHighResolution: Boolean
)

@Immutable
data class BufferBenchmarkResult(
    val profileId: String,
    val label: String,
    val sampleRateHz: Int,
    val encodingLabel: String,
    val isHighResolution: Boolean,
    val minHalBufferFrames: Int,
    val requestedBufferFrames: Int,
    val allocatedBufferFrames: Int,
    val bufferPeriodMs: Float,
    val measuredOutputLatencyMs: Float,
    val halCreateLatencyMs: Float,
    val avgWriteTimeMs: Float,
    val maxWriteTimeMs: Float,
    val writeJitterMs: Float,
    val dspFrameBudgetMs: Float,
    val realtimeDeadlineMs: Float,
    val underrunDelta: Int,
    val status: BufferProbeStatus,
    val bottleneckNote: String? = null
)

@Immutable
data class AudioBottleneckFinding(
    val id: String,
    val title: String,
    val detail: String,
    val recommendation: String,
    val severity: BottleneckSeverity
)

@Immutable
data class AudioLatencySnapshot(
    val outputDeviceName: String = "Internal Audio Output",
    val routeClassification: DacClassification = DacClassification.SPEAKER,
    val nativeSampleRateHz: Int = 48000,
    val halFramesPerBuffer: Int = 256,
    val halPeriodLatencyMs: Float = 5.3f,
    val systemOutputLatencyMs: Float? = null,
    val activeSinkSampleRateHz: Int = 48000,
    val activeSinkBitDepthLabel: String = "16-bit",
    val configuredExoMinBufferMs: Int = 250,
    val configuredExoMaxBufferMs: Int = 500,
    val lowLatencyPipelineEnabled: Boolean = true,
    val isApi34BitPerfectActive: Boolean = false,
    val observedUnderruns: Int = 0
)

@Immutable
data class AudioLatencyDiagnosticState(
    val isRunning: Boolean = false,
    val progressFraction: Float = 0f,
    val currentProbeLabel: String = "",
    val selectedFocusFrames: Int? = null,
    val snapshot: AudioLatencySnapshot = AudioLatencySnapshot(),
    val results: List<BufferBenchmarkResult> = emptyList(),
    val findings: List<AudioBottleneckFinding> = emptyList(),
    val lastCompletedEpochMs: Long = 0L,
    val errorMessage: String? = null
)

interface NativeAudioProbeExecutor {
    fun captureSnapshot(context: Context, lowLatencyPipelineEnabled: Boolean): AudioLatencySnapshot
    suspend fun probeProfile(context: Context, profile: BufferTestProfile, snapshot: AudioLatencySnapshot): BufferBenchmarkResult
}

object AudioLatencyDiagnosticEngine {
    private val scope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("AudioLatencyDiagnosticEngine")
    )

    private val _state = MutableStateFlow(AudioLatencyDiagnosticState())
    val state: StateFlow<AudioLatencyDiagnosticState> = _state.asStateFlow()

    @Volatile
    private var activeRunJob: Job? = null

    @Volatile
    var probeExecutor: NativeAudioProbeExecutor = AndroidNativeAudioProbeExecutor

    const val CONFIGURED_EXO_MIN_PCM_US = 250_000
    const val CONFIGURED_EXO_MAX_PCM_US = 500_000

    // Lightweight lock-free runtime telemetry (zero allocations, zero continuous audio-thread logging)
    private val runtimeUnderrunCount = AtomicInteger(0)
    private val lastUnderrunBufferMs = AtomicLong(0L)
    private val lastUnderrunElapsedFeedMs = AtomicLong(0L)
    private val lastCmdLatencyMs = AtomicLong(0L)
    private val maxCmdLatencyMs = AtomicLong(0L)
    @Volatile private var lastCmdActionName: String = ""
    private val lastTrackTransitionMs = AtomicLong(0L)

    fun recordRuntimeUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
        runtimeUnderrunCount.incrementAndGet()
        lastUnderrunBufferMs.set(bufferSizeMs.coerceAtLeast(0L))
        lastUnderrunElapsedFeedMs.set(elapsedSinceLastFeedMs.coerceAtLeast(0L))
    }

    fun getObservedUnderrunCount(): Int = runtimeUnderrunCount.get()

    fun recordCommandDispatchLatency(action: String, latencyMs: Long) {
        val safeMs = latencyMs.coerceAtLeast(0L)
        lastCmdActionName = action
        lastCmdLatencyMs.set(safeMs)
        var curMax = maxCmdLatencyMs.get()
        while (safeMs > curMax && !maxCmdLatencyMs.compareAndSet(curMax, safeMs)) {
            curMax = maxCmdLatencyMs.get()
        }
    }

    fun recordTrackTransitionLatency(latencyMs: Long) {
        lastTrackTransitionMs.set(latencyMs.coerceAtLeast(0L))
    }

    fun resetRuntimeTelemetry() {
        runtimeUnderrunCount.set(0)
        lastUnderrunBufferMs.set(0L)
        lastUnderrunElapsedFeedMs.set(0L)
        lastCmdLatencyMs.set(0L)
        maxCmdLatencyMs.set(0L)
        lastCmdActionName = ""
        lastTrackTransitionMs.set(0L)
    }

    /**
     * Pure deterministic classifier distinguishing DSP overload, decoder starvation,
     * CPU scheduling contention, AudioTrack sink underruns, and service command delays.
     */
    fun classifyRootCause(
        underrunCount: Int,
        lastElapsedSinceFeedMs: Long,
        dspTelemetry: DspRealtimeTelemetry,
        maxCommandDispatchMs: Long,
        bufferConfig: AudioBufferConfig = AudioBufferConfigEvaluator.lastEvaluatedConfig
    ): AudioRootCauseCategory {
        val budgetUs = dspTelemetry.lastBudgetUs.coerceAtLeast(1L)
        val dspOverloaded = dspTelemetry.budgetOverrunCount > 0L ||
            (dspTelemetry.processedBuffers > 0L && dspTelemetry.maxExecUs > (budgetUs * 85L / 100L))
        if (dspOverloaded) {
            return AudioRootCauseCategory.DSP_OVERLOAD
        }
        if (underrunCount > 0) {
            val pcmFloorMs = bufferConfig.minPcmBufferMs.toLong().coerceAtLeast(120L)
            return when {
                lastElapsedSinceFeedMs >= pcmFloorMs * 2L -> AudioRootCauseCategory.DECODER_STARVATION
                lastElapsedSinceFeedMs > (pcmFloorMs / 2L) -> AudioRootCauseCategory.CPU_SCHEDULING_DELAY
                else -> AudioRootCauseCategory.AUDIOTRACK_UNDERRUN
            }
        }
        if (maxCommandDispatchMs >= 150L) {
            return AudioRootCauseCategory.SERVICE_COMMAND_DELAY
        }
        return AudioRootCauseCategory.HEALTHY
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun captureRuntimeHealthSnapshot(
        dspTelemetry: DspRealtimeTelemetry = ObsidianDspEngine.pcmDspProcessor.getRealtimeTelemetry(),
        bufferConfig: AudioBufferConfig = AudioBufferConfigEvaluator.lastEvaluatedConfig
    ): AudioRuntimeHealthSnapshot {
        val underruns = maxOf(runtimeUnderrunCount.get(), UsbDacOutputManager.dacInfo.value.audioUnderrunCount)
        val elapsedFeed = lastUnderrunElapsedFeedMs.get()
        val maxCmd = maxCmdLatencyMs.get()
        return AudioRuntimeHealthSnapshot(
            totalUnderruns = underruns,
            lastUnderrunBufferMs = lastUnderrunBufferMs.get(),
            lastUnderrunElapsedSinceFeedMs = elapsedFeed,
            configuredPcmMinBufferMs = bufferConfig.minPcmBufferMs,
            configuredPcmMaxBufferMs = bufferConfig.maxPcmBufferMs,
            configuredPcmMultiplier = bufferConfig.pcmBufferMultiplicationFactor,
            configuredLoadMinMs = bufferConfig.minBufferMs,
            configuredLoadMaxMs = bufferConfig.maxBufferMs,
            deviceTierLabel = bufferConfig.deviceTierLabel,
            dspLastExecUs = dspTelemetry.lastExecUs,
            dspMaxExecUs = dspTelemetry.maxExecUs,
            dspAvgExecUs = dspTelemetry.avgExecUs,
            dspBudgetUs = dspTelemetry.lastBudgetUs,
            dspBudgetOverrunCount = dspTelemetry.budgetOverrunCount,
            lastCommandDispatchLatencyMs = lastCmdLatencyMs.get(),
            maxCommandDispatchLatencyMs = maxCmd,
            lastCommandAction = lastCmdActionName,
            lastTrackTransitionLatencyMs = lastTrackTransitionMs.get(),
            rootCause = classifyRootCause(
                underrunCount = underruns,
                lastElapsedSinceFeedMs = elapsedFeed,
                dspTelemetry = dspTelemetry,
                maxCommandDispatchMs = maxCmd,
                bufferConfig = bufferConfig
            )
        )
    }

    fun refreshSnapshot(context: Context, lowLatencyPipelineEnabled: Boolean = true) {
        val snap = probeExecutor.captureSnapshot(context.applicationContext, lowLatencyPipelineEnabled)
        val current = _state.value
        val updatedFindings = if (current.results.isNotEmpty()) {
            analyzeBottlenecks(snap, current.results)
        } else {
            analyzeBottlenecks(snap, emptyList())
        }
        _state.value = current.copy(
            snapshot = snap,
            findings = updatedFindings
        )
    }

    fun selectFocusBufferFrames(frames: Int?) {
        _state.value = _state.value.copy(selectedFocusFrames = frames)
    }

    fun buildProfilesForSweep(
        halFramesPerBuffer: Int,
        focusFrames: Int?
    ): List<BufferTestProfile> {
        val safeHal = halFramesPerBuffer.coerceIn(64, 2048)
        val enc24OrFloat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioFormat.ENCODING_PCM_24BIT_PACKED
        } else {
            AudioFormat.ENCODING_PCM_FLOAT
        }
        val enc24Label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "PCM 24-bit"
        } else {
            "PCM 32f"
        }

        if (focusFrames != null) {
            val target = focusFrames.coerceIn(512, 32768)
            return listOf(
                BufferTestProfile(
                    id = "48k_16_${target}",
                    label = "48 kHz • PCM 16-bit • ${target}f",
                    sampleRateHz = 48000,
                    encoding = AudioFormat.ENCODING_PCM_16BIT,
                    encodingLabel = "PCM 16-bit",
                    requestedBufferFrames = target,
                    lowLatencyMode = target <= 1024,
                    isHighResolution = false
                ),
                BufferTestProfile(
                    id = "48k_f32_${target}",
                    label = "48 kHz • PCM 32f • ${target}f",
                    sampleRateHz = 48000,
                    encoding = AudioFormat.ENCODING_PCM_FLOAT,
                    encodingLabel = "PCM 32f",
                    requestedBufferFrames = target,
                    lowLatencyMode = false,
                    isHighResolution = false
                ),
                BufferTestProfile(
                    id = "96k_24_${target}",
                    label = "96 kHz • $enc24Label • ${target}f",
                    sampleRateHz = 96000,
                    encoding = enc24OrFloat,
                    encodingLabel = enc24Label,
                    requestedBufferFrames = target,
                    lowLatencyMode = false,
                    isHighResolution = true
                ),
                BufferTestProfile(
                    id = "96k_f32_${target}",
                    label = "96 kHz • PCM 32f • ${target}f",
                    sampleRateHz = 96000,
                    encoding = AudioFormat.ENCODING_PCM_FLOAT,
                    encodingLabel = "PCM 32f",
                    requestedBufferFrames = target,
                    lowLatencyMode = false,
                    isHighResolution = true
                ),
                BufferTestProfile(
                    id = "192k_f32_${target}",
                    label = "192 kHz • PCM 32f • ${target}f",
                    sampleRateHz = 192000,
                    encoding = AudioFormat.ENCODING_PCM_FLOAT,
                    encodingLabel = "PCM 32f",
                    requestedBufferFrames = target,
                    lowLatencyMode = false,
                    isHighResolution = true
                )
            )
        }

        val fastTarget = max(256, safeHal * 2)
        return listOf(
            BufferTestProfile(
                id = "48k_fast_hal",
                label = "48 kHz • PCM 16-bit • HAL Low-Latency (${fastTarget}f)",
                sampleRateHz = 48000,
                encoding = AudioFormat.ENCODING_PCM_16BIT,
                encodingLabel = "PCM 16-bit",
                requestedBufferFrames = fastTarget,
                lowLatencyMode = true,
                isHighResolution = false
            ),
            BufferTestProfile(
                id = "48k_f32_2048",
                label = "48 kHz • PCM 32f • Studio (2048f)",
                sampleRateHz = 48000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                encodingLabel = "PCM 32f",
                requestedBufferFrames = 2048,
                lowLatencyMode = false,
                isHighResolution = false
            ),
            BufferTestProfile(
                id = "96k_24_4096",
                label = "96 kHz • $enc24Label • Hi-Res (4096f)",
                sampleRateHz = 96000,
                encoding = enc24OrFloat,
                encodingLabel = enc24Label,
                requestedBufferFrames = 4096,
                lowLatencyMode = false,
                isHighResolution = true
            ),
            BufferTestProfile(
                id = "96k_f32_4096",
                label = "96 kHz • PCM 32f • Hi-Res (4096f)",
                sampleRateHz = 96000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                encodingLabel = "PCM 32f",
                requestedBufferFrames = 4096,
                lowLatencyMode = false,
                isHighResolution = true
            ),
            BufferTestProfile(
                id = "96k_f32_8192",
                label = "96 kHz • PCM 32f • Deep Hi-Res (8192f)",
                sampleRateHz = 96000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                encodingLabel = "PCM 32f",
                requestedBufferFrames = 8192,
                lowLatencyMode = false,
                isHighResolution = true
            ),
            BufferTestProfile(
                id = "192k_f32_8192",
                label = "192 kHz • PCM 32f • Ultra Hi-Res (8192f)",
                sampleRateHz = 192000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                encodingLabel = "PCM 32f",
                requestedBufferFrames = 8192,
                lowLatencyMode = false,
                isHighResolution = true
            ),
            BufferTestProfile(
                id = "192k_f32_16384",
                label = "192 kHz • PCM 32f • Max Buffer Stress (16384f)",
                sampleRateHz = 192000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                encodingLabel = "PCM 32f",
                requestedBufferFrames = 16384,
                lowLatencyMode = false,
                isHighResolution = true
            )
        )
    }

    fun startDiagnostic(
        context: Context,
        lowLatencyPipelineEnabled: Boolean = true,
        focusBufferFrames: Int? = _state.value.selectedFocusFrames
    ): Job {
        activeRunJob?.cancel()
        val appContext = context.applicationContext
        val job = scope.launch {
            val snap = probeExecutor.captureSnapshot(appContext, lowLatencyPipelineEnabled)
            val profiles = buildProfilesForSweep(snap.halFramesPerBuffer, focusBufferFrames)
            _state.value = _state.value.copy(
                isRunning = true,
                progressFraction = 0.05f,
                currentProbeLabel = "Initializing native audio probe...",
                selectedFocusFrames = focusBufferFrames,
                snapshot = snap,
                results = emptyList(),
                errorMessage = null
            )

            val collected = mutableListOf<BufferBenchmarkResult>()
            try {
                profiles.forEachIndexed { index, profile ->
                    _state.value = _state.value.copy(
                        progressFraction = ((index + 0.15f) / profiles.size.toFloat()).coerceIn(0.05f, 0.96f),
                        currentProbeLabel = profile.label
                    )
                    val result = withTimeoutOrNull(2500L) {
                        probeExecutor.probeProfile(appContext, profile, snap)
                    } ?: BufferBenchmarkResult(
                        profileId = profile.id,
                        label = profile.label,
                        sampleRateHz = profile.sampleRateHz,
                        encodingLabel = profile.encodingLabel,
                        isHighResolution = profile.isHighResolution,
                        minHalBufferFrames = 0,
                        requestedBufferFrames = profile.requestedBufferFrames,
                        allocatedBufferFrames = 0,
                        bufferPeriodMs = 0f,
                        measuredOutputLatencyMs = 0f,
                        halCreateLatencyMs = 0f,
                        avgWriteTimeMs = 0f,
                        maxWriteTimeMs = 0f,
                        writeJitterMs = 0f,
                        dspFrameBudgetMs = 0f,
                        realtimeDeadlineMs = 0f,
                        underrunDelta = 0,
                        status = BufferProbeStatus.BOTTLENECK,
                        bottleneckNote = "AudioTrack probe timed out (>2500 ms) — native HAL write stall"
                    )
                    collected += result
                    _state.value = _state.value.copy(
                        results = collected.toList(),
                        progressFraction = ((index + 1f) / profiles.size.toFloat()).coerceIn(0.1f, 0.99f)
                    )
                }

                val findings = analyzeBottlenecks(snap, collected)
                _state.value = _state.value.copy(
                    isRunning = false,
                    progressFraction = 1f,
                    currentProbeLabel = "Diagnostic complete",
                    results = collected,
                    findings = findings,
                    lastCompletedEpochMs = System.currentTimeMillis(),
                    errorMessage = null
                )
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    currentProbeLabel = "Diagnostic cancelled"
                )
                throw e
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    currentProbeLabel = "",
                    errorMessage = t.message ?: "Native audio diagnostic failed"
                )
            }
        }
        activeRunJob = job
        return job
    }

    fun cancelDiagnostic() {
        activeRunJob?.cancel()
        activeRunJob = null
        _state.value = _state.value.copy(
            isRunning = false,
            currentProbeLabel = "Cancelled"
        )
    }

    fun analyzeBottlenecks(
        snapshot: AudioLatencySnapshot,
        results: List<BufferBenchmarkResult>
    ): List<AudioBottleneckFinding> {
        val findings = mutableListOf<AudioBottleneckFinding>()

        // 1. Media3 ExoPlayer AudioTrack buffer window check
        if (snapshot.configuredExoMinBufferMs >= 500) {
            val modeLabel = if (snapshot.lowLatencyPipelineEnabled) "enabled" else "disabled"
            findings += AudioBottleneckFinding(
                id = "exo_pcm_buffer_depth",
                title = "Deep Media3 AudioTrack PCM Queue (${snapshot.configuredExoMinBufferMs}–${snapshot.configuredExoMaxBufferMs} ms)",
                detail = "Hardware HAL period is ${round1(snapshot.halPeriodLatencyMs)} ms, but DefaultAudioTrackBufferSizeProvider allocates a ${snapshot.configuredExoMinBufferMs} ms minimum PCM sink buffer (Low-Latency toggle is $modeLabel). This protects against OEM crackle but adds sink queue delay to live DSP changes and scrubs.",
                recommendation = "Use HAL-aligned buffer windows when running USB Direct DACs, or keep deep buffering on Speaker/BT to prevent AudioFlinger underruns.",
                severity = BottleneckSeverity.WARNING
            )
        }

        // 2. Sample rate resampling mismatch check
        if (snapshot.activeSinkSampleRateHz > 0 &&
            snapshot.nativeSampleRateHz > 0 &&
            snapshot.activeSinkSampleRateHz != snapshot.nativeSampleRateHz &&
            !snapshot.isApi34BitPerfectActive
        ) {
            findings += AudioBottleneckFinding(
                id = "src_resampling_overhead",
                title = "OS Mixer Resampling Active (${snapshot.activeSinkSampleRateHz} Hz → ${snapshot.nativeSampleRateHz} Hz)",
                detail = "Active stream rate differs from native AudioFlinger mixer rate (${snapshot.nativeSampleRateHz} Hz) without API 34 Bit-Perfect bypass, forcing real-time software SRC resampling in the native layer.",
                recommendation = "Set Target Audio Resampling Rate to match ${snapshot.nativeSampleRateHz / 1000.0} kHz or enable Bit-Perfect Direct USB DAC mode.",
                severity = BottleneckSeverity.WARNING
            )
        }

        // 3. Bluetooth wireless latency floor
        if (snapshot.routeClassification == DacClassification.BLUETOOTH_HD) {
            findings += AudioBottleneckFinding(
                id = "bluetooth_transport_floor",
                title = "Bluetooth Wireless Codec Transport Floor",
                detail = "Audio is routed over ${snapshot.outputDeviceName} (Bluetooth A2DP/BLE). Wireless packetization adds 120–250 ms outside local AudioTrack buffer timing.",
                recommendation = "Connect a wired headset or USB-C DAC for sub-25 ms low-latency monitoring and bit-perfect high-res testing.",
                severity = BottleneckSeverity.WARNING
            )
        }

        // 4. Observed playback underruns
        if (snapshot.observedUnderruns > 0) {
            findings += AudioBottleneckFinding(
                id = "playback_underruns",
                title = "Live Playback Underruns Recorded (${snapshot.observedUnderruns})",
                detail = "Media3's active AudioTrack reported ${snapshot.observedUnderruns} buffer starvation event(s) during playback.",
                recommendation = "Disable aggressive battery optimization or avoid heavy concurrent GPU/DSP loads when streaming high-bitrate FLAC/WAV.",
                severity = BottleneckSeverity.CRITICAL
            )
        }

        // 5. Probe-specific high-resolution buffer bottlenecks
        val highResResults = results.filter { it.isHighResolution }
        val unsupportedHighRes = highResResults.filter { it.status == BufferProbeStatus.UNSUPPORTED }
        val stalledHighRes = highResResults.filter { it.status == BufferProbeStatus.BOTTLENECK }
        val fastPathBlocked = results.firstOrNull {
            it.profileId == "48k_fast_hal" &&
                it.requestedBufferFrames > 0 &&
                it.allocatedBufferFrames > (it.requestedBufferFrames * 1.75f)
        }

        if (fastPathBlocked != null) {
            findings += AudioBottleneckFinding(
                id = "hal_fast_path_blocked",
                title = "AudioFlinger Fast-Path Bypassed (${fastPathBlocked.allocatedBufferFrames}f vs ${fastPathBlocked.requestedBufferFrames}f)",
                detail = "Native AudioTrack expanded the low-latency request from ${fastPathBlocked.requestedBufferFrames} frames to ${fastPathBlocked.allocatedBufferFrames} frames (${round1(fastPathBlocked.measuredOutputLatencyMs)} ms measured), indicating OS effects or non-fast mixer routing.",
                recommendation = "Disable system-wide equalizer/Dolby effects or switch output route from Bluetooth to wired/USB for true HAL fast-track playback.",
                severity = BottleneckSeverity.WARNING
            )
        }

        if (stalledHighRes.isNotEmpty()) {
            val worst = stalledHighRes.maxByOrNull { it.maxWriteTimeMs / max(0.1f, it.realtimeDeadlineMs) } ?: stalledHighRes.first()
            findings += AudioBottleneckFinding(
                id = "hires_buffer_bottleneck",
                title = "Hi-Res Buffer Bottleneck at ${worst.sampleRateHz / 1000} kHz (${worst.allocatedBufferFrames}f)",
                detail = worst.bottleneckNote
                    ?: "Max AudioTrack write (${round1(worst.maxWriteTimeMs)} ms) approached or exceeded real-time frame deadline (${round1(worst.realtimeDeadlineMs)} ms) with ${worst.underrunDelta} underruns.",
                recommendation = "Prefer 48/96 kHz Float32 with >= 4096-frame AudioTrack buffers on this device, or attach an external USB-C DAC supporting native 192 kHz clock.",
                severity = BottleneckSeverity.CRITICAL
            )
        }

        if (unsupportedHighRes.isNotEmpty()) {
            val rates = unsupportedHighRes.map { "${it.sampleRateHz / 1000}kHz ${it.encodingLabel}" }.distinct().joinToString(", ")
            findings += AudioBottleneckFinding(
                id = "hires_format_rejected",
                title = "Native HAL Rejected Hi-Res Format ($rates)",
                detail = "AudioTrack/AudioFlinger returned unsupported format or failed initialization for $rates on the current output sink.",
                recommendation = "Use PCM 32-bit Float software path (AudioFlinger) or connect a USB DAC that advertises native 96/192 kHz hardware descriptors.",
                severity = BottleneckSeverity.WARNING
            )
        }

        val highDspLoad = results.firstOrNull {
            it.bufferPeriodMs > 0f && (it.dspFrameBudgetMs / it.bufferPeriodMs) > 0.35f
        }
        if (highDspLoad != null) {
            val pct = ((highDspLoad.dspFrameBudgetMs / highDspLoad.bufferPeriodMs) * 100f).roundToInt()
            findings += AudioBottleneckFinding(
                id = "dsp_cpu_headroom",
                title = "Elevated Float32 Biquad DSP Load ($pct% of ${highDspLoad.sampleRateHz / 1000} kHz Budget)",
                detail = "Processing ${highDspLoad.allocatedBufferFrames} stereo Float32 frames across multi-band biquads took ${round2(highDspLoad.dspFrameBudgetMs)} ms out of ${round1(highDspLoad.bufferPeriodMs)} ms available.",
                recommendation = "Avoid stacking Parametric + 31-Band EQ + Convolution IR simultaneously at 192 kHz on battery-saver cores.",
                severity = BottleneckSeverity.WARNING
            )
        }

        if (findings.none { it.severity == BottleneckSeverity.CRITICAL || it.severity == BottleneckSeverity.WARNING }) {
            findings += AudioBottleneckFinding(
                id = "native_layer_optimal",
                title = "Native Audio Layer & Hi-Res Buffers Healthy",
                detail = "All probed sample rates and buffer sizes stayed safely under real-time write deadlines with zero native underruns.",
                recommendation = "Audio pipeline is clear for bit-perfect and Float32 high-resolution playback.",
                severity = BottleneckSeverity.OPTIMAL
            )
        }

        return findings
    }

    fun formatDiagnosticReport(state: AudioLatencyDiagnosticState = _state.value): String {
        val snap = state.snapshot
        return buildString {
            append("=== AUVELIS AUDIO OUTPUT LATENCY & BUFFER DIAGNOSTIC ===\n")
            append("Output Device: ${snap.outputDeviceName} (${snap.routeClassification.label})\n")
            append("Native HAL: ${snap.nativeSampleRateHz} Hz | ${snap.halFramesPerBuffer} frames/period (${round1(snap.halPeriodLatencyMs)} ms)\n")
            append("System Output Latency API: ${snap.systemOutputLatencyMs?.let { "${round1(it)} ms" } ?: "Unavailable"}\n")
            append("Active Sink: ${snap.activeSinkSampleRateHz} Hz | ${snap.activeSinkBitDepthLabel} | API34 Bit-Perfect=${snap.isApi34BitPerfectActive}\n")
            append("ExoPlayer Sink Window: ${snap.configuredExoMinBufferMs}–${snap.configuredExoMaxBufferMs} ms (LowLatency=${snap.lowLatencyPipelineEnabled})\n")
            append("Observed Playback Underruns: ${snap.observedUnderruns}\n\n")

            if (state.results.isNotEmpty()) {
                append("--- HIGH-RES BUFFER PROBE RESULTS ---\n")
                state.results.forEach { r ->
                    append("• ${r.label} [${r.status.label}]\n")
                    append("  Allocated=${r.allocatedBufferFrames}f (HAL min=${r.minHalBufferFrames}f) | Period=${round1(r.bufferPeriodMs)}ms | Latency=${round1(r.measuredOutputLatencyMs)}ms\n")
                    append("  Write Avg/Max=${round2(r.avgWriteTimeMs)}/${round2(r.maxWriteTimeMs)}ms (Deadline=${round1(r.realtimeDeadlineMs)}ms, Jitter=${round2(r.writeJitterMs)}ms) | DSP=${round2(r.dspFrameBudgetMs)}ms | Underruns=${r.underrunDelta}\n")
                    if (!r.bottleneckNote.isNullOrBlank()) {
                        append("  Note: ${r.bottleneckNote}\n")
                    }
                }
                append("\n")
            }

            val runtimeHealth = captureRuntimeHealthSnapshot()
            append("--- LIVE RUNTIME TELEMETRY ---\n")
            append("Device Buffer Tier: ${runtimeHealth.deviceTierLabel} | PCM=${runtimeHealth.configuredPcmMinBufferMs}–${runtimeHealth.configuredPcmMaxBufferMs}ms (${runtimeHealth.configuredPcmMultiplier}x) | Load=${runtimeHealth.configuredLoadMinMs / 1000}–${runtimeHealth.configuredLoadMaxMs / 1000}s\n")
            append("DSP Hot Path: Avg=${runtimeHealth.dspAvgExecUs}µs | Max=${runtimeHealth.dspMaxExecUs}µs | Budget=${runtimeHealth.dspBudgetUs}µs | Overruns=${runtimeHealth.dspBudgetOverrunCount}\n")
            append("Control Latency: LastCmd=${runtimeHealth.lastCommandDispatchLatencyMs}ms (Max=${runtimeHealth.maxCommandDispatchLatencyMs}ms, Action=${runtimeHealth.lastCommandAction.ifBlank { "none" }}) | TrackTransition=${runtimeHealth.lastTrackTransitionLatencyMs}ms\n")
            append("Runtime Classification: ${runtimeHealth.rootCause.label}\n\n")

            if (state.findings.isNotEmpty()) {
                append("--- BOTTLENECK ANALYSIS ---\n")
                state.findings.forEach { f ->
                    append("[${f.severity.label}] ${f.title}\n")
                    append("  Detail: ${f.detail}\n")
                    append("  Fix: ${f.recommendation}\n")
                }
            }
        }
    }

    internal fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
    internal fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}

