package com.anuj.obsidian.ui.player

import android.content.Context
import androidx.media3.common.PlaybackException
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.AlacAudioDecoder

/**
 * Classifies Media3 [PlaybackException] events and provides deterministic recovery decisions
 * for ALAC software fallback, AudioTrack `-6 DEAD_OBJECT` recreation, HTTP 404 stream recovery,
 * exponential network retry backoff, and user-facing diagnostics.
 */
object PlayerErrorRecoveryCoordinator {

    const val MAX_AUDIO_TRACK_RECOVERIES = 2
    const val MAX_NETWORK_RETRIES = 3
    const val MAX_CONSECUTIVE_TRACK_FAILURES = 2

    fun isPotentialAlacTrack(context: Context, track: DownloadedTrack?): Boolean {
        if (track == null) return false
        return track.format.equals("ALAC", ignoreCase = true) ||
            track.localFilePath.contains(".alac", ignoreCase = true) ||
            track.localFilePath.contains(".m4a", ignoreCase = true) ||
            track.localFilePath.contains(".caf", ignoreCase = true) ||
            AlacAudioDecoder.isAlacFile(context, track.localFilePath)
    }

    fun isAudioTrackWriteFailure(error: PlaybackException): Boolean {
        return error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED ||
            error.message?.contains("-6") == true ||
            error.cause?.message?.contains("-6") == true ||
            error.message?.contains("DEAD_OBJECT", ignoreCase = true) == true
    }

    fun isHttp404Error(error: PlaybackException): Boolean {
        return error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.message?.contains("404") == true ||
            error.cause?.message?.contains("404") == true
    }

    fun isRecoverableStreamSourceError(error: PlaybackException): Boolean {
        if (isHttp404Error(error)) return true
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        ) {
            return true
        }
        val msg = "${error.message.orEmpty()} ${error.cause?.message.orEmpty()}"
        return msg.contains("403") || msg.contains("410") || msg.contains("416") || msg.contains("429")
    }

    fun isTransientNetworkError(error: PlaybackException): Boolean {
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    }

    fun computeRetryBackoffMs(retryAttempt: Int): Long {
        return 2000L * retryAttempt.coerceIn(1, 5)
    }

    fun toUserFriendlyMessage(error: PlaybackException): String {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Stream rejected by server (HTTP 403/404)"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Unsupported audio stream format"
            else ->
                "Playback error (${error.errorCodeName})"
        }
    }
}
