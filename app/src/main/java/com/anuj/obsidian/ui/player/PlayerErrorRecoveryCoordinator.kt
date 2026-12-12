package com.anuj.obsidian.ui.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import com.anuj.obsidian.util.AlacAudioDecoder
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Classifies Media3 [PlaybackException] events and provides deterministic recovery decisions
 * for ALAC software fallback, AudioTrack `-6 DEAD_OBJECT` recreation, HTTP 403/404/429 stream
 * recovery, exponential network retry backoff, and user-facing diagnostics.
 */
object PlayerErrorRecoveryCoordinator {

    const val MAX_AUDIO_TRACK_RECOVERIES = 2
    const val MAX_NETWORK_RETRIES = 3
    const val MAX_CONSECUTIVE_TRACK_FAILURES = 2
    const val MAX_SOURCE_RECOVERIES_PER_TRACK = 2

    private val HTTP_CODE_REGEX = Regex("""\b(401|403|404|408|410|415|416|429|500|502|503|504)\b""")

    fun isPotentialAlacTrack(
        context: Context,
        track: DownloadedTrack?,
        cachedOrStreamUrl: String? = null
    ): Boolean {
        if (track == null) return false
        if (AlacAudioDecoder.isDefinitelyNonAlacFormat(track.format)) return false
        val resolvedCandidate = resolveReadableAlacSourcePath(
            context = context,
            track = track,
            preferredPath = track.localFilePath,
            cachedOrStreamUrl = cachedOrStreamUrl
        )
        // Remote HTTP(S) AAC/M4A streams should never be intercepted by local ALAC WAV decode.
        if (resolvedCandidate != null && (
                resolvedCandidate.startsWith("http://", ignoreCase = true) ||
                    resolvedCandidate.startsWith("https://", ignoreCase = true)
                )
        ) {
            return false
        }
        // When a real readable file/URI can be opened on device, trust strict container inspection so
        // AAC .m4a or LPCM .caf files are never misclassified as ALAC even with stale DB labels.
        if (resolvedCandidate != null) {
            when (AlacAudioDecoder.inspectAlacFile(context, resolvedCandidate)) {
                is com.anuj.obsidian.util.AlacInspectResult.Alac -> return true
                is com.anuj.obsidian.util.AlacInspectResult.NotAlac -> return false
                is com.anuj.obsidian.util.AlacInspectResult.Invalid -> {
                    // Fall through to metadata/extension hint if source is unavailable or corrupt ALAC
                }
            }
        }
        // Fallback metadata/extension hint when source isn't materialized/readable yet or is corrupt ALAC
        if (track.format.equals("ALAC", ignoreCase = true)) return true
        val basePath = resolvedCandidate?.substringBefore('?')?.substringBefore('#') ?: return false
        return basePath.endsWith(".alac", ignoreCase = true) ||
            basePath.endsWith(".caf", ignoreCase = true)
    }

    fun resolveReadableAlacSourcePath(
        context: Context,
        track: DownloadedTrack,
        preferredPath: String = track.localFilePath.trim(),
        cachedOrStreamUrl: String? = null
    ): String? {
        val rawPath = preferredPath.trim()
        if (rawPath.isNotBlank()) {
            if (rawPath.startsWith("content://") || rawPath.startsWith("file://")) {
                return rawPath
            }
            if (rawPath.startsWith("/")) {
                val f = java.io.File(rawPath)
                if (f.exists() && f.canRead() && f.length() > 0L) {
                    return rawPath
                }
            } else if (rawPath.startsWith("http://", ignoreCase = true) ||
                rawPath.startsWith("https://", ignoreCase = true)
            ) {
                return rawPath
            }
        }
        if (track.id > 0L) {
            val mediaUri = android.content.ContentUris.withAppendedId(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                track.id
            )
            val canOpen = runCatching {
                context.contentResolver.openFileDescriptor(mediaUri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (canOpen) return mediaUri.toString()
        }
        return cachedOrStreamUrl?.trim()?.takeIf { it.isNotEmpty() } ?: rawPath.takeIf { it.isNotEmpty() }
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

    @OptIn(UnstableApi::class)
    fun extractHttpStatusCode(error: PlaybackException): Int? {
        var cursor: Throwable? = error
        var depth = 0
        while (cursor != null && depth < 10) {
            if (cursor is HttpDataSource.InvalidResponseCodeException) {
                return cursor.responseCode
            }
            cursor = cursor.cause
            depth++
        }
        val combined = "${error.message.orEmpty()} ${error.cause?.message.orEmpty()}"
        return HTTP_CODE_REGEX.find(combined)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    @OptIn(UnstableApi::class)
    fun extractInvalidContentType(error: PlaybackException): String? {
        var cursor: Throwable? = error
        var depth = 0
        while (cursor != null && depth < 10) {
            if (cursor is HttpDataSource.InvalidContentTypeException) {
                return cursor.contentType
            }
            cursor = cursor.cause
            depth++
        }
        return null
    }

    fun extractRootCauseSummary(error: PlaybackException): String {
        var cursor: Throwable = error
        var depth = 0
        while (cursor.cause != null && depth < 10) {
            cursor = cursor.cause!!
            depth++
        }
        val cleanMsg = DownloadErrorClassifier.sanitizeDiagnosticMessage(cursor.message)
        val typeName = cursor::class.java.simpleName
        return if (cleanMsg.isBlank()) typeName else "$typeName: $cleanMsg"
    }

    fun formatDiagnosticSummary(
        error: PlaybackException,
        trackId: Long? = null,
        provider: String? = null
    ): String {
        val status = extractHttpStatusCode(error) ?: 0
        val contentType = extractInvalidContentType(error)?.ifBlank { "none" } ?: "none"
        val category = classifyPlaybackError(error)
        val rootCause = extractRootCauseSummary(error)
        val safeProvider = provider?.trim()?.ifBlank { "unknown" } ?: "unknown"
        return "trackId=${trackId ?: 0L} provider=$safeProvider media3Code=${error.errorCodeName}(${error.errorCode}) " +
            "http=$status contentType=$contentType category=${category.code} rootCause='$rootCause'"
    }

    fun classifyPlaybackError(error: PlaybackException): DownloadErrorCategory {
        val status = extractHttpStatusCode(error)
        if (status != null) {
            return when (status) {
                401 -> DownloadErrorCategory.HTTP_403
                else -> DownloadErrorClassifier.classifyHttpStatus(status)
            }
        }
        if (extractInvalidContentType(error) != null) {
            return DownloadErrorCategory.INVALID_MEDIA_URL
        }
        var cursor: Throwable? = error.cause
        var depth = 0
        while (cursor != null && depth < 10) {
            if (cursor is UnknownHostException) return DownloadErrorCategory.DNS_FAILURE
            if (cursor is SocketTimeoutException) return DownloadErrorCategory.CONNECTION_TIMEOUT
            cursor = cursor.cause
            depth++
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> DownloadErrorCategory.INVALID_MEDIA_URL
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> DownloadErrorCategory.INVALID_MEDIA_URL
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> DownloadErrorCategory.CONNECTION_TIMEOUT
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> DownloadErrorCategory.CONNECTION_TIMEOUT
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> DownloadErrorCategory.UNSUPPORTED_FORMAT
            else -> {
                val byMsg = DownloadErrorClassifier.classifyFromMessage(
                    "${error.message.orEmpty()} ${error.cause?.message.orEmpty()}"
                )
                if (byMsg != DownloadErrorCategory.UNKNOWN && byMsg != DownloadErrorCategory.NONE) {
                    byMsg
                } else {
                    DownloadErrorCategory.EXTRACTION_FAILURE
                }
            }
        }
    }

    fun isHttp404Error(error: PlaybackException): Boolean {
        val status = extractHttpStatusCode(error)
        if (status == 404) return true
        return error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.message?.contains("404") == true ||
            error.cause?.message?.contains("404") == true
    }

    @OptIn(UnstableApi::class)
    fun isCleartextPolicyError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED) return true
        var cursor: Throwable? = error.cause
        var depth = 0
        while (cursor != null && depth < 10) {
            if (cursor is HttpDataSource.CleartextNotPermittedException) return true
            cursor = cursor.cause
            depth++
        }
        return false
    }

    fun isRecoverableStreamSourceError(error: PlaybackException): Boolean {
        if (isCleartextPolicyError(error)) return false
        if (isHttp404Error(error)) return true
        if (extractInvalidContentType(error) != null) return true
        val status = extractHttpStatusCode(error)
        if (status != null && status in setOf(401, 403, 404, 410, 415, 416, 429, 500, 502, 503, 504)) {
            return true
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> true
            else -> {
                val msg = "${error.message.orEmpty()} ${error.cause?.message.orEmpty()}".lowercase()
                msg.contains("403") || msg.contains("404") || msg.contains("410") ||
                    msg.contains("416") || msg.contains("429") || msg.contains("500") ||
                    msg.contains("502") || msg.contains("503") || msg.contains("504") ||
                    msg.contains("expired") || msg.contains("reload") ||
                    msg.contains("invalid content type") || msg.contains("text/html") ||
                    msg.contains("unexpected end of stream") || msg.contains("response code")
            }
        }
    }

    fun isTransientNetworkError(error: PlaybackException): Boolean {
        if (isCleartextPolicyError(error)) return false
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    }

    fun computeRetryBackoffMs(retryAttempt: Int): Long {
        return 2000L * retryAttempt.coerceIn(1, 5)
    }

    fun toUserFriendlyMessage(error: PlaybackException): String {
        val status = extractHttpStatusCode(error)
        val invalidContentType = extractInvalidContentType(error)
        val category = classifyPlaybackError(error)
        return when {
            isCleartextPolicyError(error) ->
                "Cleartext HTTP playback is only allowed on private local networks (use HTTPS for public servers)"
            invalidContentType != null || error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ->
                "Audio stream returned an invalid response instead of media"
            status == 429 -> "Provider rate limited (HTTP 429) — please try again shortly"
            status == 403 || status == 401 -> "Stream access denied (HTTP $status)"
            status == 404 -> "Audio source not found (HTTP 404)"
            status != null && status in 500..599 -> "Audio server temporarily unavailable (HTTP $status)"
            category == DownloadErrorCategory.CLIENT_RELOAD_REQUIRED ->
                "Source provider session expired — please retry"
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Stream rejected by server (HTTP 403/404)"
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Unsupported audio stream format"
            category == DownloadErrorCategory.DNS_FAILURE ->
                "Unable to reach audio server (DNS error)"
            category == DownloadErrorCategory.CONNECTION_TIMEOUT ->
                "Audio stream timed out"
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                "Unable to load audio stream — please retry"
            else ->
                "Playback error (${error.errorCodeName})"
        }
    }
}
