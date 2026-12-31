package com.anuj.obsidian.data.remote.lyrics.providers

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.executeCancellable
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
import android.util.Base64
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal class NeteaseLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://music.163.com",
    private val timeoutMs: Long = 4_500L
) : LyricsProviderClient {

    override val providerId: String = "netease"
    override val displayName: String = "NetEase Cloud"
    override val tier: Int = 1
    override val supportsSynced: Boolean = true

    override suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult {
        val topQueries = queries.take(3)
        if (topQueries.isEmpty()) return LyricsProviderResult()

        val candidates = ArrayList<LyricsCandidate>(6)
        var lastStatus = 0
        var retryMs = 0L

        return try {
            withTimeoutOrNull(timeoutMs) {
                for (q in topQueries) {
                    val keyword = if (q.artist.isNotBlank()) "${q.title} ${q.artist}" else q.title
                    val enc = URLEncoder.encode(keyword, StandardCharsets.UTF_8.toString())
                    val searchUrl = "$baseUrl/api/search/get/web?csrf_token=&hlpretag=&hlposttag=&s=$enc&type=1&offset=0&total=true&limit=6"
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

                    // Pre-rank search results by title/artist/duration before fetching lyric payloads
                    val scoredHits = ArrayList<Triple<Int, Long, Triple<String, String, Int>>>()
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
                        val quickScore = (titleSim * 100).toInt()
                        scoredHits.add(Triple(quickScore, id, Triple(sTitle, artistNames, durSec)))
                    }

                    for ((_, songId, info) in scoredHits.sortedByDescending { it.first }.take(3)) {
                        val (mTitle, mArtist, mDur) = info
                        val lyricUrl = "$baseUrl/api/song/lyric?os=pc&id=$songId&lv=-1&kv=-1&tv=-1"
                        val lReq = Request.Builder()
                            .url(lyricUrl)
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .header("Referer", "https://music.163.com")
                            .build()
                        val rawLrc = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            val lBody = lResp.body?.string().orEmpty()
                            if (!lBody.startsWith("{")) return@executeCancellable ""
                            JSONObject(lBody).optJSONObject("lrc")?.optString("lyric", "").orEmpty()
                        }
                        if (retryMs > 0L) break
                        if (rawLrc.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = mTitle,
                                    matchedArtist = mArtist,
                                    matchedDurationSec = mDur,
                                    rawLyrics = rawLrc,
                                    isSynced = rawLrc.contains("[")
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
            LyricsLogger.d("NeteaseLyricsProvider", "NetEase error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

internal class KugouLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://lyrics.kugou.com",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "kugou"
    override val displayName: String = "KuGou"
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
                // Mornye-verified pc flow (lyrics.kugou.com) first; the legacy krcs
                // mobi host returned empty candidates for the same queries live.
                val hosts = if (baseUrl.contains("krcs")) {
                    listOf(baseUrl to "mobi", "https://lyrics.kugou.com" to "pc")
                } else {
                    listOf(baseUrl to "pc", "https://krcs.kugou.com" to "mobi")
                }
                for ((hostBase, clientParam) in hosts) {
                for (q in topQueries) {
                    val kw = when {
                        clientParam == "pc" && q.artist.isNotBlank() -> "${q.artist} - ${q.title}"
                        q.artist.isNotBlank() -> "${q.title} ${q.artist}"
                        else -> q.title
                    }
                    val encKw = URLEncoder.encode(kw, StandardCharsets.UTF_8.toString())
                    val durMs = if (metadata.durationSeconds > 0) metadata.durationSeconds * 1000 else 0
                    val searchUrl = "$hostBase/search?ver=1&man=yes&client=$clientParam&keyword=$encKw" +
                        (if (durMs > 0) "&duration=$durMs" else "") +
                        (if (clientParam == "pc") "&hash=" else "")
                    val req = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                        .build()

                    val arr = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        if (!body.contains("\"candidates\":[")) return@executeCancellable null
                        JSONObject(body).optJSONArray("candidates")
                    }
                    if (retryMs > 0L) break
                    if (arr == null || arr.length() == 0) continue

                    for (i in 0 until arr.length().coerceAtMost(3)) {
                        val hit = arr.optJSONObject(i) ?: continue
                        val id = hit.optString("id", "")
                        val accesskey = hit.optString("accesskey", "")
                        if (id.isBlank() || accesskey.isBlank()) continue
                        val hitSong = hit.optString("song", "")
                        val hitSinger = hit.optString("singer", "")
                        val hitDurSec = (hit.optLong("duration", 0L) / 1000L).toInt().coerceAtLeast(0)

                        val downloadUrl = "$hostBase/download?ver=1&client=$clientParam&fmt=lrc&charset=utf8" +
                            "&id=${LyricsParsingHelpers.urlEncodePathSegment(id)}" +
                            "&accesskey=${LyricsParsingHelpers.urlEncode(accesskey)}"
                        val dReq = Request.Builder()
                            .url(downloadUrl)
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .build()
                        val lrcText = clientProvider().executeCancellable(dReq) { dResp ->
                            lastStatus = dResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(dResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!dResp.isSuccessful) return@executeCancellable ""
                            val dBody = dResp.body?.string().orEmpty()
                            if (!dBody.startsWith("{")) return@executeCancellable ""
                            val b64 = JSONObject(dBody).optString("content", "")
                            if (b64.isBlank()) return@executeCancellable ""
                            runCatching {
                                String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8)
                            }.getOrDefault("")
                        }
                        if (retryMs > 0L) break
                        if (lrcText.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = hitSong.ifBlank { q.title },
                                    matchedArtist = hitSinger.ifBlank { q.artist },
                                    matchedDurationSec = hitDurSec,
                                    rawLyrics = lrcText,
                                    isSynced = lrcText.contains("[")
                                )
                            )
                        }
                    }
                    if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                if (candidates.isNotEmpty() || retryMs > 0L) break
                }
                LyricsProviderResult(candidates = candidates, retryAfterMs = retryMs, httpStatus = lastStatus)
            } ?: LyricsProviderResult(candidates = candidates, error = "timeout")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LyricsLogger.d("KugouLyricsProvider", "KuGou error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}

internal class QqMusicLyricsProvider(
    private val clientProvider: () -> OkHttpClient = { MusicApiService.apiClient },
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val baseUrl: String = "https://c.y.qq.com",
    private val timeoutMs: Long = 4_000L
) : LyricsProviderClient {

    override val providerId: String = "qqmusic"
    override val displayName: String = "QQ Music"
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
                    val encQuery = URLEncoder.encode(kw, StandardCharsets.UTF_8.toString())
                    val searchUrl = "$baseUrl/soso/fcgi-bin/client_search_cp?w=$encQuery&format=json&n=5"
                    val req = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                        .header("Referer", "https://y.qq.com")
                        .build()

                    val list = clientProvider().executeCancellable(req) { resp ->
                        lastStatus = resp.code
                        val r = rateLimitTracker.parseRetryAfterMs(resp)
                        if (r > 0L) {
                            retryMs = r
                            return@executeCancellable null
                        }
                        if (!resp.isSuccessful) return@executeCancellable null
                        val body = resp.body?.string().orEmpty()
                        if (!body.startsWith("{")) return@executeCancellable null
                        JSONObject(body).optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
                    }
                    if (retryMs > 0L) break
                    if (list == null || list.length() == 0) continue

                    for (i in 0 until list.length().coerceAtMost(3)) {
                        val item = list.optJSONObject(i) ?: continue
                        val songmid = item.optString("songmid", "")
                        if (songmid.isBlank()) continue
                        val sName = item.optString("songname", "")
                        val singersArr = item.optJSONArray("singer")
                        val artistNames = buildList {
                            if (singersArr != null) {
                                for (sIdx in 0 until singersArr.length()) {
                                    singersArr.optJSONObject(sIdx)?.optString("name", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }
                        }.joinToString(", ")
                        val intervalSec = item.optInt("interval", 0).coerceAtLeast(0)
                        val albumName = item.optString("albumname", "")

                        val lyricUrl = "$baseUrl/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$songmid&format=json&nobase64=1"
                        val lReq = Request.Builder()
                            .url(lyricUrl)
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .header("Referer", "https://y.qq.com")
                            .build()
                        val decoded = clientProvider().executeCancellable(lReq) { lResp ->
                            lastStatus = lResp.code
                            val r = rateLimitTracker.parseRetryAfterMs(lResp)
                            if (r > 0L) {
                                retryMs = r
                                return@executeCancellable ""
                            }
                            if (!lResp.isSuccessful) return@executeCancellable ""
                            var lBody = lResp.body?.string().orEmpty()
                            if (lBody.startsWith("MusicJsonCallback(")) {
                                lBody = lBody.removePrefix("MusicJsonCallback(").removeSuffix(")")
                            }
                            if (!lBody.startsWith("{")) return@executeCancellable ""
                            val lyric = JSONObject(lBody).optString("lyric", "")
                            if (lyric.isBlank()) return@executeCancellable ""
                            if (!lyric.contains("\n") && !lyric.contains("[")) {
                                runCatching {
                                    String(Base64.decode(lyric, Base64.DEFAULT), StandardCharsets.UTF_8)
                                }.getOrDefault(lyric)
                            } else {
                                lyric
                            }
                        }
                        if (retryMs > 0L) break
                        if (decoded.isNotBlank()) {
                            candidates.add(
                                LyricsCandidate(
                                    providerId = providerId,
                                    matchedTitle = sName,
                                    matchedArtist = artistNames,
                                    matchedAlbum = albumName,
                                    matchedDurationSec = intervalSec,
                                    rawLyrics = decoded,
                                    isSynced = decoded.contains("[")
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
            LyricsLogger.d("QqMusicLyricsProvider", "QQ Music error: ${t.message}")
            LyricsProviderResult(candidates = candidates, error = t.message.orEmpty())
        }
    }
}
