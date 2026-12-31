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
import org.json.JSONObject
import java.util.Locale

/**
 * Lyrics providers ported from Mornye's built-in backend lineup
 * (rust_backend/crates/providers/src/lyrics/builtin) that Auvelis did not yet have:
 * LyricsPlus (KPOE), lrc.red (Apple TTML by ISRC), LyricsHub (synced LRC catalog),
 * and keyless Genius page scraping. Spotify/Deezer via Paxsenix are intentionally
 * not ported: those Paxsenix routes now answer 403 "no longer available" (verified live).
 */

/** Formats a LyricsPlus/KPOE payload into line-synced LRC (or plain fallback). */
internal fun formatLyricsPlusPayload(root: JSONObject): Pair<String, Boolean> {
    val lines = root.optJSONArray("lyrics") ?: return "" to false
    val timed = ArrayList<Pair<Long, String>>(lines.length())
    val plain = ArrayList<String>(lines.length())
    for (i in 0 until lines.length()) {
        val line = lines.optJSONObject(i) ?: continue
        var text = line.optString("text", "").trim()
        val syllabus = line.optJSONArray("syllabus")
        if (text.isBlank() && syllabus != null && syllabus.length() > 0) {
            val main = StringBuilder()
            val all = StringBuilder()
            for (j in 0 until syllabus.length()) {
                val syl = syllabus.optJSONObject(j) ?: continue
                val sylText = syl.optString("text", "")
                all.append(sylText)
                if (!syl.optBoolean("isBackground", false)) main.append(sylText)
            }
            text = main.toString().ifBlank { all.toString() }.trim()
        }
        if (text.isBlank()) continue
        plain.add(text)
        val timeMs = line.optDouble("time", -1.0).toLong()
        if (timeMs >= 0L) timed.add(timeMs to text)
    }
    val synced = LyricsParsingHelpers.convertTimedLinesToLrc(timed)
    return if (synced.isNotBlank()) synced to true else plain.joinToString("\n") to false
}

internal class LyricsPlusProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrls: List<String> = listOf(
        "https://lyricsplus.binimum.org/v2/lyrics/get",
        "https://lyricsplus.prjktla.my.id/v2/lyrics/get"
    ),
    private val timeoutMs: Long = 5_000L
) : LyricsProviderClient {

    override val providerId: String = "lyricsplus"
    override val displayName: String = "LyricsPlus"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                outer@ for (q in topQueries) {
                    if (q.title.isBlank() || q.artist.isBlank()) continue
                    for (endpoint in baseUrls) {
                        val includeIsrcOptions = if (metadata.isrc.isNotBlank()) listOf(true, false) else listOf(false)
                        for (includeIsrc in includeIsrcOptions) {
                            val durPart = if (metadata.durationSeconds > 0) {
                                "&duration=${String.format(Locale.ROOT, "%.3f", metadata.durationSeconds.toDouble())}"
                            } else ""
                            val isrcPart = if (includeIsrc) "&isrc=${LyricsParsingHelpers.urlEncode(metadata.isrc)}" else ""
                            val url = "$endpoint?title=${LyricsParsingHelpers.urlEncode(q.title)}" +
                                "&artist=${LyricsParsingHelpers.urlEncode(q.artist)}$durPart$isrcPart"
                            val req = Request.Builder()
                                .url(url)
                                .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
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
                                val body = resp.body?.string().orEmpty().trim()
                                val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(body)
                                if (objStr.isEmpty()) return@executeCancellable null
                                val obj = runCatching { JSONObject(objStr) }.getOrNull() ?: return@executeCancellable null
                                val (text, synced) = formatLyricsPlusPayload(obj)
                                if (text.isBlank()) null else text to synced
                            }
                            if (retryMs > 0L) break@outer
                            if (parsed != null) {
                                val text = parsed.first
                                val synced = parsed.second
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
                                break@outer
                            }
                        }
                    }
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("LyricsPlusProvider", "LyricsPlus error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

internal class LrcRedProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lrc.red",
    private val timeoutMs: Long = 5_000L
) : LyricsProviderClient {

    override val providerId: String = "lrcred"
    override val displayName: String = "lrc.red"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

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
                    val searchReq = Request.Builder()
                        .url("$baseUrl/search.json?q=${LyricsParsingHelpers.urlEncode(kw)}")
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                    val hits = clientProvider().executeCancellable(searchReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty().trim()
                        val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(body)
                        if (objStr.isEmpty()) return@executeCancellable null
                        runCatching { JSONObject(objStr).optJSONArray("hits") }.getOrNull()
                    }
                    if (retryMs > 0L) break
                    if (hits == null || hits.length() == 0) continue

                    var fetchedForQuery = 0
                    for (i in 0 until hits.length().coerceAtMost(6)) {
                        if (fetchedForQuery >= 3) break
                        val hit = hits.optJSONObject(i) ?: continue
                        val isrc = hit.optString("isrc", "").trim().uppercase(Locale.ROOT)
                        if (isrc.length != 12 || !isrc.all { it.isLetterOrDigit() }) continue
                        val docReq = Request.Builder()
                            .url("$baseUrl/s/${LyricsParsingHelpers.urlEncodePathSegment(isrc)}.ttml")
                            .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                            .header("Accept", "application/ttml+xml, application/xml")
                            .build()
                        val parsed = clientProvider().executeCancellable(docReq) { resp ->
                            lastStatus = resp.code
                            val r = rateLimitTracker.parseRetryAfterMs(resp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable null
                            }
                            if (!resp.isSuccessful) return@executeCancellable null
                            val ttml = resp.body?.string().orEmpty()
                            val (synced, plain) = LyricsParsingHelpers.parseTtmlToLrcAndPlain(ttml)
                            if (synced.isNotBlank()) synced to true else plain to false
                        }
                        if (retryMs > 0L) break
                        val parsedPair = parsed ?: continue
                        val text = parsedPair.first
                        val synced = parsedPair.second
                        if (text.isBlank()) continue
                        fetchedForQuery++
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = hit.optString("title", "").ifBlank { q.title },
                                matchedArtist = hit.optString("artist", "").ifBlank { q.artist },
                                matchedAlbum = hit.optString("album", ""),
                                matchedDurationSec = hit.optDouble("duration", 0.0).toInt().coerceAtLeast(0),
                                matchedIsrc = isrc,
                                rawLyrics = text,
                                isSynced = synced
                            )
                        )
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("LrcRedProvider", "lrc.red error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

internal class LyricsHubProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://www.lyricshub.org",
    private val timeoutMs: Long = 5_000L
) : LyricsProviderClient {

    override val providerId: String = "lyricshub"
    override val displayName: String = "LyricsHub"
    override val tier: Int = 2
    override val supportsSynced: Boolean = true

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
                    val searchReq = Request.Builder()
                        .url("$baseUrl/api/v1/search?q=${LyricsParsingHelpers.urlEncode(kw)}")
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                    val tracks = clientProvider().executeCancellable(searchReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty().trim()
                        val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(body)
                        if (objStr.isEmpty()) return@executeCancellable null
                        runCatching { JSONObject(objStr).optJSONArray("Tracks") }.getOrNull()
                    }
                    if (retryMs > 0L) break
                    if (tracks == null || tracks.length() == 0) continue

                    var fetchedForQuery = 0
                    for (i in 0 until tracks.length().coerceAtMost(6)) {
                        if (fetchedForQuery >= 3) break
                        val hit = tracks.optJSONObject(i) ?: continue
                        val slug = hit.optString("Slug", "").trim()
                        if (slug.isBlank()) continue
                        val lrcReq = Request.Builder()
                            .url("$baseUrl/download/${LyricsParsingHelpers.urlEncodePathSegment(slug)}.lrc")
                            .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                            .build()
                        var text = clientProvider().executeCancellable(lrcReq) { resp ->
                            lastStatus = resp.code
                            val r = rateLimitTracker.parseRetryAfterMs(resp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!resp.isSuccessful) return@executeCancellable ""
                            resp.body?.string().orEmpty().trim()
                        }
                        if (retryMs > 0L) break
                        if (text.isBlank() || !text.contains("[")) {
                            val txtReq = Request.Builder()
                                .url("$baseUrl/download/${LyricsParsingHelpers.urlEncodePathSegment(slug)}.txt")
                                .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                                .build()
                            val plainText = clientProvider().executeCancellable(txtReq) { resp ->
                                lastStatus = resp.code
                                val r = rateLimitTracker.parseRetryAfterMs(resp)
                                if (r > 0L) {
                                    retryMs = r
                                    return@executeCancellable ""
                                }
                                if (!resp.isSuccessful) return@executeCancellable ""
                                resp.body?.string().orEmpty().trim()
                            }
                            if (retryMs > 0L) break
                            if (plainText.isNotBlank()) text = plainText
                        }
                        if (text.isBlank()) continue
                        fetchedForQuery++
                        val rawName = hit.optString("Name", "").ifBlank { q.title }
                        val cleanName = rawName.replace(LEADING_TRACK_NUMBER_REGEX, "").trim()
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = cleanName.ifBlank { q.title },
                                matchedArtist = hit.optString("ArtistName", "").ifBlank { q.artist },
                                matchedAlbum = hit.optString("AlbumName", "").ifBlank { hit.optString("Album", "") },
                                matchedDurationSec = 0,
                                rawLyrics = text,
                                isSynced = LRC_TIMESTAMP_REGEX.containsMatchIn(text)
                            )
                        )
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("LyricsHubProvider", "LyricsHub error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private companion object {
        val LEADING_TRACK_NUMBER_REGEX = Regex("""^\d+\.\s*""")
        val LRC_TIMESTAMP_REGEX = Regex("""\[\d{1,3}:\d{2}[.:]\d{2,3}\]""")
    }
}

/** Extracts plain lyrics text from a Genius song page (data-lyrics-container sections). */
internal fun extractGeniusLyricsText(html: String): String {
    if (html.isBlank()) return ""
    val source = if (html.length > 4_000_000) html.substring(0, 4_000_000) else html
    val sections = ArrayList<String>(8)
    var searchFrom = 0
    while (true) {
        val attrIdx = source.indexOf("data-lyrics-container=\"true\"", searchFrom)
        if (attrIdx < 0) break
        val contentStart = source.indexOf('>', attrIdx)
        if (contentStart < 0) break
        val contentBegin = contentStart + 1
        var depth = 1
        var pos = contentBegin
        var contentEnd = -1
        while (pos < source.length) {
            val lt = source.indexOf('<', pos)
            if (lt < 0) break
            when {
                source.startsWith("</div", lt) -> {
                    depth--
                    if (depth == 0) {
                        contentEnd = lt
                        break
                    }
                    pos = lt + 5
                }
                source.startsWith("<div", lt) && lt + 4 < source.length &&
                    (source[lt + 4] == '>' || source[lt + 4].isWhitespace()) -> {
                    depth++
                    pos = lt + 4
                }
                else -> pos = lt + 1
            }
        }
        if (contentEnd < 0) break
        val segment = source.substring(contentBegin, contentEnd)
        val cleaned = GENIUS_EXCLUDED_REGEX.replace(segment, " ")
            .replace(GENIUS_BR_REGEX, "\n")
            .replace(GENIUS_TAG_REGEX, "")
        val text = LyricsParsingHelpers.decodeBasicHtmlEntities(cleaned)
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .lineSequence()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .trim()
        if (text.isNotBlank()) sections.add(text)
        searchFrom = contentEnd + 6
    }
    return sections.joinToString("\n")
}

private val GENIUS_EXCLUDED_REGEX = Regex(
    """<[^>]*data-exclude-from-selection[^>]*>.*?</[^>]+>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val GENIUS_BR_REGEX = Regex("""<br[^>]*>""", RegexOption.IGNORE_CASE)
private val GENIUS_TAG_REGEX = Regex("""<[^>]+>""")

internal class GeniusLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://genius.com",
    private val timeoutMs: Long = 6_000L
) : LyricsProviderClient {

    override val providerId: String = "genius"
    override val displayName: String = "Genius"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val searchReq = Request.Builder()
                        .url("$baseUrl/api/search/multi?q=${LyricsParsingHelpers.urlEncode(kw)}&per_page=5")
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                    val found = clientProvider().executeCancellable(searchReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty().trim()
                        // Genius serves an HTML bot wall to many IPs; only JSON is usable.
                        if (!body.startsWith("{")) return@executeCancellable null
                        val objStr = LyricsParsingHelpers.extractJsonObjectSubstring(body)
                        if (objStr.isEmpty()) return@executeCancellable null
                        val root = runCatching { JSONObject(objStr) }.getOrNull() ?: return@executeCancellable null
                        val sections = root.optJSONObject("response")?.optJSONArray("sections")
                            ?: return@executeCancellable null
                        var bestUrl = ""
                        var bestTitle = ""
                        var bestArtist = ""
                        sectionLoop@ for (s in 0 until sections.length()) {
                            val section = sections.optJSONObject(s) ?: continue
                            val hits = section.optJSONArray("hits") ?: continue
                            for (h in 0 until hits.length()) {
                                val hit = hits.optJSONObject(h) ?: continue
                                val result = hit.optJSONObject("result") ?: continue
                                val url = result.optString("url", "")
                                if (url.isBlank()) continue
                                val hitType = hit.optString("type", "")
                                if (hitType.isNotBlank() && hitType != "song") continue
                                bestUrl = url
                                bestTitle = result.optString("title", "")
                                bestArtist = result.optString("primary_artist_names", "")
                                    .ifBlank { result.optString("artist_names", "") }
                                break@sectionLoop
                            }
                        }
                        if (bestUrl.isBlank()) null else Triple(bestUrl, bestTitle, bestArtist)
                    }
                    if (retryMs > 0L) break
                    val foundTriple = found ?: continue
                    val pageUrl = foundTriple.first
                    val matchedTitle = foundTriple.second
                    val matchedArtist = foundTriple.third

                    val pageReq = Request.Builder()
                        .url(pageUrl)
                        .header("User-Agent", DEFAULT_LYRICS_USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .build()
                    val pageText = clientProvider().executeCancellable(pageReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable ""
                        }
                        if (!resp.isSuccessful) return@executeCancellable ""
                        extractGeniusLyricsText(resp.body?.string().orEmpty())
                    }
                    if (retryMs > 0L) break
                    if (pageText.isNotBlank()) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = matchedTitle.ifBlank { q.title },
                                matchedArtist = matchedArtist.ifBlank { q.artist },
                                matchedAlbum = q.album,
                                matchedDurationSec = metadata.durationSeconds,
                                rawLyrics = pageText,
                                isSynced = false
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
            LyricsLogger.d("GeniusLyricsProvider", "Genius error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}
