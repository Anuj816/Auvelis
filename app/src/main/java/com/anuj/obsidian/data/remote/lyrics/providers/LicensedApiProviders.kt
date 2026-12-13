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

/**
 * Official Musixmatch Developer API client (`https://api.musixmatch.com/ws/1.1/`).
 *
 * Licensing & Access Constraints:
 * - Requires an official Musixmatch developer API key; Auvelis never ships embedded or unofficial
 *   desktop/leaked keys, so [isConfigured] returns `false` unless an official key is supplied via
 *   [apiKeyProvider].
 * - Free-tier Musixmatch keys only return ~30% truncated `lyrics_body` with the non-commercial
 *   trailer notice (`******* This Lyrics is NOT for Commercial use *******`) and forbid offline storage
 *   or commercial redistribution; synced subtitles require an enterprise commercial license.
 * - Any truncated preview is flagged (`isTruncatedPreview = true`) and rejected by verification.
 */
internal class MusixmatchLyricsProvider(
    private val apiKeyProvider: () -> String = { "" },
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://api.musixmatch.com/ws/1.1",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "musixmatch"
    override val displayName: String = "Musixmatch (Official)"
    override val tier: Int = 3
    override val supportsSynced: Boolean = false
    override val requiresApiKey: Boolean = true

    override fun isConfigured(): Boolean = apiKeyProvider().isNotBlank()

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isBlank()) return LyricsProviderResult()
        val topQueries = queries.filter { it.artist.isNotBlank() }.take(2)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(2)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val encTrack = URLEncoder.encode(q.title, StandardCharsets.UTF_8.toString())
                    val encArtist = URLEncoder.encode(q.artist, StandardCharsets.UTF_8.toString())
                    val searchUrl = "$baseUrl/track.search?q_track=$encTrack&q_artist=$encArtist&f_has_lyrics=1&page_size=3&s_track_rating=desc&apikey=$apiKey"
                    val sReq = Request.Builder().url(searchUrl).build()
                    val bestTrack = clientProvider().executeCancellable(sReq) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        if (!body.startsWith("{")) return@executeCancellable null
                        val msg = JSONObject(body).optJSONObject("message") ?: return@executeCancellable null
                        val statusCode = msg.optJSONObject("header")?.optInt("status_code", 0) ?: 0
                        if (statusCode == 401 || statusCode == 402 || statusCode == 429) {
                            retryMs = 60_000L
                            return@executeCancellable null
                        }
                        if (statusCode != 200) return@executeCancellable null
                        val trackList = msg.optJSONObject("body")?.optJSONArray("track_list") ?: return@executeCancellable null
                        trackList.optJSONObject(0)?.optJSONObject("track")
                    }
                    if (retryMs > 0L) break
                    if (bestTrack == null) continue

                    val trackId = bestTrack.optLong("track_id", 0L)
                    if (trackId <= 0L) continue
                    val matchedTitle = bestTrack.optString("track_name", "")
                    val matchedArtist = bestTrack.optString("artist_name", "")
                    val matchedAlbum = bestTrack.optString("album_name", "")
                    val matchedDur = bestTrack.optInt("track_length", 0).coerceAtLeast(0)

                    val lyricsUrl = "$baseUrl/track.lyrics.get?track_id=$trackId&apikey=$apiKey"
                    val lReq = Request.Builder().url(lyricsUrl).build()
                    val rawLyrics = clientProvider().executeCancellable(lReq) { lResp ->
                        lastStatus = lResp.code
                        val r = rateLimitTracker.parseRetryAfterMs(lResp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable ""
                        }
                        if (!lResp.isSuccessful) return@executeCancellable ""
                        val lBody = lResp.body?.string().orEmpty()
                        if (!lBody.startsWith("{")) return@executeCancellable ""
                        val msg = JSONObject(lBody).optJSONObject("message") ?: return@executeCancellable ""
                        if (msg.optJSONObject("header")?.optInt("status_code", 0) != 200) return@executeCancellable ""
                        msg.optJSONObject("body")?.optJSONObject("lyrics")?.optString("lyrics_body", "").orEmpty()
                    }
                    if (retryMs > 0L) break
                    if (rawLyrics.isNotBlank()) {
                        val isTruncated = rawLyrics.contains("This Lyrics is NOT for Commercial use", ignoreCase = true)
                        candidates.add(
                            LyricsCandidate(
                                providerId = providerId,
                                matchedTitle = matchedTitle,
                                matchedArtist = matchedArtist,
                                matchedAlbum = matchedAlbum,
                                matchedDurationSec = matchedDur,
                                rawLyrics = rawLyrics,
                                isSynced = false,
                                isTruncatedPreview = isTruncated
                            )
                        )
                        if (!isTruncated) break
                    }
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("MusixmatchProvider", "Musixmatch official API notice: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

/**
 * Genius Official API metadata enrichment helper (`https://api.genius.com/search`).
 *
 * Terms & Policy Compliance:
 * - Only queries Genius's official JSON search endpoint when an official access token is supplied.
 * - Strictly extracts canonical song title / artist spelling metadata so Tier 2/fallback lyrics
 *   providers can resolve alternate or romanized YouTube titles.
 * - NEVER scrapes, parses, or caches HTML lyrics from `genius.com` pages.
 */
internal class GeniusMetadataHelper(
    private val accessTokenProvider: () -> String = { "" },
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val baseUrl: String = "https://api.genius.com",
    private val timeoutMs: Long = 3_500L
) {
    data class CanonicalTrackHint(
        val title: String,
        val artist: String
    )

    fun isConfigured(): Boolean = accessTokenProvider().isNotBlank()

    suspend fun discoverCanonicalMetadata(
        metadata: NormalizedLyricsMetadata
    ): CanonicalTrackHint? {
        val token = accessTokenProvider().trim()
        if (token.isBlank() || metadata.cleanTitle.isBlank()) return null

        val query = if (metadata.primaryArtist.isNotBlank()) {
            "${metadata.cleanTitle} ${metadata.primaryArtist}"
        } else {
            metadata.cleanTitle
        }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        return try {
            withTimeoutOrNull(timeoutMs) {
                val req = Request.Builder()
                    .url("$baseUrl/search?q=$enc")
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
                clientProvider().executeCancellable(req) { resp ->
                    if (!resp.isSuccessful) return@executeCancellable null
                    val body = resp.body?.string().orEmpty()
                    if (!body.startsWith("{")) return@executeCancellable null
                    val hits = JSONObject(body)
                        .optJSONObject("response")
                        ?.optJSONArray("hits")
                        ?: return@executeCancellable null
                    val firstSong = hits.optJSONObject(0)?.optJSONObject("result") ?: return@executeCancellable null
                    val title = firstSong.optString("title", "").trim()
                    val artist = firstSong.optJSONObject("primary_artist")?.optString("name", "")?.trim().orEmpty()
                    if (title.isNotBlank() && artist.isNotBlank()) {
                        CanonicalTrackHint(title = title, artist = artist)
                    } else null
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("GeniusMetadataHelper", "Genius metadata hint error: ${t.message}")
            null
        }
    }
}
