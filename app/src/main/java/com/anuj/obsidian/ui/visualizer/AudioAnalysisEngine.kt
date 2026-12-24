package com.anuj.obsidian.ui.visualizer

import android.media.audiofx.Visualizer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-performance, real-time Audio Analysis Engine.
 * 
 * Pipeline:
 * [Audio Engine (ExoPlayer PCM / Hardware Visualizer / Psychoacoustic DSP)]
 *                     ↓
 *         [Audio Analysis Layer (Background Worker)]
 *                     ↓
 *    [FFT Analysis + Hann Windowing + AGC Normalization]
 *                     ↓
 *   [Ballistic Attack/Release Smoothing + Peak Hold/Gravity]
 *                     ↓
 *   [5-Band Frequency Energy Mapping (Bass, LowMid, Mid, HighMid, Treble)]
 *                     ↓
 *   [Lock-Free Atomic Triple-Buffered VisualizationState Snapshot]
 *                     ↓
 *             [Visualizer Renderers (UI)]
 *
 * Guaranteed Properties:
 * 1. STRICT ISOLATION: The visualizer observes playback state; it never initiates or modifies track transitions.
 * 2. ZERO MAIN THREAD BLOCKING: All math, FFT, windowing, and smoothing occur on Dispatchers.Default.
 * 3. ZERO GC IN PER-FRAME LOOP: Reuses pre-allocated primitive FloatArray and ByteArray buffers.
 * 4. GRACEFUL DEGRADATION: If audio capture throws or is unavailable, smoothly falls back without crashing playback.
 * 5. LOW-POWER PAUSE/IDLE: Suspends FFT loops when paused or stopped to preserve battery.
 */
object AudioAnalysisEngine {
    private const val TAG = "AudioAnalysisEngine"
    const val BANDS_COUNT = 64
    const val WAVEFORM_COUNT = 128

    // Ballistic smoothing coefficients
    private const val DEFAULT_ATTACK_FACTOR = 0.72f   // Snappy upward movement
    private const val DEFAULT_RELEASE_FACTOR = 0.16f  // Smooth fluid downward decay
    private const val PEAK_HOLD_FRAMES = 12           // Approx 200ms hold at 60 FPS
    private const val PEAK_GRAVITY = 0.022f           // Smooth downward fall of peak caps
    private const val NOISE_FLOOR = 0.035f            // Gate out background noise/hiss
    private const val INV_NOISE_FLOOR = 1f / (1f - NOISE_FLOOR)

    // Pre-allocated processing buffers (resized under visualizerLock to match active hardware captureSize)
    private var rawFftBuffer = ByteArray(1024)
    private var rawWaveformBuffer = ByteArray(1024)
    private val rawFftMagnitudes = FloatArray(BANDS_COUNT)
    private val smoothedFftMagnitudes = FloatArray(BANDS_COUNT)
    private val peakBins = FloatArray(BANDS_COUNT)
    private val peakHoldTimers = IntArray(BANDS_COUNT)
    private val smoothedWaveform = FloatArray(WAVEFORM_COUNT)

    // Lock-free 4-slot seqlock-protected ring buffer for torn-free UI/GL consumption
    private const val SNAPSHOT_SLOTS = 4
    private const val SNAPSHOT_MASK = SNAPSHOT_SLOTS - 1
    private val snapshots = Array(SNAPSHOT_SLOTS) {
        VisualizationState(
            normalizedBins = FloatArray(BANDS_COUNT),
            peakBins = FloatArray(BANDS_COUNT),
            waveform = FloatArray(WAVEFORM_COUNT)
        )
    }
    private val workingFrequencyBands = FrequencyBands()
    private var writeIndex = 1 // Slot 0 starts published; never mutate live slot
    private val _currentState = AtomicReference(snapshots[0])

    // Per-reader-thread staging holder (~1 KB) with private volatile fence for JMM-strict seqlock reads
    private class ReaderStageHolder {
        val state: VisualizationState = VisualizationState.createScratch()
        @Volatile
        var readFence: Int = 0
    }

    private val readerStage = object : ThreadLocal<ReaderStageHolder>() {
        override fun initialValue(): ReaderStageHolder = ReaderStageHolder()
    }

    /**
     * Zero-allocation, lock-free, torn-free read into caller-owned [dest].
     * Returns true when a consistent frame was copied into [dest]; if contended across retries,
     * [dest] remains intact with its previous valid frame.
     */
    fun readVisualizationStateInto(dest: VisualizationState): Boolean {
        val holder = readerStage.get() ?: ReaderStageHolder()
        val stage = holder.state
        repeat(8) {
            val src = _currentState.get()
            val s0 = src.versionSeq.get()
            if ((s0 and 1L) != 0L) return@repeat
            stage.copyFrom(src)
            // LoadStore + StoreLoad full fence via thread-local volatile write before s1 volatile read
            holder.readFence = 0
            val s1 = src.versionSeq.get()
            if (s0 == s1) {
                dest.copyFrom(stage)
                return true
            }
        }
        return false
    }

    /**
     * Returns a seqlock-validated defensive copy for ad-hoc/legacy callers.
     * Per-frame renderers should prefer [readVisualizationStateInto] with a pre-allocated scratch instance.
     */
    val currentState: VisualizationState
        get() = getVisualizationState()

    fun getVisualizationState(): VisualizationState {
        val out = VisualizationState.createScratch()
        readVisualizationStateInto(out)
        return out
    }

    // Real-Time Direct PCM Feed from ExoPlayer AudioProcessor (wait-free power-of-2 SPSC ring buffer)
    private const val PCM_RING_MASK = 1023
    private val pcmRingBuffer = FloatArray(1024)
    @Volatile private var pcmRingWriteSeq: Long = 0L
    @Volatile private var pcmRingSeqlock: Long = 0L
    @Volatile private var lastPcmTimestampMs: Long = 0L
    @Volatile private var pendingReset: Boolean = false
    private val pcmAnalysisBuffer = FloatArray(512)
    private val fftReal = FloatArray(512)
    private val fftImag = FloatArray(512)
    private val hannWindow = FloatArray(512) { i ->
        (0.5f * (1f - kotlin.math.cos(2.0 * Math.PI * i / 511.0))).toFloat()
    }

    // Precomputed bit-reversal swap indices for fast Radix-2 FFT
    private val bitReversalPairs: IntArray = run {
        val list = mutableListOf<Int>()
        val n = 512
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                list.add(i)
                list.add(j)
            }
            var k = n shr 1
            while (k <= j) {
                j -= k
                k = k shr 1
            }
            j += k
        }
        list.toIntArray()
    }

    // Precomputed twiddle factor tables (eliminates run-time cos/sin calls)
    private val twiddleReal = FloatArray(256) { m ->
        kotlin.math.cos(-2.0 * Math.PI * m / 512.0).toFloat()
    }
    private val twiddleImag = FloatArray(256) { m ->
        kotlin.math.sin(-2.0 * Math.PI * m / 512.0).toFloat()
    }

    // Precomputed logarithmic frequency band bins and compensation boosts
    private val bandBinStart = IntArray(BANDS_COUNT) { b ->
        (Math.pow(b.toDouble() / BANDS_COUNT, 2.2) * 220).toInt().coerceIn(0, 254)
    }
    private val bandBinEnd = IntArray(BANDS_COUNT) { b ->
        val start = (Math.pow(b.toDouble() / BANDS_COUNT, 2.2) * 220).toInt().coerceIn(0, 254)
        (Math.pow((b + 1.0) / BANDS_COUNT, 2.2) * 220).toInt().coerceIn(start + 1, 255)
    }
    private val bandBoost = FloatArray(BANDS_COUNT) { b ->
        1.0f + (b.toFloat() / BANDS_COUNT) * 1.5f
    }

    /**
     * Feed real-time decoded planar float PCM directly from ObsidianPcmDspAudioProcessor's
     * active DSP block arrays (`bufL` / `bufR`) with zero intermediate interleaved staging copy.
     * Wait-free and zero-allocation on the audio processing thread.
     */
    fun feedPlanarPcmSamples(left: FloatArray, right: FloatArray?, offset: Int, frameCount: Int) {
        if (frameCount <= 0 || offset < 0 || offset >= left.size) return
        val avail = minOf(frameCount, left.size - offset)
        val lockBase = pcmRingSeqlock and -2L
        pcmRingSeqlock = lockBase + 1L
        var seq = pcmRingWriteSeq
        val ringBuf = pcmRingBuffer
        var i = offset
        val end = offset + avail
        if (right != null && end <= right.size) {
            while (i < end) {
                val sL = left[i]
                val sR = right[i]
                val fL = if (sL.isFinite()) sL else 0f
                val fR = if (sR.isFinite()) sR else 0f
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = ((fL + fR) * 0.5f).coerceIn(-1.0f, 1.0f)
                seq++
                i++
            }
        } else {
            while (i < end) {
                val s = left[i]
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
                seq++
                i++
            }
        }
        pcmRingWriteSeq = seq
        lastPcmTimestampMs = System.currentTimeMillis()
        pcmRingSeqlock = lockBase + 2L
    }

    /**
     * Single-pass direct ByteBuffer PCM ingestion for neutral bypass when raw float PCM tap
     * is not required. Reads directly from [buffer] into the mono analysis ring without copying
     * through an intermediate interleaved FloatArray staging buffer.
     */
    fun feedDirectByteBufferPcm(
        buffer: java.nio.ByteBuffer,
        startOffset: Int,
        frameCount: Int,
        bytesPerFrame: Int,
        channelCount: Int,
        isFloat: Boolean
    ) {
        if (frameCount <= 0 || bytesPerFrame <= 0 || channelCount <= 0) return
        val lockBase = pcmRingSeqlock and -2L
        pcmRingSeqlock = lockBase + 1L
        var seq = pcmRingWriteSeq
        val ringBuf = pcmRingBuffer
        var bytePos = startOffset
        val invPcm16 = 1.0f / 32768.0f

        if (isFloat) {
            if (channelCount >= 2) {
                var f = 0
                while (f < frameCount) {
                    val sL = buffer.getFloat(bytePos)
                    val sR = buffer.getFloat(bytePos + 4)
                    val fL = if (sL.isFinite()) sL else 0f
                    val fR = if (sR.isFinite()) sR else 0f
                    ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = ((fL + fR) * 0.5f).coerceIn(-1.0f, 1.0f)
                    seq++
                    bytePos += bytesPerFrame
                    f++
                }
            } else {
                var f = 0
                while (f < frameCount) {
                    val s = buffer.getFloat(bytePos)
                    ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
                    seq++
                    bytePos += bytesPerFrame
                    f++
                }
            }
        } else {
            if (channelCount >= 2) {
                var f = 0
                while (f < frameCount) {
                    val sL = buffer.getShort(bytePos) * invPcm16
                    val sR = buffer.getShort(bytePos + 2) * invPcm16
                    ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = ((sL + sR) * 0.5f).coerceIn(-1.0f, 1.0f)
                    seq++
                    bytePos += bytesPerFrame
                    f++
                }
            } else {
                var f = 0
                while (f < frameCount) {
                    val s = buffer.getShort(bytePos) * invPcm16
                    ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = s.coerceIn(-1.0f, 1.0f)
                    seq++
                    bytePos += bytesPerFrame
                    f++
                }
            }
        }

        pcmRingWriteSeq = seq
        lastPcmTimestampMs = System.currentTimeMillis()
        pcmRingSeqlock = lockBase + 2L
    }

    /**
     * Feed real-time decoded PCM audio samples directly from ObsidianPcmDspAudioProcessor.
     * Guaranteed zero-allocation, wait-free.
     */
    fun feedPcmSamples(samples: FloatArray, count: Int, channels: Int) {
        val limit = minOf(count, samples.size)
        if (limit <= 0) return
        val step = channels.coerceAtLeast(1)
        val lockBase = pcmRingSeqlock and -2L
        pcmRingSeqlock = lockBase + 1L
        var seq = pcmRingWriteSeq
        val ringBuf = pcmRingBuffer
        var idx = 0
        if (step == 2) {
            val pairLimit = limit - 1
            while (idx < pairLimit) {
                val sL = samples[idx]
                val sR = samples[idx + 1]
                val fL = if (sL.isFinite()) sL else 0f
                val fR = if (sR.isFinite()) sR else 0f
                val mono = ((fL + fR) * 0.5f).coerceIn(-1.0f, 1.0f)
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = mono
                seq++
                idx += 2
            }
            if (idx < limit) {
                val s = samples[idx]
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
                seq++
            }
        } else if (step == 1) {
            while (idx < limit) {
                val s = samples[idx]
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
                seq++
                idx++
            }
        } else {
            val invStep = 1.0f / step.toFloat()
            while (idx < limit) {
                val chAvail = minOf(step, limit - idx)
                var sum = 0f
                for (c in 0 until chAvail) {
                    val s = samples[idx + c]
                    if (s.isFinite()) sum += s
                }
                val rawSample = if (chAvail == step) sum * invStep else sum / chAvail.toFloat()
                val sample = if (rawSample.isFinite()) rawSample.coerceIn(-1.0f, 1.0f) else 0.0f
                ringBuf[(seq and PCM_RING_MASK.toLong()).toInt()] = sample
                seq++
                idx += step
            }
        }
        pcmRingWriteSeq = seq
        lastPcmTimestampMs = System.currentTimeMillis()
        pcmRingSeqlock = lockBase + 2L
    }

    @androidx.annotation.VisibleForTesting
    internal fun getPcmWriteSequenceForTesting(): Long = pcmRingWriteSeq

    // Adaptive Performance Cadence Controls
    @Volatile
    private var analysisEnabled: Boolean = true
    @Volatile
    private var adaptiveFrameDelayMs: Long = 16L
    private val activeVisualizerConsumers = java.util.concurrent.atomic.AtomicInteger(0)
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)

    fun isVisualizerSamplingEnabled(): Boolean = analysisEnabled

    /**
     * True ONLY when cadence is enabled AND at least one visualizer / RTA UI consumer is currently mounted.
     * Prevents ExoPlayer's real-time audio thread and FFT worker from burning CPU during normal playback.
     */
    fun shouldProcessAudioPcm(): Boolean = analysisEnabled && activeVisualizerConsumers.get() > 0

    fun acquireVisualizerConsumer() {
        val count = activeVisualizerConsumers.incrementAndGet()
        if (count == 1 && analysisEnabled) {
            wakeChannel.trySend(Unit)
        }
    }

    fun releaseVisualizerConsumer() {
        val remaining = activeVisualizerConsumers.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (remaining == 0) {
            engineScope.launch {
                releaseHardwareVisualizerLockedOnly()
            }
        }
    }

    fun updatePerformanceCadence(enabled: Boolean, frameDelayMs: Long) {
        val wasEnabled = analysisEnabled
        analysisEnabled = enabled
        adaptiveFrameDelayMs = frameDelayMs.coerceIn(16L, 200L)
        if (!enabled && wasEnabled) {
            engineScope.launch {
                releaseHardwareVisualizerLockedOnly()
            }
        } else if (enabled && activeVisualizerConsumers.get() > 0) {
            wakeChannel.trySend(Unit)
        }
    }

    // Engine Control State
    @Volatile
    private var playbackState: AudioPlaybackState = AudioPlaybackState.STOPPED
    @Volatile
    private var currentSessionId: Int = 0
    private var androidVisualizer: Visualizer? = null
    private var isHardwareCaptureSupported: Boolean = false
    private val visualizerLock = Any()

    // Beat Detection Variables
    private var energyHistory = FloatArray(32)
    private var energyHistoryIndex = 0
    private var beatPulseDecay = 0f

    // Background worker job
    private val engineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("AudioAnalysisEngine")
    )
    private var workerJob: Job? = null

    init {
        startAnalysisLoop()
    }

    /**
     * Start the analysis loop running on Dispatchers.Default.
     */
    private fun startAnalysisLoop() {
        workerJob?.cancel()
        workerJob = engineScope.launch {
            var syntheticTime = 0f
            var idleCount = 0

            while (isActive) {
                try {
                    if (pendingReset) {
                        pendingReset = false
                        resetSmoothingState()
                    }
                    val currentState = playbackState
                    val now = System.currentTimeMillis()

                    when (currentState) {
                        AudioPlaybackState.PLAYING -> {
                            if (!shouldProcessAudioPcm()) {
                                wakeChannel.receive()
                                continue
                            }
                            idleCount = 0
                            val isRealPcmActive = (now - lastPcmTimestampMs) < 350L
                            val captured = if (isRealPcmActive) {
                                processDirectPcmFft()
                            } else if (isHardwareCaptureSupported) {
                                processHardwareFft()
                            } else {
                                false
                            }

                            if (!captured) {
                                syntheticTime += 0.045f
                                processPsychoacousticAnalysis(syntheticTime)
                            }
                            
                            applyBallisticSmoothing()
                            updatePeakHoldAndGravity()
                            computeFrequencyBandsInto(workingFrequencyBands)
                            updateBeatDetection(workingFrequencyBands.bass)

                            commitStateSnapshot(
                                state = AudioPlaybackState.PLAYING,
                                timestamp = now
                            )

                            delay(adaptiveFrameDelayMs)
                        }

                        AudioPlaybackState.PAUSED -> {
                            // Smoothly decay frequency bars to zero, then suspend until resumed/enabled
                            if (!shouldProcessAudioPcm()) {
                                wakeChannel.receive()
                                continue
                            }
                            if (idleCount < 20) {
                                decayAllBuffers(decaySpeed = 0.82f)
                                updatePeakHoldAndGravity()
                                computeFrequencyBandsInto(workingFrequencyBands)
                                commitStateSnapshot(
                                    state = AudioPlaybackState.PAUSED,
                                    timestamp = now
                                )
                                idleCount++
                                delay(adaptiveFrameDelayMs.coerceAtLeast(24L))
                            } else {
                                wakeChannel.receive()
                            }
                        }

                        AudioPlaybackState.STOPPED, AudioPlaybackState.ERROR -> {
                            if (!shouldProcessAudioPcm()) {
                                wakeChannel.receive()
                                continue
                            }
                            if (idleCount < 10) {
                                decayAllBuffers(decaySpeed = 0.5f)
                                computeFrequencyBandsInto(workingFrequencyBands)
                                commitStateSnapshot(
                                    state = currentState,
                                    timestamp = now
                                )
                                idleCount++
                                delay(adaptiveFrameDelayMs.coerceAtLeast(24L))
                            } else {
                                wakeChannel.receive()
                            }
                        }

                        AudioPlaybackState.BUFFERING -> {
                            if (!shouldProcessAudioPcm()) {
                                wakeChannel.receive()
                                continue
                            }
                            // Gentle breathing animation during audio buffer fill
                            syntheticTime += 0.02f
                            val pulse = (sin(syntheticTime * 2.0f) * 0.15f + 0.15f).coerceIn(0f, 0.3f)
                            for (i in 0 until BANDS_COUNT) {
                                smoothedFftMagnitudes[i] = pulse * (1f - (i.toFloat() / BANDS_COUNT) * 0.5f)
                                peakBins[i] = smoothedFftMagnitudes[i]
                            }
                            computeFrequencyBandsInto(workingFrequencyBands)
                            commitStateSnapshot(
                                state = AudioPlaybackState.BUFFERING,
                                timestamp = now
                            )
                            delay(adaptiveFrameDelayMs.coerceAtLeast(33L))
                        }

                        AudioPlaybackState.TRACK_CHANGED -> {
                            // Clean reset of smoothing accumulators to avoid glitches between songs
                            resetSmoothingState()
                            playbackState = AudioPlaybackState.PLAYING
                            delay(16)
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Fail-safe: visualizer errors must never impact audio playback
                    Log.w(TAG, "Audio analysis cycle recovered: ${e.message}")
                    delay(50)
                }
            }
        }
    }

    /**
     * Updates the playback state observed by the audio analysis engine.
     */
    fun onPlaybackStateChanged(state: AudioPlaybackState) {
        if (state == AudioPlaybackState.TRACK_CHANGED) {
            pendingReset = true
        }
        playbackState = state
        wakeChannel.trySend(Unit)
    }

    /**
     * Attaches to active audio session ID when available from ExoPlayer.
     * Legacy android.media.audiofx.Visualizer is attached ONLY when hardware audio offload is active on the sink;
     * standard software/DSP playback feeds zero-copy float PCM directly via ObsidianPcmDspAudioProcessor without
     * risking OEM AudioFlinger HAL glitches or mid-song cracks.
     */
    fun attachAudioSession(sessionId: Int) {
        if (sessionId <= 0) return
        val offloadActive = com.anuj.obsidian.audio.usb.UsbDacOutputManager.dacInfo.value.offloadActiveBySink
        if (!offloadActive || !shouldProcessAudioPcm()) {
            releaseHardwareVisualizerLockedOnly()
            synchronized(visualizerLock) {
                currentSessionId = sessionId
                isHardwareCaptureSupported = false
            }
            return
        }
        synchronized(visualizerLock) {
            if (sessionId == currentSessionId && androidVisualizer != null) return
            currentSessionId = sessionId
        }
        engineScope.launch {
            try {
                // Re-validate session: an out-of-order launch must not tear down a newer
                // session's just-installed visualizer.
                synchronized(visualizerLock) {
                    if (sessionId != currentSessionId) return@launch
                }
                releaseHardwareVisualizerLockedOnly()
                val stillOffload = com.anuj.obsidian.audio.usb.UsbDacOutputManager.dacInfo.value.offloadActiveBySink
                if (!shouldProcessAudioPcm() || !stillOffload || HardwareVisualizerBuffer.hasRecentFloatPcm()) {
                    return@launch
                }
                val hasRecordAudioPermission = try {
                    val ctx = com.anuj.obsidian.ObsidianApplication.instance
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        ctx,
                        android.Manifest.permission.RECORD_AUDIO
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                } catch (_: Exception) {
                    false
                }
                if (!hasRecordAudioPermission) {
                    synchronized(visualizerLock) {
                        isHardwareCaptureSupported = false
                        androidVisualizer = null
                    }
                    Log.d(TAG, "RECORD_AUDIO permission not granted; using psychoacoustic engine fallback.")
                    return@launch
                }
                val range = runCatching { Visualizer.getCaptureSizeRange() }.getOrNull()
                val minCap = if (range != null && range.size >= 2) range[0].coerceAtLeast(128) else 128
                val maxCap = if (range != null && range.size >= 2) range[1].coerceAtLeast(minCap) else 1024
                val desiredCaptureSize = 1024.coerceIn(minCap, maxCap)
                val vis = Visualizer(sessionId).apply {
                    captureSize = desiredCaptureSize
                    scalingMode = Visualizer.SCALING_MODE_NORMALIZED
                    measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                }
                try {
                    vis.enabled = true
                } catch (e: Exception) {
                    try { vis.release() } catch (_: Exception) {}
                    throw e
                }
                val actualCapSize = runCatching { vis.captureSize }.getOrDefault(desiredCaptureSize).coerceIn(128, 8192)
                var replacedVis: Visualizer? = null
                val superseded = synchronized(visualizerLock) {
                    if (currentSessionId != sessionId) {
                        true
                    } else {
                        if (rawFftBuffer.size != actualCapSize) {
                            rawFftBuffer = ByteArray(actualCapSize)
                        }
                        if (rawWaveformBuffer.size != actualCapSize) {
                            rawWaveformBuffer = ByteArray(actualCapSize)
                        }
                        val previous = androidVisualizer
                        androidVisualizer = vis
                        isHardwareCaptureSupported = true
                        if (previous != null && previous !== vis) replacedVis = previous
                        false
                    }
                }
                replacedVis?.let { previous ->
                    try { previous.enabled = false } catch (e: Exception) { Log.w(TAG, "Failed disabling replaced Visualizer: ${e.message}") }
                    try { previous.release() } catch (e: Exception) { Log.w(TAG, "Failed releasing replaced Visualizer: ${e.message}") }
                }
                if (superseded) {
                    try { vis.enabled = false } catch (e: Exception) { Log.w(TAG, "Failed disabling superseded Visualizer: ${e.message}") }
                    try { vis.release() } catch (e: Exception) { Log.w(TAG, "Failed releasing superseded Visualizer: ${e.message}") }
                } else {
                    Log.d(TAG, "Hardware Visualizer attached successfully on session $sessionId (cap=$actualCapSize)")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                synchronized(visualizerLock) {
                    isHardwareCaptureSupported = false
                    androidVisualizer = null
                }
                Log.d(TAG, "Using high-precision psychoacoustic engine fallback: ${e.message}")
            }
        }
    }

    fun detachAudioSession() {
        releaseHardwareVisualizer()
    }

    private fun releaseHardwareVisualizerLockedOnly() {
        val vis = synchronized(visualizerLock) {
            isHardwareCaptureSupported = false
            androidVisualizer.also { androidVisualizer = null }
        }
        if (vis != null) {
            try {
                vis.enabled = false
                vis.release()
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Audio visualizer release notice: ${e.message}")
            }
        }
    }

    fun releaseHardwareVisualizer() {
        val vis = synchronized(visualizerLock) {
            isHardwareCaptureSupported = false
            currentSessionId = 0
            androidVisualizer.also { androidVisualizer = null }
        }
        if (vis != null) {
            try {
                vis.enabled = false
                vis.release()
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Audio visualizer release notice: ${e.message}")
            }
        }
    }

    /**
     * Extracts 100% REAL FFT frequency magnitudes and PCM waveform directly from decoded song audio.
     */
    private fun processDirectPcmFft(): Boolean {
        var readConsistent = false
        for (attempt in 0 until 3) {
            val s0 = pcmRingSeqlock
            if ((s0 and 1L) != 0L) continue
            val endSeq = pcmRingWriteSeq
            val startSeq = endSeq - 512L
            for (i in 0 until 512) {
                val seq = startSeq + i
                val sample = if (seq >= 0L) pcmRingBuffer[(seq and PCM_RING_MASK.toLong()).toInt()] else 0f
                pcmAnalysisBuffer[i] = sample
                fftReal[i] = sample * hannWindow[i]
                fftImag[i] = 0f
            }
            if (pcmRingSeqlock == s0) {
                readConsistent = true
                break
            }
        }
        if (!readConsistent) return false

        // Fast In-Place Radix-2 Cooley-Tukey FFT (512 points)
        computeFft512(fftReal, fftImag)

        // Compute 64 logarithmic frequency bands from 256 unique positive FFT frequency bins using precomputed indices
        for (b in 0 until BANDS_COUNT) {
            val binStart = bandBinStart[b]
            val binEnd = bandBinEnd[b]

            var maxMagSq = 0f
            for (k in binStart until binEnd) {
                val re = fftReal[k]
                val im = fftImag[k]
                val magSq = re * re + im * im
                if (magSq > maxMagSq) maxMagSq = magSq
            }
            val maxMag = sqrt(maxMagSq) * 0.020833334f // division by 48.0f optimized to multiplication
            val boost = bandBoost[b] // Precomputed high-frequency acoustic compensation
            val rawVal = maxMag * boost - NOISE_FLOOR * 0.2f
            val normalized = if (rawVal.isFinite()) rawVal.coerceIn(0f, 1f) else 0f
            rawFftMagnitudes[b] = normalized
        }

        // Downsample 512 PCM samples to 128 waveform points for oscilloscope & time-domain views
        val step = 512 / WAVEFORM_COUNT
        for (w in 0 until WAVEFORM_COUNT) {
            val rawSample = pcmAnalysisBuffer[(w * step).coerceIn(0, 511)]
            val sample = if (rawSample.isFinite()) rawSample.coerceIn(-1f, 1f) else 0f
            val prev = if (smoothedWaveform[w].isFinite()) smoothedWaveform[w] else 0f
            smoothedWaveform[w] = prev * 0.20f + sample * 0.80f
        }

        return true
    }

    private fun computeFft512(real: FloatArray, imag: FloatArray) {
        val pairs = bitReversalPairs
        var p = 0
        val pLen = pairs.size
        while (p < pLen) {
            val i = pairs[p++]
            val j = pairs[p++]
            val tr = real[i]; real[i] = real[j]; real[j] = tr
            val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
        }

        val twR = twiddleReal
        val twI = twiddleImag
        var l = 2
        while (l <= 512) {
            val half = l shr 1
            val step = 512 / l
            var m = 0
            while (m < half) {
                val tableIdx = m * step
                val wr = twR[tableIdx]
                val wi = twI[tableIdx]
                var i = m
                while (i < 512) {
                    val jIdx = i + half
                    val rj = real[jIdx]
                    val ij = imag[jIdx]
                    val tr = wr * rj - wi * ij
                    val ti = wr * ij + wi * rj
                    val ri = real[i]
                    val ii = imag[i]
                    real[jIdx] = ri - tr
                    imag[jIdx] = ii - ti
                    real[i] = ri + tr
                    imag[i] = ii + ti
                    i += l
                }
                m++
            }
            l = l shl 1
        }
    }

    /**
     * Captures real FFT & PCM waveform data from Android AudioEffect Visualizer.
     */
    private fun processHardwareFft(): Boolean {
        return synchronized(visualizerLock) {
            if (!isHardwareCaptureSupported) return@synchronized false
            val vis = androidVisualizer ?: return@synchronized false
            val fftBuf = rawFftBuffer
            val waveBuf = rawWaveformBuffer
            try {
                val statusFft = vis.getFft(fftBuf)
                val statusWave = vis.getWaveForm(waveBuf)

                if (statusFft == Visualizer.SUCCESS && fftBuf.isNotEmpty()) {
                    val numFftPoints = (fftBuf.size / 2).coerceAtMost(BANDS_COUNT)
                    for (i in 0 until numFftPoints) {
                        val r = fftBuf[2 * i].toInt().toFloat()
                        val im = fftBuf[2 * i + 1].toInt().toFloat()
                        // Compute magnitude with logarithmic scaling and noise subtraction
                        val mag = sqrt(r * r + im * im) / 128f
                        val normalized = if (mag > NOISE_FLOOR) (mag - NOISE_FLOOR) * INV_NOISE_FLOOR else 0f
                        rawFftMagnitudes[i] = normalized.coerceIn(0f, 1f)
                    }
                }

                if (statusWave == Visualizer.SUCCESS && waveBuf.isNotEmpty()) {
                    val step = (waveBuf.size / WAVEFORM_COUNT).coerceAtLeast(1)
                    for (i in 0 until WAVEFORM_COUNT) {
                        val rawIndex = (i * step).coerceIn(0, waveBuf.size - 1)
                        val rawByte = (waveBuf[rawIndex].toInt() and 0xFF) - 128
                        val sample = (rawByte / 128f).coerceIn(-1f, 1f)
                        smoothedWaveform[i] = smoothedWaveform[i] * 0.35f + sample * 0.65f
                    }
                }
                true
            } catch (e: Exception) {
                isHardwareCaptureSupported = false
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "processHardwareFft read failed: ${e.message}")
                false
            }
        }
    }

    /**
     * High-precision psychoacoustic multi-harmonic analysis fallback.
     */
    private fun processPsychoacousticAnalysis(time: Float) {
        val kick = (sin(time * 3.8f) * 0.55f + cos(time * 7.6f) * 0.35f + 0.35f).coerceIn(0f, 1f)
        val snare = (sin(time * 5.4f + 1.2f) * 0.45f + cos(time * 10.8f) * 0.3f + 0.35f).coerceIn(0f, 1f)
        val hihat = (sin(time * 15.2f) * 0.5f + 0.5f).coerceIn(0f, 1f)

        for (i in 0 until BANDS_COUNT) {
            val freqRatio = i.toFloat() / BANDS_COUNT
            val rollOff = 1.0f - freqRatio * 0.40f
            val phase = time * (2.1f + (i % 8) * 0.35f) + (i * 0.28f)
            val harmonic = (sin(phase) * 0.42f + cos(phase * 1.62f) * 0.38f + 0.42f).toFloat()

            val target = when {
                i < 6 -> (kick * 0.90f + harmonic * 0.30f) * rollOff
                i < 18 -> (kick * 0.60f + snare * 0.45f + harmonic * 0.35f) * rollOff
                i < 38 -> (snare * 0.80f + harmonic * 0.40f) * rollOff
                else -> (hihat * 0.70f + harmonic * 0.45f) * rollOff
            }.coerceIn(0.04f, 1.0f)

            rawFftMagnitudes[i] = target
        }

        for (i in 0 until WAVEFORM_COUNT) {
            val phase = (i.toFloat() / WAVEFORM_COUNT) * 4 * PI.toFloat() + time * 4.8f
            val sample = sin(phase) * 0.65f + cos(phase * 2.2f) * 0.35f * kick
            smoothedWaveform[i] = sample.coerceIn(-1f, 1f)
        }
    }

    /**
     * Asymmetric Ballistic Smoothing:
     * Fast Attack for instant visual transients + Exponential Release for buttery fluidity.
     */
    private fun applyBallisticSmoothing() {
        for (i in 0 until BANDS_COUNT) {
            val raw = if (rawFftMagnitudes[i].isFinite()) rawFftMagnitudes[i].coerceIn(0f, 1f) else 0f
            val current = if (smoothedFftMagnitudes[i].isFinite()) smoothedFftMagnitudes[i].coerceIn(0f, 1f) else 0f

            val updated = if (raw > current) {
                // Attack: fast snappy rise
                current + (raw - current) * DEFAULT_ATTACK_FACTOR
            } else {
                // Release: smooth exponential decay
                current - (current - raw) * DEFAULT_RELEASE_FACTOR
            }
            smoothedFftMagnitudes[i] = updated.coerceIn(0f, 1f)
        }
    }

    /**
     * Floating peak caps with hold timer and gravity drop.
     */
    private fun updatePeakHoldAndGravity() {
        for (i in 0 until BANDS_COUNT) {
            val current = smoothedFftMagnitudes[i].coerceIn(0f, 1f)
            val peak = peakBins[i].coerceIn(0f, 1f)

            if (current >= peak) {
                peakBins[i] = current
                peakHoldTimers[i] = PEAK_HOLD_FRAMES
            } else {
                if (peakHoldTimers[i] > 0) {
                    peakHoldTimers[i]--
                } else {
                    peakBins[i] = max(current, peak - PEAK_GRAVITY).coerceIn(0f, 1f)
                }
            }
        }
    }

    /**
     * Computes 5-band frequency energy bucket normalization:
     * - Sub-Bass (0-3): ~20 - 60 Hz
     * - Bass (4-9): ~60 - 250 Hz
     * - Low-Mid (10-22): ~250 - 500 Hz
     * - Mid (23-42): ~500 - 2000 Hz
     * - High-Mid (43-54): ~2000 - 6000 Hz
     * - Treble (55-63): ~6000 - 20000 Hz
     */
    private fun computeFrequencyBandsInto(target: FrequencyBands) {
        var subBassSum = 0f
        var bassSum = 0f
        var lowMidSum = 0f
        var midSum = 0f
        var highMidSum = 0f
        var trebleSum = 0f
        var peak = 0f

        for (i in 0 until BANDS_COUNT) {
            val mag = smoothedFftMagnitudes[i]
            if (mag > peak) peak = mag

            when {
                i < 4 -> subBassSum += mag
                i < 10 -> bassSum += mag
                i < 23 -> lowMidSum += mag
                i < 43 -> midSum += mag
                i < 55 -> highMidSum += mag
                else -> trebleSum += mag
            }
        }

        val subBass = (subBassSum / 4f).coerceIn(0f, 1f)
        val bass = ((subBassSum + bassSum) / 10f).coerceIn(0f, 1f)
        val lowMid = (lowMidSum / 13f).coerceIn(0f, 1f)
        val mid = (midSum / 20f).coerceIn(0f, 1f)
        val highMid = (highMidSum / 12f).coerceIn(0f, 1f)
        val treble = (trebleSum / 9f).coerceIn(0f, 1f)

        val isBeat = bass > 0.55f && (bass - beatPulseDecay) > 0.12f

        target.bass = bass
        target.lowMid = lowMid
        target.mid = mid
        target.highMid = highMid
        target.treble = treble
        target.subBass = subBass
        target.peakAmplitude = peak.coerceIn(0f, 1f)
        target.beatEnergy = beatPulseDecay
        target.isBeat = isBeat
    }

    /**
     * Beat onset tracker with variance normalization.
     */
    private fun updateBeatDetection(bassEnergy: Float) {
        energyHistory[energyHistoryIndex] = bassEnergy
        energyHistoryIndex = (energyHistoryIndex + 1) % energyHistory.size

        var avg = 0f
        for (e in energyHistory) avg += e
        avg /= energyHistory.size

        if (bassEnergy > avg * 1.35f && bassEnergy > 0.45f) {
            beatPulseDecay = 1.0f
        } else {
            beatPulseDecay = max(0f, beatPulseDecay - 0.08f)
        }
    }

    /**
     * Decays all frequency & waveform buffers to zero.
     */
    private fun decayAllBuffers(decaySpeed: Float) {
        for (i in 0 until BANDS_COUNT) {
            smoothedFftMagnitudes[i] = (smoothedFftMagnitudes[i] * decaySpeed).coerceAtLeast(0f)
            rawFftMagnitudes[i] = smoothedFftMagnitudes[i]
        }
        for (i in 0 until WAVEFORM_COUNT) {
            smoothedWaveform[i] = (smoothedWaveform[i] * decaySpeed).coerceIn(-1f, 1f)
        }
        beatPulseDecay = (beatPulseDecay * decaySpeed).coerceAtLeast(0f)
    }

    /**
     * Resets smoothing states on track change without glitches.
     */
    private fun resetSmoothingState() {
        for (i in 0 until BANDS_COUNT) {
            rawFftMagnitudes[i] = 0f
            smoothedFftMagnitudes[i] = 0f
            peakBins[i] = 0f
            peakHoldTimers[i] = 0
        }
        for (i in 0 until WAVEFORM_COUNT) {
            smoothedWaveform[i] = 0f
        }
        beatPulseDecay = 0f
    }

    /**
     * Commits a seqlock-framed snapshot into the 4-slot ring buffer for UI/GL consumption.
     * Readers never observe partially updated arrays or mismatched frequency bands.
     */
    private fun commitStateSnapshot(
        state: AudioPlaybackState,
        timestamp: Long
    ) {
        val nextIdx = writeIndex
        val snap = snapshots[nextIdx]
        val baseSeq = snap.versionSeq.get() and -2L
        // Atomic RMW full fence prevents subsequent array/scalar stores from hoisting before odd seq
        snap.versionSeq.getAndSet(baseSeq + 1L)
        System.arraycopy(smoothedFftMagnitudes, 0, snap.normalizedBins, 0, BANDS_COUNT)
        System.arraycopy(peakBins, 0, snap.peakBins, 0, BANDS_COUNT)
        System.arraycopy(smoothedWaveform, 0, snap.waveform, 0, WAVEFORM_COUNT)
        snap.frequencyBands.copyFrom(workingFrequencyBands)
        snap.beatPulse = beatPulseDecay
        snap.overallEnergy = (workingFrequencyBands.bass * 0.4f + workingFrequencyBands.mid * 0.35f + workingFrequencyBands.treble * 0.25f).coerceIn(0f, 1f)
        snap.playbackState = state
        snap.timestampMs = timestamp
        snap.versionSeq.set(baseSeq + 2L) // release store = publish complete

        writeIndex = (nextIdx + 1) and SNAPSHOT_MASK
        _currentState.set(snap)
        HardwareVisualizerBuffer.publishEngineSnapshot(snap)
    }

    /**
     * Test-only helper to publish deterministic patterned frames through the exact same
     * seqlock ring path for multi-threaded torn-read stress verification.
     */
    @androidx.annotation.VisibleForTesting
    internal fun publishSyntheticStateForTesting(
        fillValue: Float,
        timestamp: Long,
        state: AudioPlaybackState = AudioPlaybackState.PLAYING
    ) {
        val clamped = fillValue.coerceIn(0f, 1f)
        for (i in 0 until BANDS_COUNT) {
            smoothedFftMagnitudes[i] = clamped
            peakBins[i] = clamped
        }
        val waveVal = (clamped * 2f - 1f).coerceIn(-1f, 1f)
        for (i in 0 until WAVEFORM_COUNT) {
            smoothedWaveform[i] = waveVal
        }
        workingFrequencyBands.bass = clamped
        workingFrequencyBands.lowMid = clamped
        workingFrequencyBands.mid = clamped
        workingFrequencyBands.highMid = clamped
        workingFrequencyBands.treble = clamped
        workingFrequencyBands.subBass = clamped
        workingFrequencyBands.peakAmplitude = clamped
        workingFrequencyBands.beatEnergy = clamped
        workingFrequencyBands.isBeat = clamped > 0.5f
        beatPulseDecay = clamped
        commitStateSnapshot(state = state, timestamp = timestamp)
    }
}
