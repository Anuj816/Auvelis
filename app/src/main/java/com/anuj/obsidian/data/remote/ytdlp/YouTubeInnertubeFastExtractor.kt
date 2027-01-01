package com.anuj.obsidian.data.remote.ytdlp

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Direct Innertube player fast path for single-video playback.
 *
 * One POST to the ANDROID_VR client returns direct (unthrottled) audio URLs
 * plus title/author/duration — structurally one round-trip versus yt-dlp's
 * webpage + player-JS + multi-client cascade, which is where most
 * "song takes forever to load" latency came from. Any failure (non-OK
 * playability, no direct audio formats, timeout) returns null and the
 * caller falls back to the full yt-dlp extraction unchanged.
 *
 * Verified live against youtubei/v1/player (ANDROID_VR): playability OK,
 * adaptiveFormats carry direct googlevideo URLs, and range fetches run at
 * full speed (no n-parameter throttling on this client).
 */
internal object YouTubeInnertubeFastExtractor {

    private const val API_KEY = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w"
    private const val URL_TEMPLATE =
        "https://www.youtube.com/youtubei/v1/player?key=%s&prettyPrint=false"
    private const val FAST_TIMEOUT_MS = 4_000L

    private val VIDEO_ID_REGEX =
        Regex("""(?:v=|youtu\.be/|embed/|shorts/|live/)([A-Za-z0-9_-]{11})""")

    fun videoIdFromUrl(url: String): String? {
        val trimmed = url.trim()
        VIDEO_ID_REGEX.find(trimmed)?.let { return it.groupValues[1] }
        return trimmed.takeIf { it.length == 11 && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } }
    }

    suspend fun extractFast(videoId: String, audioQualityId: String): YtDlpTrackInfo? =
        withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(FAST_TIMEOUT_MS) {
                    extractFastInternal(videoId, audioQualityId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                null
            }
        }

    private suspend fun extractFastInternal(videoId: String, audioQualityId: String): YtDlpTrackInfo? {
        val body = JSONObject()
            .put(
                "context", JSONObject().put(
                    "client", JSONObject()
                        .put("clientName", "ANDROID_VR")
                        .put("clientVersion", "1.65.10")
                        .put("deviceModel", "Oculus Quest 3")
                        .put("hl", "en")
                        .put("gl", "US")
                )
            )
            .put("videoId", videoId)
            .put(
                "playbackContext",
                JSONObject().put("contentPlaybackContext", JSONObject().put("vis", 0))
            )
            .put("racyCheckOk", true)
            .put("contentCheckOk", true)
            .toString()
        val requestBody = body.toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(URL_TEMPLATE.format(API_KEY))
            .post(requestBody)
            .header("Content-Type", "application/json")
            .header("User-Agent", "ANDROID_VR/1.65.10")
            .header("X-YouTube-Client-Name", "28")
            .header("X-YouTube-Client-Version", "1.65.10")
            .build()
        val raw = MusicApiService.apiClient.executeCancellable(request) { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        } ?: return null
        return parsePlayerResponse(raw, videoId)
    }

    internal fun parsePlayerResponse(rawJson: String, videoId: String): YtDlpTrackInfo? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val status = root.optJSONObject("playabilityStatus")?.optString("status", "").orEmpty()
        if (status != "OK") return null
        val streaming = root.optJSONObject("streamingData") ?: return null
        val adaptive = streaming.optJSONArray("adaptiveFormats") ?: return null

        val formats = ArrayList<YtDlpAudioFormat>()
        for (i in 0 until adaptive.length()) {
            val f = adaptive.optJSONObject(i) ?: continue
            val mime = f.optString("mimeType", "")
            if (!mime.startsWith("audio/")) continue
            val url = f.optString("url", "")
            if (url.isBlank()) continue
            val codecs = mime.substringAfter("codecs=", "").trim('"', ' ')
            val ext = when {
                mime.contains("webm") -> "webm"
                mime.contains("mp4") && codecs.startsWith("mp4a") -> "m4a"
                mime.contains("mp4") -> "mp4"
                else -> mime.substringBefore(";").substringAfter("/").ifBlank { "m4a" }
            }
            val bitrateKbps = (f.optLong("bitrate", 0L) / 1000L).toInt()
            formats.add(
                YtDlpAudioFormat(
                    formatId = f.optString("itag", ""),
                    ext = ext,
                    acodec = codecs,
                    abrKbps = bitrateKbps,
                    tbrKbps = bitrateKbps,
                    asrHz = f.optString("audioSampleRate", "").toIntOrNull() ?: 0,
                    filesizeBytes = f.optString("contentLength", "0").toLongOrNull() ?: 0L,
                    url = url,
                    httpHeaders = emptyMap(),
                    formatNote = "",
                    protocol = "https",
                    isAudioOnly = true,
                    qualityScore = bitrateKbps.toDouble()
                )
            )
        }
        if (formats.isEmpty()) return null
        // Best-audio-first: YtDlpTrackInfo.bestAudioFormat takes the first URL.
        formats.sortByDescending { it.qualityScore }

        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title", "").orEmpty().ifBlank { "Unknown title" }
        val author = details?.optString("author", "").orEmpty()
        val duration = details?.optString("lengthSeconds", "0")?.toIntOrNull() ?: 0
        val viewCount = details?.optString("viewCount", "0")?.toLongOrNull() ?: 0L
        val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbnail = if (thumbs != null && thumbs.length() > 0) {
            thumbs.optJSONObject(thumbs.length() - 1)?.optString("url", "").orEmpty()
        } else {
            ""
        }
        val isLive = details?.optBoolean("isLiveContent", false) == true
        if (isLive) return null
        return YtDlpTrackInfo(
            videoId = videoId,
            webpageUrl = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            artist = author,
            channel = author,
            durationSeconds = duration,
            thumbnailUrl = thumbnail,
            viewCount = viewCount,
            isLive = false,
            formats = formats
        )
    }

    /**
     * Direct Innertube video search (ANDROID_VR returns compactVideoRenderer
     * rows). One round-trip versus yt-dlp's search scrape. Returns null on
     * any failure so callers fall back to yt-dlp search unchanged.
     */
    suspend fun searchFast(query: String, limit: Int): List<YtDlpTrackInfo>? =
        withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(5_000L) {
                    searchFastInternal(query, limit)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                null
            }
        }

    private suspend fun searchFastInternal(query: String, limit: Int): List<YtDlpTrackInfo>? {
        val body = JSONObject()
            .put(
                "context", JSONObject().put(
                    "client", JSONObject()
                        .put("clientName", "ANDROID_VR")
                        .put("clientVersion", "1.65.10")
                        .put("deviceModel", "Oculus Quest 3")
                        .put("hl", "en")
                        .put("gl", "US")
                )
            )
            .put("query", query)
            .put("params", "EgIQAQ%3D%3D")
            .toString()
        val requestBody = body.toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?key=$API_KEY&prettyPrint=false")
            .post(requestBody)
            .header("Content-Type", "application/json")
            .header("User-Agent", "ANDROID_VR/1.65.10")
            .header("X-YouTube-Client-Name", "28")
            .header("X-YouTube-Client-Version", "1.65.10")
            .build()
        val raw = MusicApiService.apiClient.executeCancellable(request) { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        } ?: return null
        return parseSearchResponse(raw, limit)
    }

    internal fun parseSearchResponse(rawJson: String, limit: Int): List<YtDlpTrackInfo>? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val renderers = ArrayList<JSONObject>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("compactVideoRenderer")?.let { renderers.add(it) }
                    node.optJSONObject("videoRenderer")?.let { renderers.add(it) }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        walk(node.opt(keys.next()))
                    }
                }
                is org.json.JSONArray -> {
                    for (i in 0 until node.length()) walk(node.opt(i))
                }
            }
        }
        walk(root)
        if (renderers.isEmpty()) return null
        val out = ArrayList<YtDlpTrackInfo>()
        val seen = HashSet<String>()
        for (renderer in renderers) {
            val videoId = renderer.optString("videoId", "")
            if (videoId.isBlank() || !seen.add(videoId)) continue
            val title = runsText(renderer.optJSONObject("title"))
            if (title.isBlank()) continue
            val bylineRuns = renderer.optJSONObject("longBylineText")?.optJSONArray("runs")
            val channel = bylineRuns?.optJSONObject(0)?.optString("text", "").orEmpty()
            val lengthText = renderer.optJSONObject("lengthText")?.optString("simpleText", "").orEmpty()
            val duration = parseDurationText(lengthText)
            val thumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val thumbnail = if (thumbs != null && thumbs.length() > 0) {
                thumbs.optJSONObject(thumbs.length() - 1)?.optString("url", "").orEmpty()
            } else {
                ""
            }
            out.add(
                YtDlpTrackInfo(
                    videoId = videoId,
                    webpageUrl = "https://www.youtube.com/watch?v=$videoId",
                    title = title,
                    artist = channel,
                    channel = channel,
                    durationSeconds = duration,
                    thumbnailUrl = thumbnail
                )
            )
            if (out.size >= limit) break
        }
        return out.ifEmpty { null }
    }

    private fun runsText(node: JSONObject?): String {
        if (node == null) return ""
        val runs = node.optJSONArray("runs") ?: return node.optString("simpleText", "")
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        return sb.toString().trim()
    }

    private fun parseDurationText(text: String): Int {
        if (text.isBlank()) return 0
        var total = 0
        for (part in text.split(":")) {
            val value = part.trim().toIntOrNull() ?: return 0
            total = total * 60 + value
        }
        return total
    }
}
