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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1. SimpMusic Community Lyrics API (`https://api-lyrics.simpmusic.org`):
 *    Open-source lyrics API indexed by YouTube video ID and searchable by title/artist.
 */
internal class SimpMusicLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api-lyrics.simpmusic.org",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "simpmusic"
    override val displayName: String = "SimpMusic"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        if (queries.isEmpty() && metadata.youtubeVideoId.isBlank()) return LyricsProviderResult()
        val candidates = ArrayList<LyricsCandidate>(6)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                if (metadata.youtubeVideoId.isNotBlank()) {
                    val directUrl = "$baseUrl/v1/${LyricsParsingHelpers.urlEncodePathSegment(metadata.youtubeVideoId)}"
                    val (status, retry, arr) = fetchDataArray(directUrl)
                    if (status != 0) lastStatus = status
                    if (retry > 0L) {
                        retryMs = retry
                    } else if (arr != null) {
                        parseItems(arr, candidates)
                    }
                }

                if (retryMs == 0L && candidates.none { it.isSynced }) {
                    for (q in queries.take(2)) {
                        val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                        val searchUrl = "$baseUrl/v1/search?q=${LyricsParsingHelpers.urlEncode(kw)}"
                        val (status, retry, arr) = fetchDataArray(searchUrl)
                        if (status != 0) lastStatus = status
                        if (retry > 0L) {
                            retryMs = retry
                            break
                        }
                        if (arr != null) {
                            parseItems(arr, candidates)
                            if (candidates.isNotEmpty()) break
                        }
                    }
                }

                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("SimpMusicLyricsProvider", "SimpMusic error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private suspend fun fetchDataArray(url: String): Triple<Int, Long, JSONArray?> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", LrclibLyricsProvider.AUVELIS_USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return clientProvider().executeCancellable(req) { resp ->
            val r = rateLimitTracker.parseRetryAfterMs(resp)
            if (r > 0L) return@executeCancellable Triple(resp.code, r, null)
            if (!resp.isSuccessful) return@executeCancellable Triple(resp.code, 0L, null)
            val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
            if (jsonStr.isEmpty()) return@executeCancellable Triple(resp.code, 0L, null)
            val obj = JSONObject(jsonStr)
            if (obj.optBoolean("error", false) || obj.optString("type") == "error") {
                return@executeCancellable Triple(resp.code, 0L, null)
            }
            Triple(resp.code, 0L, obj.optJSONArray("data"))
        }
    }

    private fun parseItems(arr: JSONArray, out: MutableList<LyricsCandidate>) {
        val limit = arr.length().coerceAtMost(6)
        for (i in 0 until limit) {
            val item = arr.optJSONObject(i) ?: continue
            val mTitle = item.optString("songTitle", "").ifBlank { item.optString("title", "") }
            val mArtist = item.optString("artistName", "").ifBlank { item.optString("artist", "") }
            val mAlbum = item.optString("albumName", "")
            val dur = item.optInt("duration", 0).coerceAtLeast(0)

            val synced = item.optString("syncedLyrics", "").takeUnless { it == "null" }.orEmpty()
            if (synced.isNotBlank()) {
                out.add(
                    LyricsCandidate(
                        providerId = providerId,
                        matchedTitle = mTitle,
                        matchedArtist = mArtist,
                        matchedAlbum = mAlbum,
                        matchedDurationSec = dur,
                        rawLyrics = synced,
                        isSynced = true
                    )
                )
            }
            val plain = item.optString("plainLyrics", "").takeUnless { it == "null" }.orEmpty()
            if (plain.isNotBlank()) {
                out.add(
                    LyricsCandidate(
                        providerId = providerId,
                        matchedTitle = mTitle,
                        matchedArtist = mArtist,
                        matchedAlbum = mAlbum,
                        matchedDurationSec = dur,
                        rawLyrics = plain,
                        isSynced = false
                    )
                )
            }
        }
    }
}

/**
 * 2. Karalyr (`https://karalyr.com`):
 *    Open LRCLIB-compatible synchronized & karaoke lyrics repository.
 */
internal class KaralyrLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://karalyr.com",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "karalyr"
    override val displayName: String = "Karalyr"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val delegate = LrclibLyricsProvider(
            clientProvider = clientProvider,
            rateLimitTracker = rateLimitTracker,
            baseUrl = baseUrl,
            timeoutMs = timeoutMs
        )
        val rawResult = delegate.search(metadata, queries.take(3))
        if (rawResult.candidates.isEmpty()) return rawResult
        return rawResult.copy(
            candidates = rawResult.candidates.map { it.copy(providerId = providerId) }
        )
    }
}

/**
 * 3. Better Lyrics Open API (`https://lyrics-api.boidu.dev`):
 *    Serves word/line-synced JSON & TTML lyrics paired with track metadata.
 */
internal class BetterLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lyrics-api.boidu.dev",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "betterlyrics"
    override val displayName: String = "BetterLyrics"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.filter { it.artist.isNotBlank() }.take(3)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(4)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val durPart = if (metadata.durationSeconds > 0) "&d=${metadata.durationSeconds}" else ""
                    val albPart = if (q.album.isNotBlank()) "&al=${LyricsParsingHelpers.urlEncode(q.album)}" else ""
                    val url = "$baseUrl/getLyrics?s=${LyricsParsingHelpers.urlEncode(q.title)}" +
                        "&a=${LyricsParsingHelpers.urlEncode(q.artist)}$albPart$durPart"
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", LrclibLyricsProvider.AUVELIS_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()

                    val parsed = clientProvider().executeCancellable(req) { resp ->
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
                        if (obj.optBoolean("error", false)) return@executeCancellable null

                        val ttmlRaw = obj.optString("ttml", "").takeUnless { it == "null" }.orEmpty()
                        if (ttmlRaw.contains("<p", ignoreCase = true)) {
                            val (synced, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(ttmlRaw)
                            if (synced.isNotBlank()) return@executeCancellable Triple(synced, true, obj)
                            if (plain.isNotBlank()) return@executeCancellable Triple(plain, false, obj)
                        }

                        val linesArr = obj.optJSONArray("lines")
                        if (linesArr != null && linesArr.length() > 0) {
                            val timed = ArrayList<Pair<Long, String>>(linesArr.length())
                            val plainSb = StringBuilder()
                            for (i in 0 until linesArr.length()) {
                                val line = linesArr.optJSONObject(i) ?: continue
                                val words = line.optString("words", "")
                                    .ifBlank { line.optString("text", "") }
                                    .trim()
                                if (words.isBlank()) continue
                                val startMs = line.optString("startTimeMs", "").toLongOrNull()
                                    ?: line.optLong("startTimeMs", -1L).takeIf { it >= 0L }
                                if (startMs != null && startMs >= 0L) {
                                    timed.add(startMs to words)
                                }
                                if (plainSb.isNotEmpty()) plainSb.append('\n')
                                plainSb.append(words)
                            }
                            val syncedLrc = LyricsParsingHelpers.convertTimedLinesToLrc(timed)
                            if (syncedLrc.isNotBlank()) {
                                return@executeCancellable Triple(syncedLrc, true, obj)
                            }
                            if (plainSb.isNotEmpty()) {
                                return@executeCancellable Triple(plainSb.toString(), false, obj)
                            }
                        }
                        null
                    }
                    if (retryMs > 0L) break
                    if (parsed != null) {
                        val (rawLyrics, isSynced, obj) = parsed
                        val retTitle = obj.optString("track", "").ifBlank { obj.optString("title", "") }.ifBlank { q.title }
                        val retArtist = obj.optString("artist", "").ifBlank { q.artist }
                        val hasMeta = obj.has("track") || obj.has("title") || obj.has("artist")
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = retTitle,
                                matchedArtist = retArtist,
                                matchedAlbum = obj.optString("album", ""),
                                matchedDurationSec = obj.optInt("duration", 0).coerceAtLeast(0),
                                rawLyrics = rawLyrics,
                                isSynced = isSynced,
                                hasTrackMetadata = hasMeta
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
            LyricsLogger.d("BetterLyricsProvider", "BetterLyrics error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

/**
 * 4. Unison Crowdsourced Synced Lyrics (`https://unison.betterlyrics.org`):
 *    Open crowdsourced TTML rich-synced lyrics indexed by YouTube video ID.
 */
internal class UnisonLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://unison.betterlyrics.org",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "unison"
    override val displayName: String = "Unison"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override fun supportsInput(metadata: NormalizedLyricsMetadata): Boolean =
        metadata.youtubeVideoId.isNotBlank()

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val videoId = metadata.youtubeVideoId
        if (videoId.isBlank()) return LyricsProviderResult()

        return try {
            withTimeoutOrNull(timeoutMs) {
                val url = "$baseUrl/lyrics?v=${LyricsParsingHelpers.urlEncode(videoId)}"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", LrclibLyricsProvider.AUVELIS_USER_AGENT)
                    .header("Accept", "application/json")
                    .build()

                clientProvider().executeCancellable(req) { resp ->
                    val r = rateLimitTracker.parseRetryAfterMs(resp)
                    if (r > 0L) return@executeCancellable LyricsProviderResult(retryAfterMs = r, httpStatus = resp.code)
                    if (!resp.isSuccessful) return@executeCancellable LyricsProviderResult(httpStatus = resp.code)
                    val jsonStr = LyricsParsingHelpers.extractJsonObjectSubstring(resp.body?.string().orEmpty())
                    if (jsonStr.isEmpty()) return@executeCancellable LyricsProviderResult(httpStatus = resp.code)

                    val root = JSONObject(jsonStr)
                    if (!root.optBoolean("success", false)) {
                        return@executeCancellable LyricsProviderResult(httpStatus = resp.code)
                    }
                    val data = root.optJSONObject("data")
                        ?: return@executeCancellable LyricsProviderResult(httpStatus = resp.code)
                    val rawPayload = data.optString("lyrics", "").trim()
                    if (rawPayload.isBlank()) return@executeCancellable LyricsProviderResult(httpStatus = resp.code)

                    val format = data.optString("format", "").lowercase()
                    val (lyricsText, isSynced) = if (format == "ttml" || rawPayload.contains("<tt", ignoreCase = true)) {
                        val (synced, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(rawPayload)
                        if (synced.isNotBlank()) synced to true else plain to false
                    } else {
                        rawPayload to rawPayload.contains("[")
                    }

                    if (lyricsText.isBlank()) {
                        return@executeCancellable LyricsProviderResult(httpStatus = resp.code)
                    }

                    val matchedTitle = data.optString("song", "").ifBlank { metadata.cleanTitle }
                    val matchedArtist = data.optString("artist", "").ifBlank { metadata.primaryArtist }
                    val matchedAlbum = data.optString("album", "")
                    val matchedIsrc = data.optString("isrc", "")
                    LyricsProviderResult(
                        candidates = listOf(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = matchedTitle,
                                matchedArtist = matchedArtist,
                                matchedAlbum = matchedAlbum,
                                matchedIsrc = matchedIsrc,
                                rawLyrics = lyricsText,
                                isSynced = isSynced,
                                hasTrackMetadata = data.has("song") || data.has("artist")
                            )
                        ),
                        httpStatus = resp.code
                    )
                }
            } ?: LyricsProviderResult(error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("UnisonLyricsProvider", "Unison error: ${t.message}")
            LyricsProviderResult(error = t.message.orEmpty())
        }
    }
}

/**
 * 5. Paxsenix Public Lyrics API (`https://lyrics.paxsenix.org`):
 *    Searches & resolves Apple-Music-formatted synchronized lyrics without API keys.
 */
internal class PaxsenixLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lyrics.paxsenix.org",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "paxsenix"
    override val displayName: String = "Paxsenix"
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
                    val searchUrl = "$baseUrl/apple-music/search?q=${LyricsParsingHelpers.urlEncode(kw)}"
                    val searchReq = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .build()

                    val items = clientProvider().executeCancellable(searchReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty().trim()
                        val arrStr = LyricsParsingHelpers.extractJsonArraySubstring(body)
                        if (arrStr.isNotEmpty()) {
                            JSONArray(arrStr)
                        } else {
                            val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(body)
                            if (objStr.isNotEmpty()) {
                                val root = JSONObject(objStr)
                                root.optJSONArray("results") ?: root.optJSONArray("data")
                            } else null
                        }
                    }
                    if (retryMs > 0L) break
                    if (items == null || items.length() == 0) continue

                    for (i in 0 until items.length().coerceAtMost(3)) {
                        val hit = items.optJSONObject(i) ?: continue
                        val id = hit.optString("id", "").ifBlank { hit.optLong("id", 0L).takeIf { it > 0L }?.toString().orEmpty() }
                        if (id.isBlank()) continue
                        val mTitle = hit.optString("songName", "").ifBlank { hit.optString("trackName", "").ifBlank { hit.optString("name", "") } }
                        val mArtist = hit.optString("artistName", "").ifBlank { hit.optString("artist", "") }
                        val mAlbum = hit.optString("albumName", "")
                        val mDurSec = (hit.optLong("durationInMillis", 0L) / 1000L).toInt().coerceAtLeast(0)
                            .let { if (it > 0) it else hit.optInt("duration", 0).coerceAtLeast(0) }

                        val lUrl = "$baseUrl/apple-music/lyrics?id=${LyricsParsingHelpers.urlEncode(id)}&v=2"
                        val lReq = Request.Builder().url(lUrl).header("User-Agent", DEFAULT_LYRICS_USER_AGENT).build()
                        var lrc = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            parsePaxsenixPayload(lResp.body?.string().orEmpty())
                        }
                        if (lrc.isBlank() && retryMs == 0L) {
                            // Zarz-LRC fallback (Mornye parity) when Paxsenix has no hit.
                            val zarzUrl = "https://api.zarz.moe/apple-music/lyrics?id=${LyricsParsingHelpers.urlEncode(id)}"
                            val zarzReq = Request.Builder().url(zarzUrl).header("User-Agent", DEFAULT_LYRICS_USER_AGENT).build()
                            val zarzLrc = clientProvider().executeCancellable(zarzReq) { zResp ->
                                lastStatus = zResp.code
                                val r = rateLimitTracker.parseRetryAfterMs(zResp)
                                if (r > 0L) {
                                    retryMs = r
                                    return@executeCancellable ""
                                }
                                if (!zResp.isSuccessful) return@executeCancellable ""
                                parseZarzLrcPayload(zResp.body?.string().orEmpty())
                            }
                            if (zarzLrc.isNotBlank()) lrc = zarzLrc
                        }
                        if (retryMs > 0L) break
                        if (lrc.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = mTitle.ifBlank { q.title },
                                    matchedArtist = mArtist.ifBlank { q.artist },
                                    matchedAlbum = mAlbum,
                                    matchedDurationSec = mDurSec,
                                    rawLyrics = lrc,
                                    isSynced = lrc.contains("[")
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
            LyricsLogger.d("PaxsenixLyricsProvider", "Paxsenix error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private fun parsePaxsenixPayload(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val linesArray: JSONArray? = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(trimmed)
            if (objStr.isEmpty()) return ""
            val obj = JSONObject(objStr)
            if (obj.optBoolean("error", false)) return ""
            val ttml = obj.optString("ttml", "").takeUnless { it == "null" }.orEmpty()
            if (ttml.contains("<p", ignoreCase = true)) {
                val (synced, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(ttml)
                return synced.ifBlank { plain }
            }
            obj.optJSONArray("content") ?: obj.optJSONArray("lyrics")
        }
        if (linesArray == null || linesArray.length() == 0) return ""
        val timed = ArrayList<Pair<Long, String>>(linesArray.length())
        for (i in 0 until linesArray.length()) {
            val item = linesArray.optJSONObject(i) ?: continue
            val text = item.optString("words", "").ifBlank { item.optString("text", "") }.trim()
            if (text.isBlank()) continue
            val ms = when {
                item.has("timestamp") -> item.optLong("timestamp", -1L)
                item.has("startTimeMs") -> item.optLong("startTimeMs", -1L)
                item.has("startTime") -> LyricsParsingHelpers.parseTtmlTimestampMs(item.optString("startTime", "")) ?: -1L
                else -> -1L
            }
            if (ms >= 0L) timed.add(ms to text)
        }
        return LyricsParsingHelpers.convertTimedLinesToLrc(timed)
    }
    private fun parseZarzLrcPayload(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(trimmed)
        if (objStr.isEmpty()) return trimmed.takeUnless { it.startsWith("<") }.orEmpty()
        val obj = runCatching { JSONObject(objStr) }.getOrNull() ?: return ""
        if (obj.optBoolean("error", false)) return ""
        val elrc = obj.optString("elrc", "")
            .ifBlank { obj.optString("elrcMultiPerson", "") }
            .ifBlank { obj.optString("elrc_multi_person", "") }
            .trim()
        if (elrc.isNotBlank()) return elrc
        val ttml = obj.optString("ttmlContent", "").ifBlank { obj.optString("ttml", "") }
            .takeUnless { it == "null" }.orEmpty()
        if (ttml.contains("<p", ignoreCase = true)) {
            val (synced, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(ttml)
            return synced.ifBlank { plain }
        }
        val plain = obj.optString("plain", "").trim()
        if (plain.isNotBlank()) return plain
        return parsePaxsenixPayload(trimmed)
    }
}

/**
 * 6. Textyl Free Timestamped Lyrics API (`https://api.textyl.co`):
 *    Open public JSON array endpoint returning second offsets and lyric lines.
 */
internal class TextylLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.textyl.co",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "textyl"
    override val displayName: String = "Textyl"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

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
                    val kw = "${q.artist} ${q.title}"
                    val url = "$baseUrl/api/lyrics?q=${LyricsParsingHelpers.urlEncode(kw)}"
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .build()

                    val lrc = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable ""
                        }
                        if (!resp.isSuccessful) return@executeCancellable ""
                        val arrStr = LyricsParsingHelpers.extractJsonArraySubstring(resp.body?.string().orEmpty())
                        if (arrStr.isEmpty()) return@executeCancellable ""
                        val arr = JSONArray(arrStr)
                        val timed = ArrayList<Pair<Long, String>>(arr.length())
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val text = obj.optString("lyrics", "").trim()
                            if (text.isBlank()) continue
                            val sec = when {
                                obj.has("seconds") -> obj.optDouble("seconds", -1.0)
                                obj.has("sec") -> obj.optDouble("sec", -1.0)
                                else -> -1.0
                            }
                            if (sec >= 0.0) {
                                timed.add((sec * 1000.0).toLong() to text)
                            }
                        }
                        LyricsParsingHelpers.convertTimedLinesToLrc(timed)
                    }
                    if (retryMs > 0L) break
                    if (lrc.isNotBlank()) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = q.title,
                                matchedArtist = q.artist,
                                rawLyrics = lrc,
                                isSynced = true,
                                hasTrackMetadata = false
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
            LyricsLogger.d("TextylLyricsProvider", "Textyl error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}
