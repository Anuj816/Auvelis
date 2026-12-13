package com.anuj.obsidian.ui.visualizer

/**
 * Standard playback states observed by the audio analysis and visualization pipeline.
 */
enum class AudioPlaybackState {
    PLAYING,
    PAUSED,
    STOPPED,
    BUFFERING,
    TRACK_CHANGED,
    ERROR
}

/**
 * Normalized 5-band frequency energy representation (0.0 .. 1.0).
 * Derived from FFT frequency analysis:
 * - Sub-Bass / Bass: ~20 Hz - 250 Hz
 * - Low-Mid: ~250 Hz - 500 Hz
 * - Mid: ~500 Hz - 2000 Hz
 * - High-Mid: ~2000 Hz - 6000 Hz
 * - Treble: ~6000 Hz - 20000 Hz
 */
data class FrequencyBands(
    var bass: Float = 0f,
    var lowMid: Float = 0f,
    var mid: Float = 0f,
    var highMid: Float = 0f,
    var treble: Float = 0f,
    var subBass: Float = 0f,
    var peakAmplitude: Float = 0f,
    var beatEnergy: Float = 0f,
    var isBeat: Boolean = false
) {
    fun copyFrom(other: FrequencyBands) {
        bass = other.bass
        lowMid = other.lowMid
        mid = other.mid
        highMid = other.highMid
        treble = other.treble
        subBass = other.subBass
        peakAmplitude = other.peakAmplitude
        beatEnergy = other.beatEnergy
        isBeat = other.isBeat
    }
}

/**
 * Seqlock-protected snapshot of real-time visualization state consumed by UI renderers.
 * Pre-allocated primitive arrays guarantee zero GC stutter on UI/GL threads when read into
 * a renderer-owned scratch instance via [AudioAnalysisEngine.readVisualizationStateInto].
 */
class VisualizationState(
    val normalizedBins: FloatArray, // 64 frequency bins (0.0 .. 1.0)
    val peakBins: FloatArray,       // 64 floating peak markers with gravity decay (0.0 .. 1.0)
    val waveform: FloatArray,       // 128 normalized time-domain samples (-1.0 .. 1.0)
    var frequencyBands: FrequencyBands = FrequencyBands(),
    var beatPulse: Float = 0f,
    var overallEnergy: Float = 0f,
    var playbackState: AudioPlaybackState = AudioPlaybackState.STOPPED,
    var timestampMs: Long = 0L
) {
    /** Even = consistent/published; Odd = writer mutation in progress. */
    internal val versionSeq = java.util.concurrent.atomic.AtomicLong(2L)

    val bass: Float get() = frequencyBands.bass
    val lowMid: Float get() = frequencyBands.lowMid
    val mid: Float get() = frequencyBands.mid
    val highMid: Float get() = frequencyBands.highMid
    val treble: Float get() = frequencyBands.treble
    val peakAmplitude: Float get() = frequencyBands.peakAmplitude
    val isBeat: Boolean get() = frequencyBands.isBeat

    fun copyFrom(other: VisualizationState) {
        val binsLen = minOf(normalizedBins.size, other.normalizedBins.size)
        if (binsLen > 0) {
            System.arraycopy(other.normalizedBins, 0, normalizedBins, 0, binsLen)
        }
        val peakLen = minOf(peakBins.size, other.peakBins.size)
        if (peakLen > 0) {
            System.arraycopy(other.peakBins, 0, peakBins, 0, peakLen)
        }
        val waveLen = minOf(waveform.size, other.waveform.size)
        if (waveLen > 0) {
            System.arraycopy(other.waveform, 0, waveform, 0, waveLen)
        }
        frequencyBands.copyFrom(other.frequencyBands)
        beatPulse = other.beatPulse
        overallEnergy = other.overallEnergy
        playbackState = other.playbackState
        timestampMs = other.timestampMs
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VisualizationState) return false
        return timestampMs == other.timestampMs && playbackState == other.playbackState
    }

    override fun hashCode(): Int {
        var result = timestampMs.hashCode()
        result = 31 * result + playbackState.hashCode()
        return result
    }

    companion object {
        fun createScratch(): VisualizationState = VisualizationState(
            normalizedBins = FloatArray(AudioAnalysisEngine.BANDS_COUNT),
            peakBins = FloatArray(AudioAnalysisEngine.BANDS_COUNT),
            waveform = FloatArray(AudioAnalysisEngine.WAVEFORM_COUNT)
        )
    }
}
