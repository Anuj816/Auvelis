package com.anuj.obsidian.util

import com.anuj.obsidian.data.model.DownloadedTrack

/**
 * Apple Music-style quality tier derived from a track's stored technical metadata.
 * Pure and allocation-light so it can run per composition.
 */
data class TrackQualityTier(
    val label: String,
    val isLossless: Boolean,
    val isHiRes: Boolean
)

object TrackQualityClassifier {
    private val LosslessFormats = setOf(
        "FLAC", "ALAC", "WAV", "WAVE", "AIFF", "AIF", "APE", "WV", "TTA", "PCM", "DSD", "DSF", "DFF"
    )
    private val NumberRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val BitDepthRegex = Regex("""(\d+)""")

    fun classify(track: DownloadedTrack): TrackQualityTier = classify(
        format = track.format,
        sampleRate = track.sampleRate,
        bitDepth = track.bitDepth,
        bitrateKbps = track.bitrateKbps
    )

    fun classify(
        format: String,
        sampleRate: String,
        bitDepth: String,
        bitrateKbps: Int
    ): TrackQualityTier {
        val normalizedFormat = format.trim().uppercase()
        val depth = BitDepthRegex.find(bitDepth)?.groupValues?.get(1)?.toIntOrNull()
        val rateHz = parseSampleRateHz(sampleRate)
        // MP4 containers carry both ALAC and AAC; use the stored bitrate to tell them apart.
        val isMp4Family = normalizedFormat == "M4A" || normalizedFormat == "MP4" || normalizedFormat == "AAC"
        val isLossless = when {
            normalizedFormat in LosslessFormats -> true
            isMp4Family -> bitrateKbps >= 600 || (bitrateKbps >= 500 && (depth ?: 0) >= 16)
            else -> false
        }
        if (!isLossless) {
            val codec = normalizedFormat.ifBlank { "AUDIO" }
            return TrackQualityTier(
                label = if (bitrateKbps > 0) "$codec $bitrateKbps" else codec,
                isLossless = false,
                isHiRes = false
            )
        }
        val isHiRes = rateHz != null && rateHz > 48_000
        return TrackQualityTier(
            label = if (isHiRes) "Hi-Res Lossless" else "Lossless",
            isLossless = true,
            isHiRes = isHiRes
        )
    }

    fun parseSampleRateHz(text: String): Int? {
        val normalized = text.trim().lowercase()
        if (normalized.isEmpty()) return null
        val number = NumberRegex.find(normalized)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        return when {
            normalized.contains("mhz") -> (number * 1_000_000).toInt()
            normalized.contains("khz") -> (number * 1_000).toInt()
            else -> number.toInt()
        }
    }
}
