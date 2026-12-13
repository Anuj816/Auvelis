package com.anuj.obsidian.data.remote.unified

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException

/**
 * Distinct, user-friendly and developer-diagnosable error categories for audio extraction,
 * media transfer, local storage, and optional peer synchronization.
 */
enum class DownloadErrorCategory(
    val code: String,
    val shortBannerLabel: String,
    val userMessage: String,
    val isRetryable: Boolean
) {
    NONE(
        code = "none",
        shortBannerLabel = "OK",
        userMessage = "",
        isRetryable = false
    ),
    HTTP_403(
        code = "http_403",
        shortBannerLabel = "HTTP 403 FORBIDDEN",
        userMessage = "Stream access denied (HTTP 403) after retrying fresh sources.",
        isRetryable = true
    ),
    HTTP_404(
        code = "http_404",
        shortBannerLabel = "HTTP 404 NOT FOUND",
        userMessage = "Audio resource was not found (HTTP 404) after trying alternate sources.",
        isRetryable = true
    ),
    HTTP_429(
        code = "http_429",
        shortBannerLabel = "RATE LIMITED (429)",
        userMessage = "Provider rate limit reached (HTTP 429). Please wait and retry.",
        isRetryable = true
    ),
    HTTP_5XX(
        code = "http_5xx",
        shortBannerLabel = "SERVER ERROR (5XX)",
        userMessage = "Audio server returned a temporary error (HTTP 5xx). Trying alternate source.",
        isRetryable = true
    ),
    CLIENT_RELOAD_REQUIRED(
        code = "client_reload_required",
        shortBannerLabel = "PROVIDER SESSION RESET",
        userMessage = "Source provider rejected the session. Trying a fresh source or alternate provider.",
        isRetryable = true
    ),
    CONNECTION_TIMEOUT(
        code = "connection_timeout",
        shortBannerLabel = "CONNECTION TIMEOUT",
        userMessage = "Connection timed out while fetching audio. Please retry.",
        isRetryable = true
    ),
    DNS_FAILURE(
        code = "dns_failure",
        shortBannerLabel = "DNS FAILURE",
        userMessage = "Unable to resolve audio server (DNS failure). Check your internet connection.",
        isRetryable = true
    ),
    EXTRACTION_FAILURE(
        code = "extraction_failure",
        shortBannerLabel = "EXTRACTION FAILED",
        userMessage = "Could not extract playable audio stream from available providers.",
        isRetryable = true
    ),
    INVALID_MEDIA_URL(
        code = "invalid_media_url",
        shortBannerLabel = "INVALID MEDIA URL",
        userMessage = "Stream link is invalid or expired.",
        isRetryable = true
    ),
    UNSUPPORTED_FORMAT(
        code = "unsupported_format",
        shortBannerLabel = "UNSUPPORTED FORMAT",
        userMessage = "No supported audio format could be validated for this track.",
        isRetryable = false
    ),
    PEER_TIMEOUT(
        code = "peer_timeout",
        shortBannerLabel = "PEER TIMEOUT",
        userMessage = "Peer timed out during sync.",
        isRetryable = true
    ),
    INSUFFICIENT_STORAGE(
        code = "insufficient_storage",
        shortBannerLabel = "STORAGE FULL",
        userMessage = "Insufficient storage space — free up space and retry.",
        isRetryable = false
    ),
    USER_CANCELLED(
        code = "user_cancelled",
        shortBannerLabel = "CANCELLED",
        userMessage = "Operation cancelled.",
        isRetryable = false
    ),
    UNKNOWN(
        code = "unknown",
        shortBannerLabel = "DOWNLOAD FAILED",
        userMessage = "Unable to fetch or validate complete audio stream. Please retry.",
        isRetryable = true
    );
}

object DownloadErrorClassifier {

    private val URL_WITH_QUERY_REGEX = Regex("""(https?://[^\s"'<>?#]+)\?([^\s"'<>#]+)""", RegexOption.IGNORE_CASE)
    private val SENSITIVE_KV_REGEX = Regex(
        """(?i)\b(token|po_token|pot|sig|signature|lsig|s|n|key|api_key|apikey|auth|authorization|cookie|set-cookie|password|passwd|pin|bearer|access_token|refresh_token)\s*([=:])\s*([^\s&;,\"']+)"""
    )
    private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-~+/]+=*""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Strips signed query parameters, tokens, cookies, and auth headers so logs and error banners
     * never expose credentials, tokens, signed URLs, or sensitive request details.
     */
    fun sanitizeDiagnosticMessage(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw.trim()
        cleaned = URL_WITH_QUERY_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}?[redacted]"
        }
        cleaned = BEARER_REGEX.replace(cleaned, "Bearer [redacted]")
        cleaned = SENSITIVE_KV_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[redacted]"
        }
        return WHITESPACE_REGEX.replace(cleaned, " ").take(320)
    }

    /**
     * Produces a safe, query-free host/path label for developer diagnostics without exposing
     * signed CDN parameters.
     */
    fun redactUrlForLog(url: String?): String {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isBlank()) return "<empty>"
        val base = trimmed.substringBefore('?').substringBefore('#')
        return if (trimmed.contains('?')) "$base?[redacted]" else base
    }

    fun classifyHttpStatus(statusCode: Int): DownloadErrorCategory {
        return when (statusCode) {
            in 200..299 -> DownloadErrorCategory.NONE
            403 -> DownloadErrorCategory.HTTP_403
            404 -> DownloadErrorCategory.HTTP_404
            429 -> DownloadErrorCategory.HTTP_429
            408, 504 -> DownloadErrorCategory.CONNECTION_TIMEOUT
            500, 502, 503, in 505..599 -> DownloadErrorCategory.HTTP_5XX
            400, 410, 414 -> DownloadErrorCategory.INVALID_MEDIA_URL
            415 -> DownloadErrorCategory.UNSUPPORTED_FORMAT
            else -> DownloadErrorCategory.EXTRACTION_FAILURE
        }
    }

    fun classifyThrowable(error: Throwable): DownloadErrorCategory {
        if (error is CancellationException) return DownloadErrorCategory.USER_CANCELLED
        val chain = generateSequence(error) { it.cause }.toList()
        for (item in chain) {
            if (item is CancellationException) return DownloadErrorCategory.USER_CANCELLED
            if (item is SocketTimeoutException || item is TimeoutException) {
                return DownloadErrorCategory.CONNECTION_TIMEOUT
            }
            if (item is UnknownHostException) {
                return DownloadErrorCategory.DNS_FAILURE
            }
            val msg = item.message.orEmpty()
            val byMsg = classifyFromMessage(msg)
            if (byMsg != DownloadErrorCategory.UNKNOWN && byMsg != DownloadErrorCategory.NONE) {
                return byMsg
            }
        }
        if (chain.any { it is IOException }) {
            return DownloadErrorCategory.CONNECTION_TIMEOUT
        }
        return DownloadErrorCategory.UNKNOWN
    }

    fun classifyFromMessage(rawMessage: String?): DownloadErrorCategory {
        val lower = rawMessage?.trim()?.replace('\u2019', '\'')?.lowercase().orEmpty()
        if (lower.isBlank()) return DownloadErrorCategory.UNKNOWN
        return when {
            "cancelled" in lower || "canceled" in lower -> DownloadErrorCategory.USER_CANCELLED
            "enospc" in lower || "no space left" in lower || "edquot" in lower ||
                "storage full" in lower || "insufficient storage" in lower || "not enough free storage" in lower ->
                DownloadErrorCategory.INSUFFICIENT_STORAGE
            "peer timeout" in lower || "peer timed out" in lower || "peer unreachable" in lower ||
                "party link timeout" in lower ->
                DownloadErrorCategory.PEER_TIMEOUT
            "the page needs to be reloaded" in lower || "page needs to be reloaded" in lower ||
                "please reload" in lower || "reload the page" in lower ||
                "this content isn't available" in lower || "content isn't available" in lower ||
                "content not available" in lower ->
                DownloadErrorCategory.CLIENT_RELOAD_REQUIRED
            "http error 403" in lower || "http 403" in lower || "403 forbidden" in lower ||
                "status 403" in lower || "access denied (http 403)" in lower ->
                DownloadErrorCategory.HTTP_403
            "http error 404" in lower || "http 404" in lower || "404 not found" in lower ||
                "status 404" in lower || "not found (http 404)" in lower ->
                DownloadErrorCategory.HTTP_404
            "http error 429" in lower || "http 429" in lower || "429 too many" in lower ||
                "rate limit" in lower || "too many requests" in lower ->
                DownloadErrorCategory.HTTP_429
            "http error 504" in lower || "504 gateway timeout" in lower || "gateway timeout" in lower ->
                DownloadErrorCategory.CONNECTION_TIMEOUT
            "http error 500" in lower || "http error 502" in lower || "http error 503" in lower ||
                "http 500" in lower || "http 502" in lower || "http 503" in lower ||
                "status 500" in lower || "status 502" in lower || "status 503" in lower ||
                "500 internal server error" in lower || "502 bad gateway" in lower ||
                "503 service unavailable" in lower || "bad gateway" in lower ||
                "service unavailable" in lower || "internal server error" in lower ||
                "http 5xx" in lower ->
                DownloadErrorCategory.HTTP_5XX
            "unknownhost" in lower || "name resolution" in lower || "dns" in lower ||
                "unable to resolve host" in lower || "getaddrinfo" in lower || "nodename nor servname" in lower ->
                DownloadErrorCategory.DNS_FAILURE
            "timed out" in lower || "timeout" in lower || "sockettimeout" in lower ->
                DownloadErrorCategory.CONNECTION_TIMEOUT
            "unsupported format" in lower || "requested format is not available" in lower ||
                "no supported audio format" in lower || "corrupt audio" in lower ||
                "container unsupported" in lower || "invalid audio container" in lower ->
                DownloadErrorCategory.UNSUPPORTED_FORMAT
            "invalid url" in lower || "unsupported url" in lower || "invalid media url" in lower ||
                "expired" in lower || "410 gone" in lower || "malformed url" in lower ||
                "html error page" in lower || "text/html" in lower || "invalid content type" in lower ||
                "non-audio response" in lower ->
                DownloadErrorCategory.INVALID_MEDIA_URL
            "po token" in lower || "potoken" in lower || "gvs po" in lower ||
                "extract" in lower || "signature" in lower || "challenge" in lower ||
                "unavailable" in lower || "private" in lower || "drm" in lower || "age-restricted" in lower ->
                DownloadErrorCategory.EXTRACTION_FAILURE
            else -> DownloadErrorCategory.UNKNOWN
        }
    }

    fun formatUserError(category: DownloadErrorCategory, rawDetail: String? = null): String {
        if (category != DownloadErrorCategory.UNKNOWN && category != DownloadErrorCategory.NONE) {
            return category.userMessage
        }
        val safeDetail = sanitizeDiagnosticMessage(rawDetail)
        return safeDetail.ifBlank { DownloadErrorCategory.UNKNOWN.userMessage }
    }

    /**
     * Bounded exponential backoff for transient extraction/download/peer retries.
     * Attempt 1 -> 350ms, Attempt 2 -> 700ms, Attempt 3 -> 1400ms, capped at [maxDelayMs].
     */
    fun computeBackoffMs(
        attempt: Int,
        baseDelayMs: Long = 350L,
        maxDelayMs: Long = 4_000L
    ): Long {
        val safeAttempt = attempt.coerceIn(1, 10)
        val factor = 1L shl (safeAttempt - 1)
        val raw = baseDelayMs.coerceAtLeast(1L) * factor
        return raw.coerceAtMost(maxDelayMs.coerceAtLeast(baseDelayMs))
    }
}
