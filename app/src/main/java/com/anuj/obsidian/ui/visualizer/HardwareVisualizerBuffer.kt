package com.anuj.obsidian.ui.visualizer

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Seqlock-protected snapshot consumed by Compose DrawScope / GL renderers.
 * Readers should pass a reusable scratch instance to [HardwareVisualizerBuffer.readSnapshotInto]
 * for zero-allocation, torn-free frame reads.
 */
class VisualizerSnapshot(
    val fftMagnitudes: FloatArray, // 64 frequency bands (0.0 .. 1.0)
    val waveform: FloatArray,      // 128 normalized time-domain samples (-1.0 .. 1.0)
    var bassEnergy: Float = 0f,
    var midEnergy: Float = 0f,
    var trebleEnergy: Float = 0f,
    var peakAmplitude: Float = 0f,
    var beatPulse: Float = 0f,
    var timestampMs: Long = 0L
) {
    /** Even = consistent/published; Odd = writer mutation in progress. */
    internal val versionSeq = AtomicLong(2L)

    fun copyFrom(other: VisualizerSnapshot) {
        val fftLen = minOf(fftMagnitudes.size, other.fftMagnitudes.size)
        if (fftLen > 0) {
            System.arraycopy(other.fftMagnitudes, 0, fftMagnitudes, 0, fftLen)
        }
        val waveLen = minOf(waveform.size, other.waveform.size)
        if (waveLen > 0) {
            System.arraycopy(other.waveform, 0, waveform, 0, waveLen)
        }
        bassEnergy = other.bassEnergy
        midEnergy = other.midEnergy
        trebleEnergy = other.trebleEnergy
        peakAmplitude = other.peakAmplitude
        beatPulse = other.beatPulse
        timestampMs = other.timestampMs
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VisualizerSnapshot) return false
        return timestampMs == other.timestampMs
    }

    override fun hashCode(): Int = timestampMs.hashCode()

    companion object {
        fun createScratch(): VisualizerSnapshot = VisualizerSnapshot(
            fftMagnitudes = FloatArray(AudioAnalysisEngine.BANDS_COUNT),
            waveform = FloatArray(AudioAnalysisEngine.WAVEFORM_COUNT)
        )
    }
}

/**
 * Hardware-Accelerated Audio Visualization Buffer Engine.
 * Serves as the primary bridge between the Audio Analysis Layer and Visualizer Renderers.
 *
 * Architecture:
 * 1. Delegates all real-time FFT, 5-band frequency normalization, attack/release smoothing, and peak tracking to AudioAnalysisEngine.
 * 2. Uses a 4-slot seqlock-protected ring buffer with zero-allocation reader staging so UI/GL
 *    threads never observe torn arrays or block the audio thread.
 * 3. Observes playback state changes cleanly without interfering with playback controller or queue decisions.
 */
object HardwareVisualizerBuffer {
    private const val TAG = "HardwareVisBuffer"
    private const val BANDS_COUNT = 64
    private const val WAVEFORM_COUNT = 128
    // 8 slots instead of 4: the writer reuses a slot much later, so a slow reader is far less
    // likely to overlap an in-progress publish and fall back to its previous frame.
    private const val RING_SLOTS = 8
    private const val RING_MASK = RING_SLOTS - 1

    // Pre-allocated 4-slot ring buffer for lock-free, seqlock-verified bridging
    private val snapshots = Array(RING_SLOTS) {
        VisualizerSnapshot(FloatArray(BANDS_COUNT), FloatArray(WAVEFORM_COUNT))
    }
    @Volatile private var writeIndex = 1
    private val _snapshot = AtomicReference(snapshots[0])

    // Per-reader-thread staging holder (~768 bytes) with private volatile fence for JMM-strict seqlock reads
    private class ReaderStageHolder {
        val snapshot: VisualizerSnapshot = VisualizerSnapshot.createScratch()
        @Volatile
        var readFence: Int = 0
    }

    private val readerStage = object : ThreadLocal<ReaderStageHolder>() {
        override fun initialValue(): ReaderStageHolder = ReaderStageHolder()
    }

    /**
     * Zero-allocation, lock-free, torn-free read into caller-owned [dest].
     * Returns true when a consistent frame was copied into [dest]; if all retry attempts
     * observe concurrent mutation, [dest] is left completely intact with its previous valid frame.
     */
    fun readSnapshotInto(dest: VisualizerSnapshot): Boolean {
        val holder = readerStage.get() ?: ReaderStageHolder()
        val stage = holder.snapshot
        repeat(16) {
            val src = _snapshot.get()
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
     * Returns a seqlock-validated, torn-free copy for ad-hoc/legacy callers.
     * Per-frame renderers should prefer [readSnapshotInto] with a pre-allocated scratch instance.
     */
    val currentSnapshot: VisualizerSnapshot
        get() = getSnapshot()

    fun getSnapshot(): VisualizerSnapshot {
        val out = VisualizerSnapshot.createScratch()
        readSnapshotInto(out)
        return out
    }

    /**
     * Called directly on Dispatchers.Default by AudioAnalysisEngine when a frame is computed.
     * Uses wait-free seqlock framing so readers never observe partially written arrays or scalars.
     */
    fun publishEngineSnapshot(engineState: VisualizationState) {
        val nextIdx = writeIndex
        val snap = snapshots[nextIdx]
        val baseSeq = snap.versionSeq.get() and -2L
        // Atomic RMW full fence prevents subsequent array/scalar stores from hoisting before odd seq
        snap.versionSeq.getAndSet(baseSeq + 1L)
        val binsLen = minOf(engineState.normalizedBins.size, BANDS_COUNT)
        if (binsLen > 0) {
            System.arraycopy(engineState.normalizedBins, 0, snap.fftMagnitudes, 0, binsLen)
        }
        val waveLen = minOf(engineState.waveform.size, WAVEFORM_COUNT)
        if (waveLen > 0) {
            System.arraycopy(engineState.waveform, 0, snap.waveform, 0, waveLen)
        }
        snap.bassEnergy = engineState.bass
        snap.midEnergy = engineState.mid
        snap.trebleEnergy = engineState.treble
        snap.peakAmplitude = engineState.peakAmplitude
        snap.beatPulse = engineState.beatPulse
        snap.timestampMs = engineState.timestampMs
        snap.versionSeq.set(baseSeq + 2L) // release store = publish complete
        writeIndex = (nextIdx + 1) and RING_MASK
        _snapshot.set(snap)
    }

    // Lock-free Media3 float PCM buffer for native projectM (preferred over waveform fallback)
    private class PcmChunk(
        val data: FloatArray = FloatArray(1024),
        @Volatile var count: Int = 0,
        @Volatile var channels: Int = 2,
        @Volatile var timestampMs: Long = 0L,
        @Volatile var frameSeq: Long = 0L,
        @Volatile var seq: Long = 0L
    )
    private val pcmChunks = Array(4) { PcmChunk() }
    @Volatile private var pcmWriteIdx = 1
    private val pcmSeqCounter = AtomicLong(0L)
    private val _latestPcmChunk = AtomicReference(pcmChunks[0])
    @Volatile private var lastConsumedPcmSeq = 0L

    private val activeRawPcmConsumers = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    var hasActiveRawPcmConsumer: Boolean = false
        private set

    fun acquireRawPcmConsumer() {
        hasActiveRawPcmConsumer = activeRawPcmConsumers.incrementAndGet() > 0
    }

    fun releaseRawPcmConsumer() {
        val remaining = activeRawPcmConsumers.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        hasActiveRawPcmConsumer = remaining > 0
    }

    /**
     * Wait-free planar DSP float PCM publisher: writes directly from DSP block arrays [left]/[right]
     * without requiring an intermediate interleaved staging copy in the audio processor.
     */
    fun publishPlanarFloatPcm(left: FloatArray, right: FloatArray?, offset: Int, frameCount: Int) {
        if (frameCount <= 0 || offset < 0 || offset >= left.size) return
        val availFrames = minOf(frameCount, left.size - offset)
        val rightChannel = right?.takeIf { offset + availFrames <= it.size }
        val hasStereo = rightChannel != null
        val channels = if (hasStereo) 2 else 1
        val nextIdx = pcmWriteIdx
        val chunk = pcmChunks[nextIdx]
        val out = chunk.data
        val maxFrames = if (hasStereo) minOf(availFrames, out.size ushr 1) else minOf(availFrames, out.size)
        if (maxFrames <= 0) return

        val baseSeq = chunk.seq and -2L
        chunk.seq = baseSeq + 1L // odd = write in progress
        var dst = 0
        if (rightChannel != null) {
            var i = offset
            val end = offset + maxFrames
            while (i < end) {
                val l = left[i]
                val r = rightChannel[i]
                out[dst++] = if (l.isFinite()) l.coerceIn(-1.0f, 1.0f) else 0.0f
                out[dst++] = if (r.isFinite()) r.coerceIn(-1.0f, 1.0f) else 0.0f
                i++
            }
        } else {
            var i = offset
            val end = offset + maxFrames
            while (i < end) {
                val l = left[i]
                out[dst++] = if (l.isFinite()) l.coerceIn(-1.0f, 1.0f) else 0.0f
                i++
            }
        }
        chunk.count = dst
        chunk.channels = channels
        chunk.timestampMs = System.currentTimeMillis()
        chunk.frameSeq = pcmSeqCounter.incrementAndGet()
        chunk.seq = baseSeq + 2L // even = publish complete
        pcmWriteIdx = (nextIdx + 1) and 3
        _latestPcmChunk.set(chunk)
    }

    fun publishFloatPcm(samples: FloatArray, count: Int, channels: Int) {
        if (count <= 0 || samples.isEmpty()) return
        val nextIdx = pcmWriteIdx
        val chunk = pcmChunks[nextIdx]
        val baseSeq = chunk.seq and -2L
        chunk.seq = baseSeq + 1L // odd = write in progress
        val copyLen = minOf(count, minOf(samples.size, chunk.data.size))
        val out = chunk.data
        for (i in 0 until copyLen) {
            val s = samples[i]
            out[i] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0.0f
        }
        chunk.count = copyLen
        chunk.channels = channels.coerceIn(1, 2)
        chunk.timestampMs = System.currentTimeMillis()
        chunk.frameSeq = pcmSeqCounter.incrementAndGet()
        chunk.seq = baseSeq + 2L // even = publish complete
        pcmWriteIdx = (nextIdx + 1) and 3
        _latestPcmChunk.set(chunk)
    }

    /**
     * Copies the latest Media3 float PCM frame into [outBuffer] if a fresh frame was published.
     * Uses even/odd seqlock validation to guarantee torn-free cross-thread copies.
     * Packs `(sampleCount shl 8) or channels` into a primitive Int to avoid Pair allocations at 60fps.
     */
    fun consumeFloatPcmPacked(outBuffer: FloatArray): Int {
        val now = System.currentTimeMillis()
        repeat(4) {
            val chunk = _latestPcmChunk.get()
            val s0 = chunk.seq
            if ((s0 and 1L) != 0L || s0 == 0L) return@repeat
            val cCount = chunk.count
            val cChannels = chunk.channels
            val cTime = chunk.timestampMs
            val cFrameSeq = chunk.frameSeq
            if (cCount <= 0 || now - cTime > 200L || cFrameSeq == 0L || cFrameSeq == lastConsumedPcmSeq) {
                return 0
            }
            val copyLen = minOf(cCount, outBuffer.size)
            System.arraycopy(chunk.data, 0, outBuffer, 0, copyLen)
            val s1 = chunk.seq
            if (s0 == s1) {
                lastConsumedPcmSeq = cFrameSeq
                return (copyLen shl 8) or (cChannels and 0xFF)
            }
        }
        return 0
    }

    fun consumeFloatPcm(outBuffer: FloatArray): Pair<Int, Int> {
        val packed = consumeFloatPcmPacked(outBuffer)
        if (packed == 0) return Pair(0, 0)
        return Pair(packed ushr 8, packed and 0xFF)
    }

    fun hasRecentFloatPcm(): Boolean {
        val chunk = _latestPcmChunk.get()
        val seq = chunk.seq
        return (seq and 1L) == 0L && chunk.frameSeq != 0L && chunk.count > 0 && (System.currentTimeMillis() - chunk.timestampMs) <= 200L
    }

    @androidx.annotation.VisibleForTesting
    internal fun getPcmFrameSequenceForTesting(): Long = pcmSeqCounter.get()

    @androidx.annotation.VisibleForTesting
    internal fun resetSnapshotForTesting() {
        val nextIdx = writeIndex
        val snap = snapshots[nextIdx]
        val baseSeq = snap.versionSeq.get() and -2L
        snap.versionSeq.getAndSet(baseSeq + 1L)
        snap.fftMagnitudes.fill(0f)
        snap.waveform.fill(0f)
        snap.bassEnergy = 0f
        snap.midEnergy = 0f
        snap.trebleEnergy = 0f
        snap.peakAmplitude = 0f
        snap.beatPulse = 0f
        snap.timestampMs = 0L
        snap.versionSeq.set(baseSeq + 2L)
        writeIndex = (nextIdx + 1) and RING_MASK
        _snapshot.set(snap)
    }

    fun attachAudioSession(sessionId: Int) {
        AudioAnalysisEngine.attachAudioSession(sessionId)
    }

    fun setPlaybackState(isPlaying: Boolean) {
        AudioAnalysisEngine.onPlaybackStateChanged(
            if (isPlaying) AudioPlaybackState.PLAYING else AudioPlaybackState.PAUSED
        )
    }

    fun onPlaybackStateChanged(state: AudioPlaybackState) {
        AudioAnalysisEngine.onPlaybackStateChanged(state)
    }

    fun detachAudioSession() {
        AudioAnalysisEngine.detachAudioSession()
    }

    fun releaseHardwareVisualizer() {
        AudioAnalysisEngine.releaseHardwareVisualizer()
    }
}
