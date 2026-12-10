package com.anuj.obsidian.data.remote

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Multi-provider synchronized & plain lyrics engine extracted from MusicApiService.
 * Queries LRCLIB, NetEase, KuGou, QQ Music, JioSaavn, Lyrist, Lyrics.ovh, and ChartLyrics concurrently.
 */
internal object MusicApiLyricsModule {
    private const val TAG = "ObsidianLyricsApi"
    private const val BROWSER_USER_AGENT = MusicApiService.BROWSER_USER_AGENT

    private val LEADING_TRACK_NUM_REGEX = Regex("""^\d{1,3}[\s.\-_]+""")
    private val AUDIO_EXT_REGEX = Regex("""\.(mp3|flac|m4a|wav|aac|ogg|opus)$""", RegexOption.IGNORE_CASE)
    private val VIDEO_TAG_REGEX = Regex("""\s*[\(\[](official\s*(music\s*)?(video|audio|lyric\s*video|visualizer|hd|4k|hq)?|lyric\s*video|audio|video)[\)\]]""", RegexOption.IGNORE_CASE)
    private val FEAT_BRACKET_REGEX = Regex("""\s*[\(\[](feat\.?|ft\.?|featuring|with)\s+.*?[\)\]]""", RegexOption.IGNORE_CASE)
    private val REMASTER_BRACKET_REGEX = Regex("""\s*[\(\[](remastered?|deluxe|expanded|bonus\s*track|anniversary(\s*edition)?|special\s*edition|reissue).*?[\)\]]""", RegexOption.IGNORE_CASE)
    private val REMASTER_DASH_REGEX = Regex("""\s*-\s*(remastered?|20\d\d\s*remaster|deluxe|live|single|radio\s*edit|extended\s*mix|original\s*mix).*?$""", RegexOption.IGNORE_CASE)
    private val SOUNDTRACK_FROM_QUOTED_REGEX = Regex("""\s*[\(\[]from\s+["'].*?["'][\)\]]""", RegexOption.IGNORE_CASE)
    private val SOUNDTRACK_FROM_THE_REGEX = Regex("""\s*[\(\[]from\s+the\s+(motion\s*picture|soundtrack|album|movie).*?[\)\]]""", RegexOption.IGNORE_CASE)
    private val TRAILING_DASH_REGEX = Regex("""\s*-\s*$""")
    private val SPACE_BRACKET_REGEX = Regex("""\s*[\(\[].*?[\)\]]""")
    private val LRC_TIMESTAMP_REGEX = Regex("""\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?\]""")
    private val LRC_WORD_TAG_REGEX = Regex("""<\d{1,2}:\d{2}(?:[.:]\d{1,3})?>""")
    private val TRAILING_EMBED_REGEX = Regex("""\d*Embed$""")
    private val PLAIN_LYRICS_SKIP_PATTERNS = listOf(
        Regex("""^\d+\s*Contributors?""", RegexOption.IGNORE_CASE),
        Regex("""^Translations?""", RegexOption.IGNORE_CASE),
        Regex("""^Lyrics\s+powered\s+by""", RegexOption.IGNORE_CASE),
        Regex("""^Written\s+by:?""", RegexOption.IGNORE_CASE),
        Regex("""^Produced\s+by:?""", RegexOption.IGNORE_CASE),
        Regex("""^Embed$""", RegexOption.IGNORE_CASE),
        Regex("""^You\s+might\s+also\s+like""", RegexOption.IGNORE_CASE)
    )

    private val apiClient: OkHttpClient
        get() = MusicApiService.apiClient

    private suspend inline fun <T> executeCancellable(req: Request, block: (Response) -> T): T =
        apiClient.executeCancellable(req, block)

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0
    ): String = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext ""

        val cleanTitle = sanitizeLyricsTitle(title)
        val cleanArtist = sanitizeLyricsArtist(artist)
        val fullArtist = artist.trim()

        supervisorScope {
            suspend fun safeFetch(tag: String, block: suspend () -> String): String = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (tag.isNotEmpty()) Log.d(TAG, "$tag error: ${e.message}")
                ""
            }

            val providers = listOf(
                async { safeFetch("LRCLIB") { fetchLrclibSmart(cleanTitle, cleanArtist, album, durationSeconds) } },
                async { safeFetch("") { if (cleanTitle != title.trim() || cleanArtist != fullArtist) fetchLrclibSmart(title.trim(), fullArtist, album, durationSeconds) else "" } },
                async { safeFetch("NetEase") { fetchNeteaseLrc(cleanTitle, cleanArtist) } },
                async { safeFetch("") { if (cleanTitle != title.trim()) fetchNeteaseLrc(title.trim(), cleanArtist) else "" } },
                async { safeFetch("KuGou") { fetchKugouLrc(cleanTitle, cleanArtist, durationSeconds) } },
                async { safeFetch("QQMusic") { fetchQQMusicLrc(cleanTitle, cleanArtist) } },
                async { safeFetch("JioSaavn") { fetchJioSaavnLyrics(cleanTitle, cleanArtist, durationSeconds) } },
                async { safeFetch("Lyrist") { fetchLyristLyrics(cleanTitle, cleanArtist, durationSeconds) } },
                async { safeFetch("LyricsOvh") { fetchLyricsOvh(cleanTitle, cleanArtist, durationSeconds) } },
                async { safeFetch("ChartLyrics") { fetchChartLyrics(cleanTitle, cleanArtist, durationSeconds) } }
            )

            // Await in priority order and immediately cancel remaining in-flight HTTP calls
            // once a valid synced LRC arrives instead of blocking on slow fallback providers.
            var firstTimestamped: String? = null
            var firstFallback: String? = null
            for (i in providers.indices) {
                val res = providers[i].await()
                if (res.isBlank()) continue
                if (isValidSyncedLrc(res)) {
                    for (j in (i + 1) until providers.size) {
                        providers[j].cancel()
                    }
                    return@supervisorScope cleanLrcText(res)
                }
                if (firstTimestamped == null && res.contains("[") && res.contains("]") && res.length > 20) {
                    firstTimestamped = res
                } else if (firstFallback == null && res.length > 15) {
                    firstFallback = res
                }
            }

            if (firstTimestamped != null) return@supervisorScope cleanLrcText(firstTimestamped)
            if (firstFallback != null) return@supervisorScope cleanLrcText(firstFallback)

            ""
        }
    }

    private fun sanitizeLyricsTitle(raw: String): String {
        return raw.trim()
            .replace("’", "'").replace("‘", "'").replace("“", "\"").replace("”", "\"")
            .replace("–", "-").replace("—", "-")
            .replace(LEADING_TRACK_NUM_REGEX, "")
            .replace(AUDIO_EXT_REGEX, "")
            .replace(VIDEO_TAG_REGEX, "")
            .replace(FEAT_BRACKET_REGEX, "")
            .replace(REMASTER_BRACKET_REGEX, "")
            .replace(REMASTER_DASH_REGEX, "")
            .replace(SOUNDTRACK_FROM_QUOTED_REGEX, "")
            .replace(SOUNDTRACK_FROM_THE_REGEX, "")
            .replace(TRAILING_DASH_REGEX, "")
            .trim()
            .ifBlank { raw.trim() }
    }

    private fun sanitizeLyricsArtist(raw: String): String {
        val primary = raw.split(",", ";", "&", "feat.", "ft.", "Feat.", "Ft.", "featuring", "Featuring", "/", " x ", " X ", " with ", " With ")
            .firstOrNull() ?: raw
        return primary.trim()
            .replace("’", "'").replace("‘", "'")
            .replace(SPACE_BRACKET_REGEX, "")
            .trim()
            .ifBlank { raw.trim() }
    }

    private fun isValidSyncedLrc(lrc: String): Boolean {
        val iter = LRC_TIMESTAMP_REGEX.findAll(lrc).iterator()
        if (!iter.hasNext()) return false
        iter.next()
        if (!iter.hasNext()) return false
        if (lrc.contains("纯音乐") || lrc.contains("没有填词") || lrc.contains("Instrumental Only")) {
            return false
        }
        return true
    }

    private fun cleanLrcText(raw: String): String {
        val lines = raw.lines()
        val sb = StringBuilder(raw.length)
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            if (trimmed.contains("纯音乐") || trimmed.contains("没有填词")) continue
            val cleanedLine = trimmed.replace(LRC_WORD_TAG_REGEX, "")
            sb.append(cleanedLine).append('\n')
        }
        return sb.toString().trim()
    }

    private suspend fun fetchLrclibSmart(
        cleanTitle: String,
        cleanArtist: String,
        album: String,
        durationSeconds: Int
    ): String {
        return try {
            withTimeoutOrNull(4500L) {
                val encTitle = URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8.toString())
                val encArtist = URLEncoder.encode(cleanArtist, StandardCharsets.UTF_8.toString())

                val getUrl = "https://lrclib.net/api/get?artist_name=$encArtist&track_name=$encTitle" +
                    (if (album.isNotBlank()) "&album_name=" + URLEncoder.encode(album.trim(), StandardCharsets.UTF_8.toString()) else "")
                val getReq = Request.Builder().url(getUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                val getResult = executeCancellable(getReq) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val json = JSONObject(body)
                            val synced = json.optString("syncedLyrics", "")
                            if (synced.isNotBlank() && isValidSyncedLrc(synced)) return@executeCancellable synced
                            val plain = json.optString("plainLyrics", "")
                            if (plain.isNotBlank()) return@executeCancellable convertPlainToTimed(plain, durationSeconds)
                        }
                    }
                    ""
                }
                if (getResult.isNotBlank()) return@withTimeoutOrNull getResult

                val searchFieldUrl = "https://lrclib.net/api/search?track_name=$encTitle&artist_name=$encArtist"
                val searchFieldReq = Request.Builder().url(searchFieldUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                val fieldResult = executeCancellable(searchFieldReq) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        if (body.startsWith("[")) {
                            val array = JSONArray(body)
                            var bestSynced = ""
                            var bestPlain = ""
                            var bestScore = -1
                            for (i in 0 until array.length().coerceAtMost(6)) {
                                val item = array.optJSONObject(i) ?: continue
                                val itemSynced = item.optString("syncedLyrics", "")
                                val itemPlain = item.optString("plainLyrics", "")
                                val itemDur = item.optDouble("duration", 0.0)
                                var score = 0
                                if (itemSynced.isNotBlank()) score += 100
                                if (itemPlain.isNotBlank()) score += 20
                                if (durationSeconds > 0 && itemDur > 0) {
                                    val diff = kotlin.math.abs(itemDur - durationSeconds)
                                    if (diff <= 3.0) score += 50
                                    else if (diff <= 8.0) score += 25
                                }
                                if (score > bestScore) {
                                    bestScore = score
                                    if (itemSynced.isNotBlank()) bestSynced = itemSynced
                                    if (itemPlain.isNotBlank()) bestPlain = itemPlain
                                }
                            }
                            if (bestSynced.isNotBlank() && isValidSyncedLrc(bestSynced)) return@executeCancellable bestSynced
                            if (bestPlain.isNotBlank()) return@executeCancellable convertPlainToTimed(bestPlain, durationSeconds)
                        }
                    }
                    ""
                }
                if (fieldResult.isNotBlank()) return@withTimeoutOrNull fieldResult

                val encQuery = URLEncoder.encode("$cleanTitle $cleanArtist", StandardCharsets.UTF_8.toString())
                val searchGeneralUrl = "https://lrclib.net/api/search?q=$encQuery"
                val searchReq = Request.Builder().url(searchGeneralUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                executeCancellable(searchReq) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        if (body.startsWith("[")) {
                            val array = JSONArray(body)
                            for (i in 0 until array.length().coerceAtMost(5)) {
                                val item = array.optJSONObject(i) ?: continue
                                val synced = item.optString("syncedLyrics", "")
                                if (synced.isNotBlank() && isValidSyncedLrc(synced)) return@executeCancellable synced
                            }
                            for (i in 0 until array.length().coerceAtMost(3)) {
                                val item = array.optJSONObject(i) ?: continue
                                val plain = item.optString("plainLyrics", "")
                                if (plain.isNotBlank()) return@executeCancellable convertPlainToTimed(plain, durationSeconds)
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "LRCLIB smart search error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchKugouLrc(cleanTitle: String, cleanArtist: String, durationSeconds: Int): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encKw = URLEncoder.encode("$cleanTitle $cleanArtist", StandardCharsets.UTF_8.toString())
                val durationMs = if (durationSeconds > 0) durationSeconds * 1000 else 0
                val searchUrl = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$encKw" +
                    (if (durationMs > 0) "&duration=$durationMs" else "")
                val req = Request.Builder().url(searchUrl).header("User-Agent", BROWSER_USER_AGENT).build()

                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.contains("\"candidates\":[")) {
                            val json = JSONObject(body)
                            val candidates = json.optJSONArray("candidates")
                            if (candidates != null && candidates.length() > 0) {
                                val first = candidates.optJSONObject(0)
                                val id = first?.optString("id", "") ?: ""
                                val accesskey = first?.optString("accesskey", "") ?: ""
                                if (id.isNotBlank() && accesskey.isNotBlank()) {
                                    val downloadUrl = "https://krcs.kugou.com/download?ver=1&client=mobi&fmt=lrc&charset=utf8&id=$id&accesskey=$accesskey"
                                    val dReq = Request.Builder().url(downloadUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                                    val downloaded = executeCancellable(dReq) { dResp ->
                                        if (dResp.isSuccessful) {
                                            val dBody = dResp.body?.string() ?: ""
                                            val dJson = JSONObject(dBody)
                                            val b64Content = dJson.optString("content", "")
                                            if (b64Content.isNotBlank()) {
                                                val decodedBytes = Base64.decode(b64Content, Base64.DEFAULT)
                                                val lrcText = String(decodedBytes, StandardCharsets.UTF_8)
                                                if (lrcText.contains("[")) return@executeCancellable lrcText
                                            }
                                        }
                                        ""
                                    }
                                    if (downloaded.isNotBlank()) return@executeCancellable downloaded
                                }
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Kugou LRC fetch error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchQQMusicLrc(cleanTitle: String, cleanArtist: String): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encQuery = URLEncoder.encode("$cleanTitle $cleanArtist", StandardCharsets.UTF_8.toString())
                val searchUrl = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w=$encQuery&format=json&n=3"
                val req = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Referer", "https://y.qq.com")
                    .build()

                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val json = JSONObject(body)
                            val list = json.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
                            if (list != null && list.length() > 0) {
                                val songmid = list.optJSONObject(0)?.optString("songmid", "") ?: ""
                                if (songmid.isNotBlank()) {
                                    val lyricUrl = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$songmid&format=json&nobase64=1"
                                    val lReq = Request.Builder()
                                        .url(lyricUrl)
                                        .header("User-Agent", BROWSER_USER_AGENT)
                                        .header("Referer", "https://y.qq.com")
                                        .build()
                                    val fetched = executeCancellable(lReq) { lResp ->
                                        if (lResp.isSuccessful) {
                                            var lBody = lResp.body?.string() ?: ""
                                            if (lBody.startsWith("MusicJsonCallback(")) {
                                                lBody = lBody.removePrefix("MusicJsonCallback(").removeSuffix(")")
                                            }
                                            if (lBody.startsWith("{")) {
                                                val lyric = JSONObject(lBody).optString("lyric", "")
                                                if (lyric.isNotBlank()) {
                                                    val decoded = if (!lyric.contains("\n") && !lyric.contains("[")) {
                                                        try {
                                                            String(Base64.decode(lyric, Base64.DEFAULT), StandardCharsets.UTF_8)
                                                        } catch (e: Exception) {
                                                            Log.e(TAG, "Lyrics fallback error", e)
                                                            lyric
                                                        }
                                                    } else lyric
                                                    if (decoded.contains("[")) return@executeCancellable decoded
                                                }
                                            }
                                        }
                                        ""
                                    }
                                    if (fetched.isNotBlank()) return@executeCancellable fetched
                                }
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "QQ Music LRC fetch error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchLyricsOvh(cleanTitle: String, cleanArtist: String, durationSeconds: Int): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encTitle = URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8.toString())
                val encArtist = URLEncoder.encode(cleanArtist, StandardCharsets.UTF_8.toString())
                val url = "https://api.lyrics.ovh/v1/$encArtist/$encTitle"
                val req = Request.Builder().url(url).header("User-Agent", BROWSER_USER_AGENT).build()
                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val lyrics = JSONObject(body).optString("lyrics", "")
                            if (lyrics.isNotBlank()) return@executeCancellable convertPlainToTimed(lyrics, durationSeconds)
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Lyrics.ovh error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchChartLyrics(cleanTitle: String, cleanArtist: String, durationSeconds: Int): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encTitle = URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8.toString())
                val encArtist = URLEncoder.encode(cleanArtist, StandardCharsets.UTF_8.toString())
                val url = "https://api.chartlyrics.com/apiv1.asmx/SearchLyricDirect?artist=$encArtist&song=$encTitle"
                val req = Request.Builder().url(url).header("User-Agent", BROWSER_USER_AGENT).build()
                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.contains("<Lyric>") && body.contains("</Lyric>")) {
                            val start = body.indexOf("<Lyric>") + "<Lyric>".length
                            val end = body.indexOf("</Lyric>", start)
                            if (start in 0 until end) {
                                val lyric = body.substring(start, end).trim()
                                if (lyric.isNotBlank() && !lyric.equals("null", ignoreCase = true)) {
                                    return@executeCancellable convertPlainToTimed(lyric, durationSeconds)
                                }
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "ChartLyrics error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchNeteaseLrc(cleanTitle: String, cleanArtist: String): String {
        return try {
            withTimeoutOrNull(4500L) {
                val encQuery = URLEncoder.encode("$cleanTitle $cleanArtist", StandardCharsets.UTF_8.toString())
                val neteaseSearch = "https://music.163.com/api/search/get/web?csrf_token=&hlpretag=&hlposttag=&s=$encQuery&type=1&offset=0&total=true&limit=5"
                val req = Request.Builder()
                    .url(neteaseSearch)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Referer", "https://music.163.com")
                    .build()

                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val songs = JSONObject(body).optJSONObject("result")?.optJSONArray("songs")
                            if (songs != null && songs.length() > 0) {
                                for (i in 0 until songs.length().coerceAtMost(3)) {
                                    val songId = songs.optJSONObject(i)?.optLong("id", 0L) ?: 0L
                                    if (songId > 0) {
                                        val lyricUrl = "https://music.163.com/api/song/lyric?os=pc&id=$songId&lv=-1&kv=-1&tv=-1"
                                        val lyricReq = Request.Builder()
                                            .url(lyricUrl)
                                            .header("User-Agent", BROWSER_USER_AGENT)
                                            .header("Referer", "https://music.163.com")
                                            .build()
                                        val lrcResult = executeCancellable(lyricReq) { lResp ->
                                            if (lResp.isSuccessful) {
                                                val lBody = lResp.body?.string() ?: ""
                                                if (lBody.startsWith("{")) {
                                                    val lrcContent = JSONObject(lBody).optJSONObject("lrc")?.optString("lyric", "") ?: ""
                                                    if (lrcContent.isNotBlank() && isValidSyncedLrc(lrcContent)) return@executeCancellable lrcContent
                                                }
                                            }
                                            ""
                                        }
                                        if (lrcResult.isNotBlank()) return@executeCancellable lrcResult
                                    }
                                }
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Netease LRC fetch error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchJioSaavnLyrics(cleanTitle: String, cleanArtist: String, durationSeconds: Int): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encQuery = URLEncoder.encode("$cleanTitle $cleanArtist", StandardCharsets.UTF_8.toString())
                val jioSearch = "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&cc=in&p=1&n=5&q=$encQuery"
                val req = Request.Builder().url(jioSearch).header("User-Agent", BROWSER_USER_AGENT).build()
                executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val rawBody = resp.body?.string() ?: ""
                        val startIdx = rawBody.indexOf('{')
                        val endIdx = rawBody.lastIndexOf('}')
                        if (startIdx != -1 && endIdx > startIdx) {
                            val results = JSONObject(rawBody.substring(startIdx, endIdx + 1)).optJSONArray("results")
                            if (results != null && results.length() > 0) {
                                for (i in 0 until results.length().coerceAtMost(3)) {
                                    val item = results.optJSONObject(i) ?: continue
                                    val hasLyrics = item.optString("has_lyrics", "false").equals("true", ignoreCase = true)
                                    val songId = item.optString("id", "")
                                    if (hasLyrics && songId.isNotBlank()) {
                                        val lyricsUrl = "https://www.jiosaavn.com/api.php?__call=lyrics.getLyrics&ctx=web6dot0&_format=json&_marker=0&lyrics_id=$songId"
                                        val lyricReq = Request.Builder().url(lyricsUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                                        val lyricResult = executeCancellable(lyricReq) { lResp ->
                                            if (lResp.isSuccessful) {
                                                val lRaw = lResp.body?.string() ?: ""
                                                val lStart = lRaw.indexOf('{')
                                                val lEnd = lRaw.lastIndexOf('}')
                                                if (lStart != -1 && lEnd > lStart) {
                                                    val lyrics = JSONObject(lRaw.substring(lStart, lEnd + 1)).optString("lyrics", "")
                                                        .replace("<br>", "\n")
                                                        .replace("<br/>", "\n")
                                                        .replace("<br />", "\n")
                                                        .replace("&quot;", "\"")
                                                        .replace("&amp;", "&")
                                                        .replace("&#039;", "'")
                                                        .replace("&lt;", "<")
                                                        .replace("&gt;", ">")
                                                        .replace("&nbsp;", " ")
                                                    if (lyrics.isNotBlank() && lyrics.length > 20) {
                                                        return@executeCancellable convertPlainToTimed(lyrics, durationSeconds)
                                                    }
                                                }
                                            }
                                            ""
                                        }
                                        if (lyricResult.isNotBlank()) return@executeCancellable lyricResult
                                    }
                                }
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "JioSaavn lyrics error: ${e.message}")
            ""
        }
    }

    private suspend fun fetchLyristLyrics(cleanTitle: String, cleanArtist: String, durationSeconds: Int): String {
        return try {
            withTimeoutOrNull(4000L) {
                val encTitle = URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8.toString())
                val encArtist = URLEncoder.encode(cleanArtist, StandardCharsets.UTF_8.toString())
                val lyristUrl = "https://lyrist.vercel.app/api/$encTitle/$encArtist"
                val req = Request.Builder().url(lyristUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                val res1 = executeCancellable(req) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val lyrics = JSONObject(body).optString("lyrics", "")
                            if (lyrics.isNotBlank() && lyrics.length > 20) {
                                return@executeCancellable convertPlainToTimed(lyrics, durationSeconds)
                            }
                        }
                    }
                    ""
                }
                if (res1.isNotBlank()) return@withTimeoutOrNull res1

                val titleOnlyUrl = "https://lyrist.vercel.app/api/$encTitle"
                val req2 = Request.Builder().url(titleOnlyUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                executeCancellable(req2) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        if (body.startsWith("{")) {
                            val lyrics = JSONObject(body).optString("lyrics", "")
                            if (lyrics.isNotBlank() && lyrics.length > 20) {
                                return@executeCancellable convertPlainToTimed(lyrics, durationSeconds)
                            }
                        }
                    }
                    ""
                }
            } ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Lyrist mirror error: ${e.message}")
            ""
        }
    }

    private fun convertPlainToTimed(plain: String, totalDurationSec: Int): String {
        val rawLines = plain.lines()
        val cleanedLines = mutableListOf<String>()

        for (l in rawLines) {
            val t = l.trim()
            if (t.isBlank()) continue
            if (PLAIN_LYRICS_SKIP_PATTERNS.any { it.containsMatchIn(t) }) continue
            val normalized = t.replace(TRAILING_EMBED_REGEX, "").trim()
            if (normalized.isNotBlank()) {
                cleanedLines.add(normalized)
            }
        }

        if (cleanedLines.isEmpty()) return plain
        val dur = if (totalDurationSec > 0) totalDurationSec.toFloat() else 210f
        val interval = (dur * 0.88f) / cleanedLines.size.coerceAtLeast(1)
        val sb = StringBuilder(cleanedLines.size * 48)
        for (index in cleanedLines.indices) {
            val line = cleanedLines[index]
            val time = (3.5f + index * interval).coerceAtMost(dur - 2f)
            val min = (time / 60f).toInt()
            val sec = (time % 60f).toInt()
            val frac = ((time - time.toInt()) * 100f).toInt()
            sb.append('[')
            if (min < 10) sb.append('0')
            sb.append(min).append(':')
            if (sec < 10) sb.append('0')
            sb.append(sec).append('.')
            if (frac < 10) sb.append('0')
            sb.append(frac).append("] ").append(line).append('\n')
        }
        return sb.toString()
    }
}
