package com.anuj.obsidian.data.remote.providers

import android.annotation.SuppressLint
import android.util.Base64
import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics
import com.anuj.obsidian.data.remote.executeCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

object JioSaavnProvider {
    private const val TAG = "JioSaavnProvider"
    private const val DES_KEY = "38346591"

    private val client: OkHttpClient by lazy {
        com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .dns(ProviderNetworkDiagnostics.DiagnosticFallbackDns)
            .eventListenerFactory(ProviderNetworkDiagnostics.eventListenerFactory)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val MIRROR_APIS = listOf(
        "https://saavn.dev/api",
        "https://jiosaavn-api-privatecvc2.vercel.app",
        "https://jiosaavn-api-private-us.vercel.app"
    )

    /**
     * Decrypts JioSaavn's DES-ECB Base64 `encrypted_media_url` into a direct full-length stream URL.
     * Respects `prefer320` so tracks without a 320kbps encode default to `_160.mp4` first.
     */
    @SuppressLint("GetInstance") // Required to decrypt JioSaavn API's legacy DES-ECB encrypted_media_url payloads
    fun decryptSaavnUrl(encryptedUrl: String, prefer320: Boolean = true): String {
        if (encryptedUrl.isBlank()) return ""
        return try {
            val cleanInput = encryptedUrl.trim()
            val encryptedBytes = Base64.decode(cleanInput, Base64.DEFAULT)
            val keySpec = SecretKeySpec(DES_KEY.toByteArray(Charsets.UTF_8), "DES")
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec)
            val decryptedBytes = cipher.doFinal(encryptedBytes)
            var rawUrl = String(decryptedBytes, Charsets.UTF_8).trim()
            rawUrl = rawUrl.replace("http://", "https://")
                .replace("preview.saavncdn.com", "aac.saavncdn.com")
                .replace("h.saavncdn.com", "aac.saavncdn.com")
            val targetMp4 = if (prefer320) "_320.mp4" else "_160.mp4"
            val targetM4a = if (prefer320) "_320.m4a" else "_160.m4a"
            rawUrl = rawUrl
                .replace("_96_p.mp4", targetMp4)
                .replace("_160_p.mp4", targetMp4)
                .replace("_96.mp4", targetMp4)
                .replace("_160.mp4", targetMp4)
                .replace("_320.mp4", targetMp4)
                .replace("_96.m4a", targetM4a)
                .replace("_160.m4a", targetM4a)
                .replace("_320.m4a", targetM4a)
            rawUrl
        } catch (e: Exception) {
            Log.d(TAG, "decryptSaavnUrl failed: ${e.message}")
            ""
        }
    }

    /**
     * Transforms a JioSaavn preview URL (`preview.saavncdn.com/..._96_p.mp4`) into a full-length CDN stream URL.
     */
    fun transformToFullLengthSaavnUrl(rawUrl: String, prefer320: Boolean = true): String {
        if (rawUrl.isBlank()) return ""
        var url = rawUrl.trim().replace("\\/", "/").replace("http://", "https://")
        url = url.replace("preview.saavncdn.com", "aac.saavncdn.com")
            .replace("h.saavncdn.com", "aac.saavncdn.com")
        val targetMp4 = if (prefer320) "_320.mp4" else "_160.mp4"
        val targetM4a = if (prefer320) "_320.m4a" else "_160.m4a"
        url = url.replace("_96_p.mp4", targetMp4)
            .replace("_96_p.m4a", targetM4a)
            .replace("_160_p.mp4", targetMp4)
            .replace("_96.mp4", targetMp4)
            .replace("_160.mp4", targetMp4)
            .replace("_320.mp4", targetMp4)
        return url
    }

    /**
     * Returns ordered candidate URLs (320kbps -> 160kbps -> 96kbps or 160kbps -> 320kbps -> 96kbps)
     * for resilient fallback when a specific bitrate encode is missing on the CDN.
     */
    fun getFallbackCandidateUrls(primaryUrl: String): List<String> {
        if (primaryUrl.isBlank()) return emptyList()
        val candidates = mutableListOf<String>()
        primaryUrl.split(",").map { it.trim() }.filter { it.startsWith("http") }.forEach { url ->
            candidates.add(url)
            when {
                url.contains("_320.") -> {
                    candidates.add(url.replace("_320.", "_160."))
                    candidates.add(url.replace("_320.", "_96."))
                }
                url.contains("_160.") -> {
                    candidates.add(url.replace("_160.", "_96."))
                    candidates.add(url.replace("_160.", "_320."))
                }
                url.contains("_96.") -> {
                    candidates.add(url.replace("_96.", "_160."))
                    candidates.add(url.replace("_96.", "_320."))
                }
            }
        }
        return candidates.distinct()
    }

    suspend fun searchTracks(query: String, limit: Int = 20): List<SearchResultItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")

        // 1. Official JioSaavn API with DES decryption (fastest and most reliable, includes mirror fallback)
        try {
            val officialResults = MusicApiService.fetchSaavnTracks(encoded)
                .filter { it.streamUrl.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.streamUrl) }
            if (officialResults.isNotEmpty()) {
                return@withContext officialResults.take(limit)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = "JioSaavn-Official",
                operation = "searchTracks(query=$query)",
                url = "https://www.jiosaavn.com/api.php",
                throwable = e
            )
        }

        // 2. Fallback to Mirror APIs
        fetchFromMirrors(encoded, limit)
    }

    suspend fun fetchFromMirrors(encodedQuery: String, limit: Int = 20): List<SearchResultItem> = withContext(Dispatchers.IO) {
        for (baseUrl in MIRROR_APIS) {
            val url = "$baseUrl/search/songs?query=$encodedQuery&limit=$limit"
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                    .header("Accept", "application/json")
                    .build()

                val results = client.executeCancellable(request) { response ->
                    if (!response.isSuccessful) {
                        ProviderNetworkDiagnostics.logProviderHttpStatus(
                            provider = "JioSaavn-Mirror",
                            operation = "fetchFromMirrors",
                            url = url,
                            statusCode = response.code,
                            responseSnippet = response.message
                        )
                        return@executeCancellable emptyList<SearchResultItem>()
                    }
                    val body = response.body?.string() ?: return@executeCancellable emptyList<SearchResultItem>()
                    parseMirrorSearchResponse(body)
                }

                val availableOnly = results.filter {
                    it.streamUrl.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.streamUrl)
                }
                if (availableOnly.isNotEmpty()) return@withContext availableOnly.take(limit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderNetworkDiagnostics.logProviderFailure(
                    provider = "JioSaavn-Mirror",
                    operation = "fetchFromMirrors",
                    url = url,
                    throwable = e
                )
            }
        }
        emptyList()
    }

    private fun parseMirrorSearchResponse(jsonStr: String): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        try {
            val root = JSONObject(jsonStr)
            val dataObj = root.optJSONObject("data") ?: return emptyList()
            val resultsArr = dataObj.optJSONArray("results") ?: return emptyList()

            for (i in 0 until resultsArr.length()) {
                val item = resultsArr.optJSONObject(i) ?: continue
                val id = item.optString("id")
                val title = cleanHtml(item.optString("name", item.optString("title", "Unknown")))
                val albumObj = item.optJSONObject("album")
                val album = cleanHtml(albumObj?.optString("name") ?: item.optString("album", "Single"))
                val duration = item.optInt("duration", 210).let { if (it > 45) it else 210 }
                val year = item.optString("year", "2024")

                val artist = extractArtists(item)
                val coverUrl = extractHighestQualityImage(item.optJSONArray("image"))
                val streamUrl = extractHighestQualityStream(item.optJSONArray("downloadUrl"))
                val playCount = item.optLong("playCount", 0L).takeIf { it > 0L }
                    ?: item.optString("playCount").filter { it.isDigit() }.toLongOrNull()
                    ?: item.optLong("play_count", 0L).takeIf { it > 0L }
                    ?: item.optString("play_count").filter { it.isDigit() }.toLongOrNull()
                    ?: ((resultsArr.length() - i).coerceAtLeast(1) * 20_000L)

                if (streamUrl.isNotBlank() && MusicApiService.isSafeFullLengthUrl(streamUrl)) {
                    list.add(
                        SearchResultItem(
                            id = "saavn_$id",
                            title = title,
                            artist = artist,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = coverUrl,
                            bitDepth = "16-bit",
                            sampleRate = "44.1 kHz",
                            provider = "JioSaavn Lossless",
                            releaseYear = year,
                            streamUrl = streamUrl,
                            popularityScore = playCount
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing JioSaavn response", e)
        }
        return list.sortedByDescending { it.popularityScore }
    }

    private fun extractArtists(item: JSONObject): String {
        val artistsObj = item.optJSONObject("artists")
        if (artistsObj != null) {
            val primary = artistsObj.optJSONArray("primary")
            if (primary != null && primary.length() > 0) {
                val names = mutableListOf<String>()
                for (i in 0 until primary.length()) {
                    val name = primary.optJSONObject(i)?.optString("name").orEmpty()
                    if (name.isNotBlank()) names.add(cleanHtml(name))
                }
                if (names.isNotEmpty()) return names.joinToString(", ")
            }
        }
        val primaryArtists = item.optString("primaryArtists")
        if (primaryArtists.isNotBlank()) return cleanHtml(primaryArtists)
        return "Unknown Artist"
    }

    private fun extractHighestQualityImage(images: JSONArray?): String {
        if (images == null || images.length() == 0) return ""
        val lastObj = images.optJSONObject(images.length() - 1) ?: return ""
        return lastObj.optString("url", lastObj.optString("link", ""))
    }

    private fun extractHighestQualityStream(downloads: JSONArray?): String {
        if (downloads == null || downloads.length() == 0) return ""
        for (i in downloads.length() - 1 downTo 0) {
            val obj = downloads.optJSONObject(i) ?: continue
            val url = obj.optString("url", obj.optString("link", ""))
            if (url.isNotBlank()) return url
        }
        return ""
    }

    private fun cleanHtml(text: String): String {
        return text
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
    }
}
