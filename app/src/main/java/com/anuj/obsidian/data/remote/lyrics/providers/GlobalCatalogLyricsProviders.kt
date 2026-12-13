package com.anuj.obsidian.data.remote.lyrics.providers

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.executeCancellable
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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal class JioSaavnLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://www.jiosaavn.com",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "jiosaavn"
    override val displayName: String = "JioSaavn"
    override val tier: Int = 1
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(3)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(4)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val kw = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val encQuery = URLEncoder.encode(kw, StandardCharsets.UTF_8.toString())
                    val searchUrl = "$baseUrl/api.php?__call=search.getResults&_format=json&_marker=0&cc=in&p=1&n=6&q=$encQuery"
                    val req = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                        .build()

                    val results = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val rawBody = resp.body?.string().orEmpty()
                        val sIdx = rawBody.indexOf('{')
                        val eIdx = rawBody.lastIndexOf('}')
                        if (sIdx == -1 || eIdx <= sIdx) return@executeCancellable null
                        JSONObject(rawBody.substring(sIdx, eIdx + 1)).optJSONArray("results")
                    }
                    if (retryMs > 0L) break
                    if (results == null || results.length() == 0) continue

                    for (i in 0 until results.length().coerceAtMost(4)) {
                        val item = results.optJSONObject(i) ?: continue
                        val hasLyrics = item.optString("has_lyrics", "false").equals("true", ignoreCase = true)
                        val songId = item.optString("id", "")
                        if (!hasLyrics || songId.isBlank()) continue

                        val matchedTitle = decodeHtml(item.optString("song", "").ifBlank { item.optString("title", "") })
                        val matchedAlbum = decodeHtml(item.optString("album", ""))
                        val matchedArtist = decodeHtml(
                            item.optString("primary_artists", "")
                                .ifBlank { item.optString("singers", "") }
                                .ifBlank {
                                    item.optJSONObject("more_info")?.optString("singers", "").orEmpty()
                                }
                        )
                        val matchedDurSec = item.optString("duration", "0").toIntOrNull()
                            ?: item.optJSONObject("more_info")?.optString("duration", "0")?.toIntOrNull()
                            ?: 0

                        val lyricsUrl = "$baseUrl/api.php?__call=lyrics.getLyrics&ctx=web6dot0&_format=json&_marker=0&lyrics_id=$songId"
                        val lReq = Request.Builder()
                            .url(lyricsUrl)
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .build()
                        val plainLyrics = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            val lRaw = lResp.body?.string().orEmpty()
                            val lStart = lRaw.indexOf('{')
                            val lEnd = lRaw.lastIndexOf('}')
                            if (lStart == -1 || lEnd <= lStart) return@executeCancellable ""
                            val rawText = JSONObject(lRaw.substring(lStart, lEnd + 1)).optString("lyrics", "")
                            decodeHtml(
                                rawText
                                    .replace("<br>", "\n", ignoreCase = true)
                                    .replace("<br/>", "\n", ignoreCase = true)
                                    .replace("<br />", "\n", ignoreCase = true)
                            )
                        }
                        if (retryMs > 0L) break
                        if (plainLyrics.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = matchedTitle,
                                    matchedArtist = matchedArtist,
                                    matchedAlbum = matchedAlbum,
                                    matchedDurationSec = matchedDurSec,
                                    rawLyrics = plainLyrics,
                                    isSynced = false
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
            LyricsLogger.d("JioSaavnLyricsProvider", "JioSaavn error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private fun decodeHtml(s: String): String = s
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .trim()
}

internal class LyricsOvhProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.lyrics.ovh",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "lyricsovh"
    override val displayName: String = "Lyrics.ovh"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val candidateQueries = queries.filter { it.artist.isNotBlank() }.take(3)
        if (candidateQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in candidateQueries) {
                    val encArtist = encodePathSegment(q.artist)
                    val encTitle = encodePathSegment(q.title)
                    val url = "$baseUrl/v1/$encArtist/$encTitle"
                    val req = Request.Builder().url(url).header("User-Agent", MusicApiService.BROWSER_USER_AGENT).build()
                    val lyrics = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable ""
                        }
                        if (!resp.isSuccessful) return@executeCancellable ""
                        val body = resp.body?.string().orEmpty()
                        if (!body.startsWith("{")) return@executeCancellable ""
                        JSONObject(body).optString("lyrics", "")
                    }
                    if (retryMs > 0L) break
                    if (lyrics.isNotBlank()) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = q.title,
                                matchedArtist = q.artist,
                                rawLyrics = lyrics,
                                isSynced = false,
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
            LyricsLogger.d("LyricsOvhProvider", "Lyrics.ovh error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.toString()).replace("+", "%20")
}

internal class ChartLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.chartlyrics.com",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "chartlyrics"
    override val displayName: String = "ChartLyrics"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val candidateQueries = queries.filter { it.artist.isNotBlank() }.take(2)
        if (candidateQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in candidateQueries) {
                    val encArtist = URLEncoder.encode(q.artist, StandardCharsets.UTF_8.toString())
                    val encTitle = URLEncoder.encode(q.title, StandardCharsets.UTF_8.toString())
                    val url = "$baseUrl/apiv1.asmx/SearchLyricDirect?artist=$encArtist&song=$encTitle"
                    val req = Request.Builder().url(url).header("User-Agent", MusicApiService.BROWSER_USER_AGENT).build()
                    val parsed = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        val lyric = extractXmlTag(body, "Lyric")
                        if (lyric.isBlank() || lyric.equals("null", ignoreCase = true)) return@executeCancellable null
                        val retSong = extractXmlTag(body, "LyricSong").ifBlank { q.title }
                        val retArtist = extractXmlTag(body, "LyricArtist").ifBlank { q.artist }
                        Triple(retSong, retArtist, lyric)
                    }
                    if (retryMs > 0L) break
                    if (parsed != null) {
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = parsed.first,
                                matchedArtist = parsed.second,
                                rawLyrics = parsed.third,
                                isSynced = false,
                                hasTrackMetadata = parsed.first != q.title || parsed.second != q.artist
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
            LyricsLogger.d("ChartLyricsProvider", "ChartLyrics error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private fun extractXmlTag(xml: String, tag: String): String {
        val open = "<$tag>"
        val close = "</$tag>"
        val start = xml.indexOf(open)
        if (start < 0) return ""
        val end = xml.indexOf(close, start + open.length)
        if (end <= start + open.length) return ""
        return xml.substring(start + open.length, end)
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .trim()
    }
}

internal class LyristLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lyrist.vercel.app",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "lyrist"
    override val displayName: String = "Lyrist"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.filter { it.artist.isNotBlank() }.take(3)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val encTitle = encodePathSegment(q.title)
                    val encArtist = encodePathSegment(q.artist)
                    val url = "$baseUrl/api/$encTitle/$encArtist"
                    val req = Request.Builder().url(url).header("User-Agent", MusicApiService.BROWSER_USER_AGENT).build()
                    val parsed = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        if (!body.startsWith("{")) return@executeCancellable null
                        val json = JSONObject(body)
                        val lyrics = json.optString("lyrics", "")
                        if (lyrics.isBlank()) return@executeCancellable null
                        val retTitle = json.optString("title", "").ifBlank { q.title }
                        val retArtist = json.optString("artist", "").ifBlank { q.artist }
                        val hasMeta = json.has("title") || json.has("artist")
                        Triple(retTitle, retArtist, lyrics to hasMeta)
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
            LyricsLogger.d("LyristLyricsProvider", "Lyrist error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.toString()).replace("+", "%20")
}
