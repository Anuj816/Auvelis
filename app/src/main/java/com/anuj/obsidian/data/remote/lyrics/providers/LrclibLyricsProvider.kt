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
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * LRCLIB provider (`https://lrclib.net`): supports both timestamped LRC (`syncedLyrics`)
 * and plain text (`plainLyrics`) with duration and album metadata for strict candidate scoring.
 */
internal class LrclibLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lrclib.net",
    private val timeoutMs: Long = 5_000L
) : LyricsProviderClient {

    override val providerId: String = "lrclib"
    override val displayName: String = "LRCLIB"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    companion object {
        private const val TAG = "LrclibLyricsProvider"
        const val AUVELIS_USER_AGENT = "Auvelis/2.6.1 (Android; Music Player)"
    }

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val primaryQueries = queries.take(4)
        if (primaryQueries.isEmpty()) return LyricsProviderResult()

        val collected = ArrayList<LyricsCandidate>(8)
        var lastHttpStatus = 0
        var retryAfterMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in primaryQueries) {
                    val encTitle = encode(q.title)
                    val encArtist = encode(q.artist)

                    // 1. Direct exact get if artist is known
                    if (q.artist.isNotBlank()) {
                        val albumPart = if (q.album.isNotBlank()) "&album_name=${encode(q.album)}" else ""
                        val durPart = if (metadata.durationSeconds > 0) "&duration=${metadata.durationSeconds}" else ""
                        val getUrl = "$baseUrl/api/get?artist_name=$encArtist&track_name=$encTitle$albumPart$durPart"
                        val getRes = executeJsonRequest(getUrl)
                        lastHttpStatus = getRes.httpStatus
                        if (getRes.retryAfterMs > 0L) {
                            retryAfterMs = getRes.retryAfterMs
                            break
                        }
                        if (getRes.body.startsWith("{")) {
                            parseSingleObject(JSONObject(getRes.body), collected)
                            // If `/api/get` returned synced LRC for the primary query, we can stop querying LRCLIB further
                            if (q.priority == 1 && collected.any { it.isSynced }) {
                                return@withTimeoutOrNull LyricsProviderResult(
                                    candidates = collected,
                                    httpStatus = lastHttpStatus
                                )
                            }
                        }

                        // 2. Structured field search
                        val fieldUrl = "$baseUrl/api/search?track_name=$encTitle&artist_name=$encArtist"
                        val fieldRes = executeJsonRequest(fieldUrl)
                        lastHttpStatus = fieldRes.httpStatus
                        if (fieldRes.retryAfterMs > 0L) {
                            retryAfterMs = fieldRes.retryAfterMs
                            break
                        }
                        if (fieldRes.body.startsWith("[")) {
                            parseSearchArray(JSONArray(fieldRes.body), collected)
                            if (collected.any { it.isSynced } && q.priority <= 2) {
                                break
                            }
                        }
                    }

                    // 3. Combined query search when structured search returned nothing
                    if (collected.isEmpty()) {
                        val combined = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                        val generalUrl = "$baseUrl/api/search?q=${encode(combined)}"
                        val genRes = executeJsonRequest(generalUrl)
                        lastHttpStatus = genRes.httpStatus
                        if (genRes.retryAfterMs > 0L) {
                            retryAfterMs = genRes.retryAfterMs
                            break
                        }
                        if (genRes.body.startsWith("[")) {
                            parseSearchArray(JSONArray(genRes.body), collected)
                            if (collected.isNotEmpty()) break
                        }
                    }
                }

                LyricsProviderResult(
                    candidates = collected,
                    retryAfterMs = retryAfterMs,
                    httpStatus = lastHttpStatus
                )
            } ?: LyricsProviderResult(candidates = collected, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d(TAG, "LRCLIB search error: ${t.message}")
            LyricsProviderResult(candidates = collected, error = t.message.orEmpty())
        }
    }

    private fun parseSingleObject(item: JSONObject, out: MutableList<LyricsCandidate>) {
        if (item.optBoolean("instrumental", false)) return
        val matchedTitle = item.optString("trackName", "").ifBlank { item.optString("name", "") }
        val matchedArtist = item.optString("artistName", "")
        val matchedAlbum = item.optString("albumName", "")
        val matchedDur = item.optDouble("duration", 0.0).toInt().coerceAtLeast(0)

        val synced = item.optString("syncedLyrics", "").takeUnless { it == "null" }.orEmpty()
        if (synced.isNotBlank()) {
            out.add(
                LyricsCandidate(
                    providerId = providerId,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedAlbum = matchedAlbum,
                    matchedDurationSec = matchedDur,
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
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedAlbum = matchedAlbum,
                    matchedDurationSec = matchedDur,
                    rawLyrics = plain,
                    isSynced = false
                )
            )
        }
    }

    private fun parseSearchArray(array: JSONArray, out: MutableList<LyricsCandidate>) {
        val limit = array.length().coerceAtMost(8)
        for (i in 0 until limit) {
            val item = array.optJSONObject(i) ?: continue
            parseSingleObject(item, out)
        }
    }

    private data class HttpFetchOutcome(
        val httpStatus: Int,
        val body: String = "",
        val retryAfterMs: Long = 0L
    )

    private suspend fun executeJsonRequest(url: String): HttpFetchOutcome {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", AUVELIS_USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return clientProvider().executeCancellable(req) { resp ->
            val retryAfter = rateLimitTracker.parseRetryAfterMs(resp)
            if (retryAfter > 0L) {
                return@executeCancellable HttpFetchOutcome(httpStatus = resp.code, retryAfterMs = retryAfter)
            }
            if (!resp.isSuccessful) {
                return@executeCancellable HttpFetchOutcome(httpStatus = resp.code)
            }
            HttpFetchOutcome(httpStatus = resp.code, body = resp.body?.string().orEmpty().trim())
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.toString())
}
