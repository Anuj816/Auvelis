package com.anuj.obsidian.data.remote.lyrics.providers

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.executeCancellable
import com.anuj.obsidian.data.remote.lyrics.DEFAULT_LYRICS_USER_AGENT
import com.anuj.obsidian.data.remote.lyrics.LyricsCandidate
import com.anuj.obsidian.data.remote.lyrics.LyricsLogger
import com.anuj.obsidian.data.remote.lyrics.LyricsMatchVerifier
import com.anuj.obsidian.data.remote.lyrics.LyricsMetadataNormalizer
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderClient
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderResult
import com.anuj.obsidian.data.remote.lyrics.LyricsSearchQuery
import com.anuj.obsidian.data.remote.lyrics.NormalizedLyricsMetadata
import com.anuj.obsidian.data.remote.lyrics.ProviderRateLimitTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Providers ported from the Lyrics Hub Mornye extension
 * (a53hype/lyric-extension) that Auvelis did not yet have as direct sources:
 * AMLL TTML DB (word-timed TTML filed by NetEase id) and LRCMux
 * (word/line timed JSON aggregator). Spicy Lyrics is NOT ported: it needs a
 * Spotify track id plus a user API key, neither of which Auvelis has.
 * BiniLyrics is already covered: LyricsPlusProvider talks to binimum.org.
 */

/** One LRCMux word with its start time. */
internal data class MuxWord(val text: String, val startMs: Long)

/** One LRCMux line plus its word timings (empty when line-level only). */
internal data class MuxLine(val startMs: Long, val text: String, val words: List<MuxWord> = emptyList())

private fun formatWordTimestamp(timeMs: Long): String =
    LyricsParsingHelpers.formatLrcTimestamp(timeMs).replace('[', '<').replace(']', '>')

/**
 * Formats LRCMux lines into synced LRC (word tags when timings exist, plain
 * text when every line is untimed). Pure JVM so it is unit-testable.
 */
internal fun formatLrcMuxLines(lines: List<MuxLine>): Pair<String, Boolean> {
    val usable = lines
        .map { it.copy(text = it.text.replace(Regex("""\s+"""), " ").trim()) }
        .filter { it.text.isNotBlank() && !it.text.contains("lyrics provided by", ignoreCase = true) }
        .sortedBy { it.startMs }
    if (usable.isEmpty()) return "" to false
    val hasTiming = usable.any { it.startMs > 0L || it.words.any { w -> w.startMs > 0L } }
    if (!hasTiming) {
        return usable.joinToString("\n") { it.text } to false
    }
    val sb = StringBuilder(usable.size * 48)
    var hasWords = false
    for (line in usable) {
        if (sb.isNotEmpty()) sb.append('\n')
        val words = line.words.filter { it.text.isNotBlank() }
        if (words.isNotEmpty()) {
            hasWords = true
            sb.append(LyricsParsingHelpers.formatLrcTimestamp(words.first().startMs))
            for (word in words) {
                sb.append(formatWordTimestamp(word.startMs))
                sb.append(word.text.trim())
                sb.append(' ')
            }
        } else {
            sb.append(LyricsParsingHelpers.formatLrcTimestamp(line.startMs))
            sb.append(line.text)
        }
        // Trim the trailing separator space left by the last word tag.
        while (sb.isNotEmpty() && sb.last() == ' ') sb.deleteCharAt(sb.lastIndex)
    }
    return sb.toString() to hasWords
}

/** True when a word/line text looks KuGou-censored (letter glued to asterisks). */
private val MUX_CENSORED_REGEX = Regex("""\p{L}\*+|\*+\p{L}""")

internal fun muxLooksCensored(lines: List<MuxLine>): Boolean =
    lines.any { MUX_CENSORED_REGEX.containsMatchIn(it.text) || it.words.any { w -> MUX_CENSORED_REGEX.containsMatchIn(w.text) } }

internal class LrcMuxProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.lrcmux.dev/get",
    private val timeoutMs: Long = 6_000L
) : LyricsProviderClient {

    override val providerId: String = "lrcmux"
    override val displayName: String = "LRCMux"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val q = queries.firstOrNull { it.title.isNotBlank() } ?: return LyricsProviderResult()
        val candidates = ArrayList<LyricsCandidate>(1)
        var lastStatus = 0
        var retryMs = 0L
        return try {
            withTimeoutOrNull(timeoutMs) {
                suspend fun request(extraQuery: String): Pair<List<MuxLine>, Boolean>? {
                    val parts = ArrayList<String>(6)
                    parts.add("artist=${LyricsParsingHelpers.urlEncode(q.artist)}")
                    parts.add("title=${LyricsParsingHelpers.urlEncode(q.title)}")
                    parts.add("level=word")
                    parts.add("format=json")
                    if (q.album.isNotBlank()) parts.add("album=${LyricsParsingHelpers.urlEncode(q.album)}")
                    if (metadata.durationSeconds > 0) parts.add("duration=${metadata.durationSeconds}")
                    if (extraQuery.isNotBlank()) parts.add(extraQuery)
                    val url = "$baseUrl?${parts.joinToString("&")}"
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                    return clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (resp.code == 404) return@executeCancellable null
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty().trim()
                        if (!body.startsWith("{")) return@executeCancellable null
                        val obj = runCatching { JSONObject(body) }.getOrNull() ?: return@executeCancellable null
                        if (obj.optBoolean("instrumental", false)) return@executeCancellable null
                        val arr = obj.optJSONArray("lines") ?: return@executeCancellable null
                        val sourceId = obj.optJSONObject("meta")?.optJSONObject("source")?.optString("id", "").orEmpty()
                        val parsed = ArrayList<MuxLine>(arr.length())
                        for (i in 0 until arr.length()) {
                            val lineObj = arr.optJSONObject(i) ?: continue
                            val text = lineObj.optString("text", "")
                            val start = lineObj.optLong("start", 0L)
                            val wordsArr = lineObj.optJSONArray("words")
                            val words = ArrayList<MuxWord>()
                            if (wordsArr != null) {
                                for (w in 0 until wordsArr.length()) {
                                    val wObj = wordsArr.optJSONObject(w) ?: continue
                                    val wText = wObj.optString("text", "")
                                    if (wText.isBlank()) continue
                                    words.add(MuxWord(wText, wObj.optLong("start", 0L)))
                                }
                            }
                            parsed.add(MuxLine(start, text, words))
                        }
                        if (parsed.isEmpty()) null else (parsed to (sourceId == "kugou" && muxLooksCensored(parsed)))
                    }
                }

                var fetched = request("")
                // KuGou censors profanity; an uncensored retry beats asterisks.
                if (retryMs <= 0L && fetched != null && fetched.second) {
                    val alt = request("sources=!kugou")
                    if (alt != null && !muxLooksCensored(alt.first)) fetched = alt
                }
                if (retryMs <= 0L && fetched != null) {
                    val (text, synced) = formatLrcMuxLines(fetched.first)
                    if (text.isNotBlank()) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = q.title,
                                matchedArtist = q.artist,
                                matchedAlbum = q.album,
                                matchedDurationSec = metadata.durationSeconds,
                                matchedIsrc = metadata.isrc,
                                rawLyrics = text,
                                isSynced = synced
                            )
                        )
                    }
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("LrcMuxProvider", "LRCMux error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

internal class AmllTtmlProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val neteaseBaseUrl: String = "https://music.163.com",
    private val ttmlBaseUrl: String = "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/ncm-lyrics",
    private val timeoutMs: Long = 6_000L
) : LyricsProviderClient {

    override val providerId: String = "amllttml"
    override val displayName: String = "AMLL TTML DB"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L
        return try {
            withTimeoutOrNull(timeoutMs) {
                val topQueries = queries.take(2)
                outer@ for (q in topQueries) {
                    if (q.title.isBlank()) continue
                    val keyword = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val enc = URLEncoder.encode(keyword, StandardCharsets.UTF_8.toString())
                    val searchUrl = "$neteaseBaseUrl/api/search/get/web?csrf_token=&hlpretag=&hlposttag=&s=$enc&type=1&offset=0&total=true&limit=6"
                    val req = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                        .header("Referer", "https://music.163.com")
                        .build()
                    val songsJson = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        if (!body.startsWith("{")) return@executeCancellable null
                        JSONObject(body).optJSONObject("result")?.optJSONArray("songs")
                    }
                    if (retryMs > 0L) break
                    if (songsJson == null || songsJson.length() == 0) continue

                    val scoredHits = ArrayList<Triple<Double, Long, Triple<String, String, Int>>>()
                    for (i in 0 until songsJson.length().coerceAtMost(6)) {
                        val sObj = songsJson.optJSONObject(i) ?: continue
                        val id = sObj.optLong("id", 0L)
                        if (id <= 0L) continue
                        val sTitle = sObj.optString("name", "")
                        val artistsArr = sObj.optJSONArray("artists")
                        val artistNames = buildList {
                            if (artistsArr != null) {
                                for (aIdx in 0 until artistsArr.length()) {
                                    artistsArr.optJSONObject(aIdx)?.optString("name", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }
                        }.joinToString(", ")
                        val durSec = (sObj.optLong("duration", 0L) / 1000L).toInt().coerceAtLeast(0)
                        val titleSim = LyricsMatchVerifier.computeTextSimilarity(
                            LyricsMetadataNormalizer.normalizeForComparison(metadata.cleanTitle),
                            LyricsMetadataNormalizer.normalizeForComparison(sTitle)
                        )
                        scoredHits.add(Triple(titleSim, id, Triple(sTitle, artistNames, durSec)))
                    }

                    for ((_, songId, info) in scoredHits.sortedByDescending { it.first }.take(2)) {
                        val (mTitle, mArtist, mDur) = info
                        val ttmlUrl = "$ttmlBaseUrl/${URLEncoder.encode(songId.toString(), StandardCharsets.UTF_8.toString()).replace("+", "%20")}.ttml"
                        val tReq = Request.Builder()
                            .url(ttmlUrl)
                            .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                            .build()
                        val ttml = clientProvider().executeCancellable(tReq) { resp ->
                            lastStatus = resp.code
                            if (!resp.isSuccessful) return@executeCancellable ""
                            resp.body?.string().orEmpty()
                        }
                        if (ttml.isBlank() || !ttml.contains("<tt", ignoreCase = true)) continue
                        val (lrc, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(ttml)
                        val text = lrc.ifBlank { plain }
                        if (text.isBlank()) continue
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = mTitle,
                                matchedArtist = mArtist,
                                matchedDurationSec = mDur,
                                rawLyrics = text,
                                isSynced = lrc.isNotBlank()
                            )
                        )
                        break@outer
                    }
                    if (candidates.isNotEmpty()) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("AmllTtmlProvider", "AMLL error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}
