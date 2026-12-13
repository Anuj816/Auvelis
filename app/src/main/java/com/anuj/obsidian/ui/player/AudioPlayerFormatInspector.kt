package com.anuj.obsidian.ui.player

import android.content.Context
import android.media.AudioFormat
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.util.formatFixed
import java.io.File

/**
 * Resolves verified codec, sample rate, bitrate, and bit-depth telemetry from ExoPlayer's
 * active audio [Format] off the main thread and notifies [UsbDacOutputManager].
 * Extracted from AudioPlayerManager to keep playback orchestration lean.
 */
internal object AudioPlayerFormatInspector {

    fun inspectAndNotifyDac(
        context: Context,
        track: DownloadedTrack,
        sampleMime: String,
        sampleRateHz: Int,
        rawBitrate: Int,
        pcmEncoding: Int,
        formatChannelCount: Int,
        playerDurationMs: Long
    ): DownloadedTrack? {
        val realSampleRate = if (sampleRateHz > 0) {
            if (sampleRateHz >= 1000) "${formatFixed(sampleRateHz / 1000.0, 1)} kHz"
            else "$sampleRateHz Hz"
        } else track.sampleRate

        val localFile = if (track.localFilePath.isNotBlank() && !track.localFilePath.startsWith("http")) {
            File(track.localFilePath)
        } else null
        val fileSizeBytes = if (localFile != null && localFile.exists() && localFile.length() > 0) {
            localFile.length()
        } else if (track.fileSizeMb > 0f) {
            (track.fileSizeMb * 1024f * 1024f).toLong()
        } else 0L

        val durationSec = if (track.durationSeconds > 0) track.durationSeconds else (playerDurationMs / 1000).toInt()

        val realBitrateKbps = if (fileSizeBytes > 0 && durationSec > 0) {
            ((fileSizeBytes * 8L) / durationSec / 1000L).toInt()
        } else if (rawBitrate > 0) {
            rawBitrate / 1000
        } else if (sampleRateHz > 0 && pcmEncoding != Format.NO_VALUE) {
            val bits = when (pcmEncoding) {
                C.ENCODING_PCM_16BIT -> 16
                C.ENCODING_PCM_24BIT -> 24
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }
            val channels = if (formatChannelCount > 0) formatChannelCount else 2
            (sampleRateHz.toLong() * bits * channels / 1000L).toInt()
        } else track.bitrateKbps

        val mimeSuggestsKnownNonAlac = sampleMime.contains("flac", ignoreCase = true) ||
            sampleMime.contains("opus", ignoreCase = true) ||
            sampleMime.contains("vorbis", ignoreCase = true) ||
            sampleMime.contains("ogg", ignoreCase = true) ||
            sampleMime.contains("mpeg", ignoreCase = true) ||
            sampleMime.contains("mp3", ignoreCase = true)
        val mimeIsDecodedPcm = sampleMime.contains("raw", ignoreCase = true) || sampleMime.contains("wav", ignoreCase = true)
        val inspectedAlac = if (!mimeSuggestsKnownNonAlac &&
            !AlacAudioDecoder.isDefinitelyNonAlacFormat(track.format) &&
            track.localFilePath.isNotBlank() &&
            !track.localFilePath.startsWith("http", ignoreCase = true)
        ) {
            (AlacAudioDecoder.inspectAlacFile(context, track.localFilePath) as? com.anuj.obsidian.util.AlacInspectResult.Alac)?.info
        } else null

        val isAlacTrack = when {
            sampleMime.contains("alac", ignoreCase = true) -> true
            inspectedAlac != null -> true
            mimeSuggestsKnownNonAlac || AlacAudioDecoder.isDefinitelyNonAlacFormat(track.format) -> false
            track.format.equals("ALAC", true) && mimeIsDecodedPcm -> true
            else -> false
        }

        val realFormat = when {
            isAlacTrack -> "ALAC"
            sampleMime.contains("flac", ignoreCase = true) -> "FLAC"
            mimeIsDecodedPcm -> "WAV"
            sampleMime.contains("opus", ignoreCase = true) -> "OPUS"
            sampleMime.contains("vorbis", ignoreCase = true) || sampleMime.contains("ogg", ignoreCase = true) -> "OGG"
            sampleMime.contains("mpeg", ignoreCase = true) || sampleMime.contains("mp3", ignoreCase = true) -> "MP3"
            sampleMime.contains("mp4a", ignoreCase = true) || sampleMime.contains("aac", ignoreCase = true) -> "M4A"
            track.format.isNotBlank() && !track.format.equals("UNKNOWN", true) -> track.format
            else -> "MP3"
        }

        val isLossless = realFormat.equals("FLAC", true) || realFormat.equals("ALAC", true) || realFormat.equals("WAV", true)
        val realBitDepth = if (isLossless) {
            when {
                inspectedAlac != null -> "${inspectedAlac.config.bitDepth}-bit"
                pcmEncoding == C.ENCODING_PCM_16BIT -> "16-bit"
                pcmEncoding == C.ENCODING_PCM_24BIT -> "24-bit"
                pcmEncoding == C.ENCODING_PCM_32BIT -> "32-bit"
                pcmEncoding == C.ENCODING_PCM_FLOAT -> "32-bit Float"
                else -> track.bitDepth.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) } ?: "16-bit"
            }
        } else {
            "" // Lossy compressed formats have no bit depth
        }

        val androidEncoding = when (pcmEncoding) {
            C.ENCODING_PCM_24BIT ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AudioFormat.ENCODING_PCM_24BIT_PACKED else AudioFormat.ENCODING_PCM_FLOAT
            C.ENCODING_PCM_32BIT ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AudioFormat.ENCODING_PCM_32BIT else AudioFormat.ENCODING_PCM_FLOAT
            C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
        UsbDacOutputManager.onPlaybackFormatChanged(
            sampleRateHz = if (sampleRateHz > 0) sampleRateHz else 44100,
            pcmEncoding = androidEncoding,
            sampleRateLabel = realSampleRate,
            bitDepthLabel = realBitDepth.ifBlank { "16-bit" }
        )

        return if (track.sampleRate != realSampleRate ||
            track.bitrateKbps != realBitrateKbps ||
            track.bitDepth != realBitDepth ||
            track.format != realFormat
        ) {
            track.copy(
                sampleRate = realSampleRate,
                bitrateKbps = realBitrateKbps,
                bitDepth = realBitDepth,
                format = realFormat
            )
        } else null
    }
}
