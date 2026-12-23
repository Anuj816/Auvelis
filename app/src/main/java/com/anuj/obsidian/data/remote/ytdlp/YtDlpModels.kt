package com.anuj.obsidian.data.remote.ytdlp

import androidx.compose.runtime.Immutable

enum class YtDlpErrorKind(val code: String, val isRetryableWithFallback: Boolean, val userMessage: String) {
    NONE("none", false, ""),
    HTTP_403(
        "http_403",
        true,
        "Stream access denied (HTTP 403). Retrying with a fresh extraction or alternate provider."
    ),
    HTTP_404(
        "http_404",
        true,
        "Audio resource not found (HTTP 404). Trying fresh extraction or alternate source."
    ),
    HTTP_429(
        "http_429",
        true,
        "Rate limited by server (HTTP 429). Please wait and retry."
    ),
    HTTP_5XX(
        "http_5xx",
        true,
        "Audio server returned a temporary error (HTTP 5xx). Retrying with another source."
    ),
    CLIENT_RELOAD_REQUIRED(
        "client_reload_required",
        true,
        "YouTube rejected the player session and requested a reload. Trying another client or provider."
    ),
    CONNECTION_TIMEOUT(
        "connection_timeout",
        true,
        "Connection timed out while contacting audio server."
    ),
    DNS_FAILURE(
        "dns_failure",
        true,
        "DNS lookup failed. Check your network connection."
    ),
    EXTRACTION_FAILURE(
        "extraction_failure",
        true,
        "Failed to extract playable audio metadata from source."
    ),
    INVALID_MEDIA_URL(
        "invalid_media_url",
        true,
        "Extracted media URL is invalid or expired."
    ),
    UNSUPPORTED_FORMAT(
        "unsupported_format",
        true,
        "No supported audio format available for this track."
    ),
    INSUFFICIENT_STORAGE(
        "insufficient_storage",
        false,
        "Insufficient storage space available."
    ),
    AUTH_REQUIRED(
        "auth_required",
        true,
        "YouTube requires account verification for this track. Auvelis uses unauthenticated access only."
    ),
    AGE_RESTRICTED(
        "age_restricted",
        true,
        "This track is age-restricted on YouTube and cannot be accessed without an account."
    ),
    PRIVATE_OR_UNAVAILABLE(
        "private_unavailable",
        true,
        "This YouTube video is private or unavailable."
    ),
    GEO_RESTRICTED(
        "geo_restricted",
        true,
        "This YouTube track is region-restricted in your location."
    ),
    DRM_PROTECTED(
        "drm_protected",
        true,
        "This YouTube stream is DRM-protected and cannot be extracted."
    ),
    LIVE_UNSUPPORTED(
        "live_unsupported",
        true,
        "Live broadcasts are not supported for audio extraction."
    ),
    JS_CHALLENGE_FAILED(
        "js_challenge_failed",
        true,
        "YouTube signature challenge could not be solved. Trying another source or update yt-dlp."
    ),
    PO_TOKEN_REQUIRED(
        "po_token_required",
        true,
        "YouTube requested a Proof of Origin (PO) token for this stream. Auvelis does not bypass YouTube protections and will try another provider."
    ),
    NETWORK_ERROR(
        "network_error",
        true,
        "Network error while contacting YouTube."
    ),
    CANCELLED(
        "cancelled",
        false,
        "Operation cancelled."
    ),
    RUNTIME_UNAVAILABLE(
        "runtime_unavailable",
        true,
        "Embedded yt-dlp engine is unavailable on this runtime."
    ),
    UNKNOWN(
        "unknown",
        true,
        "yt-dlp could not extract this track."
    );

    fun toDownloadErrorCategory(): com.anuj.obsidian.data.remote.unified.DownloadErrorCategory {
        return when (this) {
            NONE -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE
            HTTP_403 -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_403
            HTTP_404 -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_404
            HTTP_429 -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_429
            HTTP_5XX -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_5XX
            CLIENT_RELOAD_REQUIRED -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.CLIENT_RELOAD_REQUIRED
            CONNECTION_TIMEOUT, NETWORK_ERROR -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.CONNECTION_TIMEOUT
            DNS_FAILURE -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.DNS_FAILURE
            INVALID_MEDIA_URL -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL
            UNSUPPORTED_FORMAT -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNSUPPORTED_FORMAT
            INSUFFICIENT_STORAGE -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INSUFFICIENT_STORAGE
            CANCELLED -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.USER_CANCELLED
            EXTRACTION_FAILURE,
            AUTH_REQUIRED,
            AGE_RESTRICTED,
            PRIVATE_OR_UNAVAILABLE,
            GEO_RESTRICTED,
            DRM_PROTECTED,
            LIVE_UNSUPPORTED,
            JS_CHALLENGE_FAILED,
            PO_TOKEN_REQUIRED,
            RUNTIME_UNAVAILABLE -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.EXTRACTION_FAILURE
            UNKNOWN -> com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNKNOWN
        }
    }

    companion object {
        fun fromCode(code: String?, rawMessage: String? = null): YtDlpErrorKind {
            val cleanCode = code?.trim()?.lowercase().orEmpty()
            entries.firstOrNull { it.code == cleanCode }?.let { matched ->
                if (matched != UNKNOWN) return matched
            }
            val lower = rawMessage?.trim()?.replace('\u2019', '\'')?.lowercase().orEmpty()
            return when {
                lower.isBlank() -> UNKNOWN
                "cancelled" in lower || "canceled" in lower -> CANCELLED
                "enospc" in lower || "no space left" in lower || "disk full" in lower || "insufficient storage" in lower -> INSUFFICIENT_STORAGE
                "age-restricted" in lower || "age restricted" in lower || "confirm your age" in lower -> AGE_RESTRICTED
                "po token" in lower || "potoken" in lower || "gvs po" in lower -> PO_TOKEN_REQUIRED
                "the page needs to be reloaded" in lower || "page needs to be reloaded" in lower ||
                    "please reload" in lower || "reload the page" in lower ||
                    "this content isn't available" in lower || "content isn't available" in lower ||
                    "content not available" in lower -> CLIENT_RELOAD_REQUIRED
                "http error 403" in lower || "403 forbidden" in lower || "http 403" in lower || "status 403" in lower -> HTTP_403
                "http error 404" in lower || "404 not found" in lower || "http 404" in lower || "status 404" in lower -> HTTP_404
                "http error 429" in lower || "429 too many" in lower || "too many requests" in lower || "status 429" in lower -> HTTP_429
                "http error 504" in lower || "504 gateway timeout" in lower || "gateway timeout" in lower -> CONNECTION_TIMEOUT
                "http error 500" in lower || "http error 502" in lower || "http error 503" in lower ||
                    "http 500" in lower || "http 502" in lower || "http 503" in lower ||
                    "status 500" in lower || "status 502" in lower || "status 503" in lower ||
                    "500 internal server error" in lower || "502 bad gateway" in lower ||
                    "503 service unavailable" in lower || "bad gateway" in lower ||
                    "service unavailable" in lower || "internal server error" in lower -> HTTP_5XX
                "not a bot" in lower || "sign in" in lower || "login" in lower || "members-only" in lower -> AUTH_REQUIRED
                "private" in lower || "unavailable" in lower || "removed" in lower -> PRIVATE_OR_UNAVAILABLE
                "country" in lower || "geo" in lower -> GEO_RESTRICTED
                "drm" in lower -> DRM_PROTECTED
                "live" in lower || "premiere" in lower -> LIVE_UNSUPPORTED
                "challenge" in lower || "signature" in lower || "nsig" in lower -> JS_CHALLENGE_FAILED
                "requested format is not available" in lower || "unsupported format" in lower -> UNSUPPORTED_FORMAT
                "invalid url" in lower || "unsupported url" in lower || "410 gone" in lower || "expired" in lower ||
                    "text/html" in lower || "html error page" in lower || "invalid content type" in lower -> INVALID_MEDIA_URL
                "name resolution" in lower || "getaddrinfo" in lower || "unknownhost" in lower || "dns" in lower -> DNS_FAILURE
                "timed out" in lower || "timeout" in lower -> CONNECTION_TIMEOUT
                "network" in lower || "connection" in lower -> NETWORK_ERROR
                "runtime" in lower || "python" in lower -> RUNTIME_UNAVAILABLE
                "extract" in lower -> EXTRACTION_FAILURE
                else -> UNKNOWN
            }
        }
    }
}

@Immutable
data class YtDlpAudioFormat(
    val formatId: String,
    val ext: String,
    val acodec: String,
    val abrKbps: Int,
    val tbrKbps: Int,
    val asrHz: Int,
    val filesizeBytes: Long,
    val url: String,
    val httpHeaders: Map<String, String> = emptyMap(),
    val formatNote: String = "",
    val protocol: String = "https",
    val isAudioOnly: Boolean = true,
    val qualityScore: Double = 0.0
)

@Immutable
data class YtDlpTrackInfo(
    val videoId: String,
    val webpageUrl: String,
    val title: String,
    val artist: String,
    val channel: String = "",
    val album: String = "",
    val durationSeconds: Int = 0,
    val thumbnailUrl: String = "",
    val releaseYear: String = "",
    val viewCount: Long = 0L,
    val isLive: Boolean = false,
    val isUpcoming: Boolean = false,
    val availability: String = "",
    val playlistIndex: Int = 0,
    val formats: List<YtDlpAudioFormat> = emptyList()
) {
    val bestAudioFormat: YtDlpAudioFormat?
        get() = formats.firstOrNull { it.url.isNotBlank() }
}

data class YtDlpSearchResponse(
    val ok: Boolean,
    val tracks: List<YtDlpTrackInfo> = emptyList(),
    val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
    val errorMessage: String = ""
)

/** One public playlist found by searching, before opening it in the playlist browser. */
data class YtDlpPlaylistInfo(
    val playlistId: String,
    val title: String,
    val channel: String = "",
    val trackCount: Int = 0,
    val thumbnailUrl: String = "",
    val webpageUrl: String = ""
)

data class YtDlpPlaylistSearchResponse(
    val ok: Boolean,
    val playlists: List<YtDlpPlaylistInfo> = emptyList(),
    val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
    val errorMessage: String = ""
)

data class YtDlpExtractResponse(
    val ok: Boolean,
    val isPlaylist: Boolean = false,
    val playlistTitle: String = "",
    val playlistId: String = "",
    val playlistChannel: String = "",
    val playlistDescription: String = "",
    val playlistThumbnailUrl: String = "",
    val playlistTrackCount: Int = 0,
    val playlistLastUpdatedEpochSeconds: Long = 0L,
    val playlistPageStart: Int = 0,
    val playlistHasMore: Boolean = false,
    val playlistEmpty: Boolean = false,
    val tracks: List<YtDlpTrackInfo> = emptyList(),
    val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
    val errorMessage: String = "",
    val failureStage: String = "",
    val httpStatus: Int = 0,
    val extractorVersion: String = "",
    val ejsVersion: String = "",
    val clientProfile: String = ""
)

data class YtDlpDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Float,
    val etaSeconds: Int,
    val status: String
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class YtDlpDownloadResult(
    val ok: Boolean,
    val filePath: String = "",
    val ext: String = "",
    val fileSizeBytes: Long = 0L,
    val videoId: String = "",
    val webpageUrl: String = "",
    val title: String = "",
    val artist: String = "",
    val durationSeconds: Int = 0,
    val thumbnailUrl: String = "",
    val abrKbps: Int = 0,
    val codec: String = "",
    val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
    val errorMessage: String = "",
    val failureStage: String = "",
    val httpStatus: Int = 0,
    val failedUrls: List<String> = emptyList(),
    val extractorVersion: String = "",
    val ejsVersion: String = "",
    val clientProfile: String = ""
)

@Immutable
data class YtDlpEngineStatus(
    val isInitialized: Boolean = false,
    val isAvailable: Boolean = false,
    val healthCheckPassed: Boolean = isAvailable,
    val ytDlpVersion: String = "",
    val ytDlpEjsVersion: String = "",
    val pythonVersion: String = "",
    val isOverrideActive: Boolean = false,
    val overridePath: String = "",
    val jsRuntimeAvailable: Boolean = false,
    val jsRuntimeLabel: String = "Standby",
    val lastError: String? = null
)

sealed class YtDlpUpdateState {
    data object Idle : YtDlpUpdateState()
    data object Checking : YtDlpUpdateState()
    data class UpToDate(val currentVersion: String) : YtDlpUpdateState()
    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val wheelSizeBytes: Long
    ) : YtDlpUpdateState()
    data class Downloading(val latestVersion: String, val progress: Float) : YtDlpUpdateState()
    data class Updated(val installedVersion: String) : YtDlpUpdateState()
    data class Error(val message: String) : YtDlpUpdateState()
}
