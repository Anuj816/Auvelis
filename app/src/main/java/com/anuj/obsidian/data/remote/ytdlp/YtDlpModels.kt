package com.anuj.obsidian.data.remote.ytdlp

import androidx.compose.runtime.Immutable

enum class YtDlpErrorKind(val code: String, val isRetryableWithFallback: Boolean, val userMessage: String) {
    NONE("none", false, ""),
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
                "age-restricted" in lower || "age restricted" in lower || "confirm your age" in lower -> AGE_RESTRICTED
                "po token" in lower || "potoken" in lower || "gvs po" in lower || ("http error 403" in lower && "youtube" in lower) -> PO_TOKEN_REQUIRED
                "not a bot" in lower || "sign in" in lower || "login" in lower || "members-only" in lower -> AUTH_REQUIRED
                "private" in lower || "unavailable" in lower || "removed" in lower -> PRIVATE_OR_UNAVAILABLE
                "country" in lower || "geo" in lower -> GEO_RESTRICTED
                "drm" in lower -> DRM_PROTECTED
                "live" in lower || "premiere" in lower -> LIVE_UNSUPPORTED
                "challenge" in lower || "signature" in lower || "nsig" in lower -> JS_CHALLENGE_FAILED
                "timed out" in lower || "network" in lower || "connection" in lower || "429" in lower -> NETWORK_ERROR
                "runtime" in lower || "python" in lower -> RUNTIME_UNAVAILABLE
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

data class YtDlpExtractResponse(
    val ok: Boolean,
    val isPlaylist: Boolean = false,
    val playlistTitle: String = "",
    val tracks: List<YtDlpTrackInfo> = emptyList(),
    val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
    val errorMessage: String = ""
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
    val errorMessage: String = ""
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
