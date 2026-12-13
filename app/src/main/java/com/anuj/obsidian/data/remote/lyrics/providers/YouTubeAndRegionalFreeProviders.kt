package com.anuj.obsidian.data.remote.lyrics.providers

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.executeCancellable
import com.anuj.obsidian.data.remote.lyrics.DEFAULT_LYRICS_USER_AGENT
import com.anuj.obsidian.data.remote.lyrics.LyricsCandidate
import com.anuj.obsidian.data.remote.lyrics.LyricsLogger
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderClient
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderResult
import com.anuj.obsidian.data.remote.lyrics.LyricsSearchQuery
import com.anuj.obsidian.data.remote.lyrics.NormalizedLyricsMetadata
import com.anuj.obsidian.data.remote.lyrics.ProviderRateLimitTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * 7. YouTube Music InnerTube Lyrics (`https://music.youtube.com/youtubei/v1/next` + `/browse`):
 *    Fetches official YouTube Music synced (`musicTimedLyricsRenderer`) or plain lyrics tab
 *    content without any API key when a YouTube video ID is present.
 */
internal class YouTubeMusicLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://music.youtube.com",
    private val timeoutMs: Long = 5_000L
) : LyricsProviderClient {

    override val providerId: String = "ytmusic"
    override val displayName: String = "YouTube Music"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override fun supportsInput(metadata: NormalizedLyricsMetadata): Boolean =
        metadata.youtubeVideoId.isNotBlank()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val videoId = metadata.youtubeVideoId
        if (videoId.isBlank()) return LyricsProviderResult()

        return try {
            withTimeoutOrNull(timeoutMs) {
                val contextJson = """{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20250101.01.00","hl":"en","gl":"US"}}"""
                val nextPayload = """{"context":$contextJson,"videoId":"$videoId","isAudioOnly":true}"""
                val nextReq = Request.Builder()
                    .url("$baseUrl/youtubei/v1/next?prettyPrint=false")
                    .post(nextPayload.toRequestBody(jsonMediaType))
                    .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                    .header("Origin", "https://music.youtube.com")
                    .header("X-YouTube-Client-Name", "67")
                    .header("X-YouTube-Client-Version", "1.20250101.01.00")
                    .build()

                var lastStatus = 0
                var retryMs = 0L
                val lyricsBrowseId = clientProvider().executeCancellable(nextReq) { resp ->
                    lastStatus = resp.code
                    val r = rateLimitTracker.parseRetryAfterMs(resp)
                    if (r > 0L) {
                        retryMs = r
                        return@executeCancellable ""
                    }
                    if (!resp.isSuccessful) return@executeCancellable ""
                    val body = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                    if (body.isEmpty()) return@executeCancellable ""
                    extractLyricsBrowseId(JSONObject(body))
                }
                if (retryMs > 0L) return@withTimeoutOrNull LyricsProviderResult(retryAfterMs = retryMs, httpStatus = lastStatus)
                if (lyricsBrowseId.isBlank()) return@withTimeoutOrNull LyricsProviderResult(httpStatus = lastStatus)

                val browsePayload = """{"context":$contextJson,"browseId":"$lyricsBrowseId"}"""
                val browseReq = Request.Builder()
                    .url("$baseUrl/youtubei/v1/browse?prettyPrint=false")
                    .post(browsePayload.toRequestBody(jsonMediaType))
                    .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                    .header("Origin", "https://music.youtube.com")
                    .header("X-YouTube-Client-Name", "67")
                    .header("X-YouTube-Client-Version", "1.20250101.01.00")
                    .build()

                clientProvider().executeCancellable(browseReq) { bResp ->
                    lastStatus = bResp.code
                    val r = rateLimitTracker.parseRetryAfterMs(bResp)
                    if (r > 0L) return@executeCancellable LyricsProviderResult(retryAfterMs = r, httpStatus = lastStatus)
                    if (!bResp.isSuccessful) return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)
                    val bBody = LyricsParsingHelpers.extractJsonObjectSubstring(bResp.body?.string().orEmpty())
                    if (bBody.isEmpty()) return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)
                    val parsed = extractLyricsFromBrowse(JSONObject(bBody))
                        ?: return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)

                    LyricsProviderResult(
                        candidates = listOf(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = metadata.cleanTitle,
                                matchedArtist = metadata.primaryArtist,
                                matchedDurationSec = metadata.durationSeconds,
                                rawLyrics = parsed.first,
                                isSynced = parsed.second,
                                hasTrackMetadata = false
                            )
                        ),
                        httpStatus = lastStatus
                    )
                }
            } ?: LyricsProviderResult(error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("YouTubeMusicLyricsProvider", "YTM lyrics error: ${t.message}")
            LyricsProviderResult(error = t.message.orEmpty())
        }
    }

    private fun extractLyricsBrowseId(root: JSONObject): String {
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs") ?: return ""
        for (i in 0 until tabs.length()) {
            val tabRenderer = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
            val browseId = tabRenderer.optJSONObject("endpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId", "")
                .orEmpty()
            val title = tabRenderer.optString("title", "")
            if (browseId.startsWith("MPLYt") || title.equals("Lyrics", ignoreCase = true)) {
                return browseId
            }
        }
        return ""
    }

    private fun extractLyricsFromBrowse(root: JSONObject): Pair<String, Boolean>? {
        val contents = root.optJSONObject("contents")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return null

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            // Synced lyrics renderer
            val timed = item.optJSONObject("musicTimedLyricsRenderer")
            if (timed != null) {
                val dataArr = timed.optJSONArray("timedLyricsData")
                if (dataArr != null && dataArr.length() > 0) {
                    val lines = ArrayList<Pair<Long, String>>(dataArr.length())
                    for (j in 0 until dataArr.length()) {
                        val row = dataArr.optJSONObject(j) ?: continue
                        val lineText = row.optString("lyricLine", "").trim()
                        val startMs = row.optJSONObject("cueRange")
                            ?.optString("startTimeMilliseconds", "")
                            ?.toLongOrNull()
                            ?: row.optJSONObject("cueRange")?.optLong("startTimeMilliseconds", -1L)
                            ?: -1L
                        if (lineText.isNotBlank() && startMs >= 0L) {
                            lines.add(startMs to lineText)
                        }
                    }
                    val lrc = LyricsParsingHelpers.convertTimedLinesToLrc(lines)
                    if (lrc.isNotBlank()) return lrc to true
                }
            }
            // Plain description shelf renderer
            val shelf = item.optJSONObject("musicDescriptionShelfRenderer")
            if (shelf != null) {
                val runs = shelf.optJSONObject("description")?.optJSONArray("runs")
                if (runs != null) {
                    val sb = StringBuilder()
                    for (j in 0 until runs.length()) {
                        sb.append(runs.optJSONObject(j)?.optString("text", "").orEmpty())
                    }
                    val text = sb.toString().trim()
                    if (text.isNotBlank()) return text to false
                }
            }
        }
        return null
    }
}

/**
 * 8. YouTube Manual TimedText Captions (`https://www.youtube.com/api/timedtext`):
 *    Fetches non-ASR official song subtitle/lyrics tracks (`fmt=json3`) when available.
 */
internal class YoutubeTimedTextLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://www.youtube.com",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "yt_timedtext"
    override val displayName: String = "YouTube Captions"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override fun supportsInput(metadata: NormalizedLyricsMetadata): Boolean =
        metadata.youtubeVideoId.isNotBlank()

    private val trackTagRegex = Regex("""<track\b([^>]+)/?>""", RegexOption.IGNORE_CASE)
    private val langRegex = Regex("""\blang_code\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val kindRegex = Regex("""\bkind\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val nameRegex = Regex("""\bname\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val cueNoiseRegex = Regex("""^\[(?:music|applause|cheering|laughter|instrumental|intro)\]$""", RegexOption.IGNORE_CASE)

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val videoId = metadata.youtubeVideoId
        if (videoId.isBlank()) return LyricsProviderResult()

        return try {
            withTimeoutOrNull(timeoutMs) {
                var lastStatus = 0
                var retryMs = 0L
                val listUrl = "$baseUrl/api/timedtext?type=list&v=${LyricsParsingHelpers.urlEncode(videoId)}"
                val listReq = Request.Builder().url(listUrl).header("User-Agent", DEFAULT_LYRICS_USER_AGENT).build()

                val chosenTrack = clientProvider().executeCancellable(listReq) { resp ->
                    lastStatus = resp.code
                    val r = rateLimitTracker.parseRetryAfterMs(resp)
                    if (r > 0L) {
                        retryMs = r
                        return@executeCancellable null
                    }
                    if (!resp.isSuccessful) return@executeCancellable null
                    pickBestManualTrack(resp.body?.string().orEmpty())
                }
                if (retryMs > 0L) return@withTimeoutOrNull LyricsProviderResult(retryAfterMs = retryMs, httpStatus = lastStatus)
                if (chosenTrack == null) return@withTimeoutOrNull LyricsProviderResult(httpStatus = lastStatus)

                val (lang, name) = chosenTrack
                val nameParam = if (name.isNotBlank()) "&name=${LyricsParsingHelpers.urlEncode(name)}" else ""
                val jsonUrl = "$baseUrl/api/timedtext?lang=${LyricsParsingHelpers.urlEncode(lang)}$nameParam&v=${LyricsParsingHelpers.urlEncode(videoId)}&fmt=json3"
                val jsonReq = Request.Builder().url(jsonUrl).header("User-Agent", DEFAULT_LYRICS_USER_AGENT).build()

                clientProvider().executeCancellable(jsonReq) { resp ->
                    lastStatus = resp.code
                    val r = rateLimitTracker.parseRetryAfterMs(resp)
                    if (r > 0L) return@executeCancellable LyricsProviderResult(retryAfterMs = r, httpStatus = lastStatus)
                    if (!resp.isSuccessful) return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)
                    val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                    if (jsonStr.isEmpty()) return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)

                    val events = JSONObject(jsonStr).optJSONArray("events")
                        ?: return@executeCancellable LyricsProviderResult(httpStatus = lastStatus)
                    val lines = ArrayList<Pair<Long, String>>(events.length())
                    for (i in 0 until events.length()) {
                        val ev = events.optJSONObject(i) ?: continue
                        val startMs = ev.optLong("tStartMs", -1L)
                        if (startMs < 0L) continue
                        val segs = ev.optJSONArray("segs") ?: continue
                        val lineSb = StringBuilder()
                        for (s in 0 until segs.length()) {
                            lineSb.append(segs.optJSONObject(s)?.optString("utf8", "").orEmpty())
                        }
                        val line = lineSb.toString().replace('\n', ' ').trim()
                        if (line.isBlank() || cueNoiseRegex.matches(line)) continue
                        lines.add(startMs to line)
                    }
                    val lrc = LyricsParsingHelpers.convertTimedLinesToLrc(lines)
                    if (lrc.isBlank()) {
                        LyricsProviderResult(httpStatus = lastStatus)
                    } else {
                        LyricsProviderResult(
                            candidates = listOf(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = metadata.cleanTitle,
                                    matchedArtist = metadata.primaryArtist,
                                    matchedDurationSec = metadata.durationSeconds,
                                    rawLyrics = lrc,
                                    isSynced = true,
                                    hasTrackMetadata = false
                                )
                            ),
                            httpStatus = lastStatus
                        )
                    }
                }
            } ?: LyricsProviderResult(error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("YoutubeTimedText", "TimedText error: ${t.message}")
            LyricsProviderResult(error = t.message.orEmpty())
        }
    }

    private fun pickBestManualTrack(xml: String): Pair<String, String>? {
        val candidates = ArrayList<Triple<String, String, Int>>()
        for (match in trackTagRegex.findAll(xml)) {
            val attrs = match.groupValues[1]
            val kind = kindRegex.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            // Skip noisy auto-generated speech recognition captions
            if (kind.equals("asr", ignoreCase = true)) continue
            val lang = langRegex.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            if (lang.isBlank()) continue
            val name = nameRegex.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            val score = when {
                lang.equals("en", ignoreCase = true) || lang.startsWith("en-", ignoreCase = true) -> 3
                name.contains("lyric", ignoreCase = true) -> 4
                else -> 1
            }
            candidates.add(Triple(lang, name, score))
        }
        val best = candidates.maxByOrNull { it.third } ?: return null
        return best.first to best.second
    }
}

/**
 * 9. Kuwo Music (`https://www.kuwo.cn` / `https://m.kuwo.cn`):
 *    Open Asian/Global catalog with synced `lrclist` timestamps.
 */
internal class KuwoLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val searchBaseUrl: String = "https://www.kuwo.cn",
    private val lyricBaseUrl: String = "https://m.kuwo.cn",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "kuwo"
    override val displayName: String = "Kuwo Music"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(4)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val sUrl = "$searchBaseUrl/api/www/search/searchMusicBykeyWord?key=${LyricsParsingHelpers.urlEncode(kw)}&pn=1&rn=5"
                    val sReq = Request.Builder()
                        .url(sUrl)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Referer", "https://www.kuwo.cn/")
                        .header("csrf", "OBS123")
                        .header("Cookie", "kw_token=OBS123")
                        .build()

                    val list = clientProvider().executeCancellable(sReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                        if (jsonStr.isEmpty()) return@executeCancellable null
                        JSONObject(jsonStr).optJSONObject("data")?.optJSONArray("list")
                    }
                    if (retryMs > 0L) break
                    if (list == null || list.length() == 0) continue

                    for (i in 0 until list.length().coerceAtMost(3)) {
                        val item = list.optJSONObject(i) ?: continue
                        val rid = item.optString("rid", "").ifBlank {
                            item.optLong("rid", 0L).takeIf { it > 0L }?.toString().orEmpty()
                        }
                        if (rid.isBlank()) continue
                        val mTitle = LyricsParsingHelpers.decodeBasicHtmlEntities(item.optString("name", ""))
                        val mArtist = LyricsParsingHelpers.decodeBasicHtmlEntities(item.optString("artist", ""))
                        val mAlbum = LyricsParsingHelpers.decodeBasicHtmlEntities(item.optString("album", ""))
                        val mDur = item.optInt("duration", 0).coerceAtLeast(0)

                        val lUrl = "$lyricBaseUrl/newh5/singles/songinfoandlrc?musicId=$rid&httpsStatus=1&reqId=1"
                        val lReq = Request.Builder()
                            .url(lUrl)
                            .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                            .header("Referer", "https://m.kuwo.cn/")
                            .build()

                        val lrc = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            val lJson = LyricsParsingHelpers.extractJsonObjectSubstring(lResp.body?.string().orEmpty())
                            if (lJson.isEmpty()) return@executeCancellable ""
                            val lrcList = JSONObject(lJson).optJSONObject("data")?.optJSONArray("lrclist")
                                ?: return@executeCancellable ""
                            val timed = ArrayList<Pair<Long, String>>(lrcList.length())
                            for (j in 0 until lrcList.length()) {
                                val row = lrcList.optJSONObject(j) ?: continue
                                val text = row.optString("lineLyric", "").trim()
                                val timeSec = row.optString("time", "").toDoubleOrNull()
                                    ?: row.optDouble("time", -1.0)
                                if (text.isNotBlank() && timeSec >= 0.0) {
                                    timed.add((timeSec * 1000.0).toLong() to text)
                                }
                            }
                            LyricsParsingHelpers.convertTimedLinesToLrc(timed)
                        }
                        if (retryMs > 0L) break
                        if (lrc.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = mTitle.ifBlank { q.title },
                                    matchedArtist = mArtist.ifBlank { q.artist },
                                    matchedAlbum = mAlbum,
                                    matchedDurationSec = mDur,
                                    rawLyrics = lrc,
                                    isSynced = true
                                )
                            )
                        }
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("KuwoLyricsProvider", "Kuwo error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

/**
 * 10. Migu Music (`https://pd.musicapp.migu.cn`):
 *     Public catalog search + HTTPS `.lrc` lyric file retrieval.
 */
internal class MiguLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://pd.musicapp.migu.cn",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "migu"
    override val displayName: String = "Migu Music"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(4)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val sUrl = "$baseUrl/MIGUM3.0/v1.0/content/search_all.do?ua=Android_migu&version=5.0.1" +
                        "&text=${LyricsParsingHelpers.urlEncode(kw)}&pageNo=1&pageSize=5&searchSwitch=%7B%22song%22%3A1%7D"
                    val sReq = Request.Builder()
                        .url(sUrl)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Referer", "https://music.migu.cn/")
                        .build()

                    val songs = clientProvider().executeCancellable(sReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                        if (jsonStr.isEmpty()) return@executeCancellable null
                        JSONObject(jsonStr).optJSONObject("songResultData")?.optJSONArray("result")
                    }
                    if (retryMs > 0L) break
                    if (songs == null || songs.length() == 0) continue

                    for (i in 0 until songs.length().coerceAtMost(3)) {
                        val song = songs.optJSONObject(i) ?: continue
                        val rawLyricUrl = song.optString("lyricUrl", "").trim()
                        if (rawLyricUrl.isBlank()) continue
                        val lUrl = LyricsParsingHelpers.upgradeUrlToHttps(rawLyricUrl)
                        val mTitle = song.optString("name", "")
                        val singersArr = song.optJSONArray("singers")
                        val mArtist = buildList {
                            if (singersArr != null) {
                                for (sIdx in 0 until singersArr.length()) {
                                    singersArr.optJSONObject(sIdx)?.optString("name", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }
                        }.joinToString(", ")
                        val mAlbum = song.optJSONArray("albums")?.optJSONObject(0)?.optString("name", "").orEmpty()

                        val lReq = Request.Builder().url(lUrl).header("User-Agent", DEFAULT_LYRICS_USER_AGENT).build()
                        val lrcText = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            lResp.body?.string().orEmpty().trim()
                        }
                        if (retryMs > 0L) break
                        if (lrcText.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = mTitle.ifBlank { q.title },
                                    matchedArtist = mArtist.ifBlank { q.artist },
                                    matchedAlbum = mAlbum,
                                    rawLyrics = lrcText,
                                    isSynced = lrcText.contains("[")
                                )
                            )
                        }
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("MiguLyricsProvider", "Migu error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

/**
 * 11. LoloLyrics Public API (`https://api.lololyrics.com`):
 *     Free community XML lyrics lookup service covering electronic, pop, anime, and rock tracks.
 */
internal class LoloLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.lololyrics.com",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "lololyrics"
    override val displayName: String = "LoloLyrics"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.filter { it.artist.isNotBlank() }.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val url = "$baseUrl/0.5/getLyric?artist=${LyricsParsingHelpers.urlEncode(q.artist)}&track=${LyricsParsingHelpers.urlEncode(q.title)}"
                    val req = Request.Builder().url(url).header("User-Agent", LrclibLyricsProvider.AUVELIS_USER_AGENT).build()

                    val parsed = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val xml = resp.body?.string().orEmpty()
                        val status = LyricsParsingHelpers.extractXmlTag(xml, "status")
                        if (!status.equals("OK", ignoreCase = true) && !status.equals("Found", ignoreCase = true)) {
                            return@executeCancellable null
                        }
                        val responseText = LyricsParsingHelpers.extractXmlTag(xml, "response")
                        if (responseText.isBlank()) return@executeCancellable null
                        val retArtist = LyricsParsingHelpers.extractXmlTag(xml, "artist").ifBlank { q.artist }
                        val retTrack = LyricsParsingHelpers.extractXmlTag(xml, "track").ifBlank { q.title }
                        val hasMeta = xml.contains("<artist>") || xml.contains("<track>")
                        Triple(retTrack, retArtist, responseText to hasMeta)
                    }
                    if (retryMs > 0L) break
                    if (parsed != null) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = parsed.first,
                                matchedArtist = parsed.second,
                                rawLyrics = parsed.third.first,
                                isSynced = false,
                                hasTrackMetadata = parsed.third.second
                            )
                        )
                        break
                    }
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("LoloLyricsProvider", "LoloLyrics error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

/**
 * 12. Gaana Public Catalog Lyrics (`https://gaana.com/apiv2`):
 *     Covers Bollywood, Punjabi, Indie, Tamil, Telugu, and South Asian releases alongside JioSaavn.
 */
internal class GaanaLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://gaana.com",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "gaana"
    override val displayName: String = "Gaana"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(3)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val sUrl = "$baseUrl/apiv2?type=search&subtype=search_song&key=${LyricsParsingHelpers.urlEncode(kw)}"
                    val sReq = Request.Builder()
                        .url(sUrl)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Referer", "https://gaana.com/")
                        .build()

                    val tracks = clientProvider().executeCancellable(sReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                        if (jsonStr.isEmpty()) return@executeCancellable null
                        val obj = JSONObject(jsonStr)
                        obj.optJSONArray("gr")?.optJSONObject(0)?.optJSONArray("gd") ?: obj.optJSONArray("tracks")
                    }
                    if (retryMs > 0L) break
                    if (tracks == null || tracks.length() == 0) continue

                    for (i in 0 until tracks.length().coerceAtMost(3)) {
                        val item = tracks.optJSONObject(i) ?: continue
                        val seokey = item.optString("seokey", "")
                        val trackId = item.optString("iid", "").ifBlank { item.optString("track_id", "") }
                        if (seokey.isBlank() && trackId.isBlank()) continue

                        val detailUrl = if (seokey.isNotBlank()) {
                            "$baseUrl/apiv2?type=song&subtype=song_detail&seokey=${LyricsParsingHelpers.urlEncode(seokey)}"
                        } else {
                            "$baseUrl/apiv2?type=song&subtype=song_detail&track_id=${LyricsParsingHelpers.urlEncode(trackId)}"
                        }
                        val dReq = Request.Builder()
                            .url(detailUrl)
                            .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                            .header("Referer", "https://gaana.com/")
                            .build()

                        val found = clientProvider().executeCancellable(dReq) { dResp ->
                            lastStatus = dResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(dResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable null
                            }
                            if (!dResp.isSuccessful) return@executeCancellable null
                            val dStr = LyricsParsingHelpers.extractJsonObjectSubstring(dResp.body?.string().orEmpty())
                            if (dStr.isEmpty()) return@executeCancellable null
                            val dObj = JSONObject(dStr)
                            val trackObj = dObj.optJSONArray("tracks")?.optJSONObject(0) ?: dObj
                            val rawLyrics = trackObj.optString("lyrics", "").trim()
                            if (rawLyrics.isBlank() || rawLyrics.equals("null", ignoreCase = true)) {
                                return@executeCancellable null
                            }
                            val mTitle = LyricsParsingHelpers.decodeBasicHtmlEntities(
                                trackObj.optString("track_title", "").ifBlank { item.optString("ti", "") }
                            )
                            val mAlbum = LyricsParsingHelpers.decodeBasicHtmlEntities(
                                trackObj.optString("album_title", "").ifBlank { item.optString("al", "") }
                            )
                            val artistArr = trackObj.optJSONArray("artist")
                            val mArtist = buildList {
                                if (artistArr != null) {
                                    for (aIdx in 0 until artistArr.length()) {
                                        artistArr.optJSONObject(aIdx)?.optString("name", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                                    }
                                }
                            }.joinToString(", ").ifBlank { item.optString("sti", "") }
                            val dur = trackObj.optInt("duration", 0).coerceAtLeast(0)
                            val cleanText = LyricsParsingHelpers.decodeBasicHtmlEntities(
                                rawLyrics.replace("<br>", "\n", ignoreCase = true)
                                    .replace("<br/>", "\n", ignoreCase = true)
                                    .replace("<br />", "\n", ignoreCase = true)
                            )
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = mTitle.ifBlank { q.title },
                                matchedArtist = mArtist.ifBlank { q.artist },
                                matchedAlbum = mAlbum,
                                matchedDurationSec = dur,
                                rawLyrics = cleanText,
                                isSynced = false
                            )
                        }
                        if (retryMs > 0L) break
                        if (found != null) candidates.add(found)
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("GaanaLyricsProvider", "Gaana error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}
