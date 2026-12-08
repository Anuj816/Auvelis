package com.anuj.obsidian.data.remote.providers

import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

object PublicStreamProvider {
    private const val TAG = "PublicStreamProvider"

    suspend fun resolveStreamUrl(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null
        val query = URLEncoder.encode("$title $artist", "UTF-8")
        val url = "https://itunes.apple.com/search?term=$query&entity=song&limit=1"
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SpotiFLAC-Client/2.5.0")
                .build()

            MusicApiService.apiClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@use null
                    val json = JSONObject(body)
                    val array = json.optJSONArray("results") ?: return@use null
                    if (array.length() > 0) {
                        return@withContext array.optJSONObject(0)
                            ?.optString("previewUrl", "")
                            ?.takeIf { it.isNotBlank() }
                    }
                } else {
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = "Apple-iTunes",
                        operation = "PublicStreamProvider.resolveStreamUrl",
                        url = url,
                        statusCode = response.code
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = "Apple-iTunes",
                operation = "PublicStreamProvider.resolveStreamUrl",
                url = url,
                throwable = e
            )
        }
        return@withContext null
    }
}
