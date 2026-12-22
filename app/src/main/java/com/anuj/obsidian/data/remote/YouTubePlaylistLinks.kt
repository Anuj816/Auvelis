package com.anuj.obsidian.data.remote

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * A YouTube playlist link parsed without losing the surrounding video context.
 *
 * [playlistUrl] is canonicalised to the plain playlist URL used for extraction, while [videoId]
 * keeps the video a watch/youtu.be link pointed at so the browser can highlight it.
 */
internal data class YouTubePlaylistLink(
    val playlistId: String,
    val playlistUrl: String,
    val videoId: String = "",
    val providerLabel: String = "YouTube"
)

/**
 * Detects YouTube playlist context in pasted links.
 *
 * Supported shapes: youtube.com/playlist?list=..., music.youtube.com/playlist?list=...,
 * www.youtube.com/watch?v=...&list=..., music.youtube.com/watch?v=...&list=...,
 * youtu.be/<video>?list=..., and embed/shorts URLs carrying ?list=.
 *
 * A link without a `list` parameter is a single video/playlist-less link and returns null, so the
 * ordinary single-track resolver keeps owning it. A `list` parameter always wins over the video id
 * because the playlist is the collection the user linked.
 */
internal object YouTubePlaylistLinks {

    private val PLAYLIST_ID_PATTERN = Regex("[A-Za-z0-9_-]{2,}")
    private val VIDEO_ID_PATTERN = Regex("[A-Za-z0-9_-]{6,20}")

    fun parse(rawUrl: String): YouTubePlaylistLink? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        if (!isYouTubeHost(host)) return null

        val params = parseQuery(uri.rawQuery)
        val playlistId = params["list"]?.trim().orEmpty()
        if (!PLAYLIST_ID_PATTERN.matches(playlistId)) return null

        val videoId = when {
            host == "youtu.be" -> uri.path.orEmpty().trim('/').substringBefore('/')
            else -> params["v"].orEmpty().ifBlank { videoIdFromPath(uri.path.orEmpty()) }
        }.trim()

        return YouTubePlaylistLink(
            playlistId = playlistId,
            playlistUrl = "https://www.youtube.com/playlist?list=$playlistId",
            videoId = videoId.takeIf { VIDEO_ID_PATTERN.matches(it) }.orEmpty(),
            providerLabel = if (host.startsWith("music.")) "YouTube Music" else "YouTube"
        )
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtu.be" || host.endsWith(".youtu.be") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

    private fun videoIdFromPath(path: String): String {
        val segments = path.split('/').filter { it.isNotBlank() }
        val markerIndex = segments.indexOfFirst { it == "embed" || it == "shorts" || it == "v" }
        return if (markerIndex >= 0) segments.getOrElse(markerIndex + 1) { "" } else ""
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isBlank()) continue
            val key = part.substringBefore('=', "").trim()
            if (key.isBlank()) continue
            val value = part.substringAfter('=', "")
            out.putIfAbsent(
                key,
                runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
            )
        }
        return out
    }
}
