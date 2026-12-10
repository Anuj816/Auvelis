package com.anuj.obsidian.data.remote.providers

import android.util.Log
import com.anuj.obsidian.data.remote.MusicApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

object LyricsProvider {
    private const val TAG = "LyricsProvider"

    suspend fun fetchSyncedLyrics(title: String, artist: String, durationSec: Int = 210): String = withContext(Dispatchers.IO) {
        if (title.isBlank() || artist.isBlank()) return@withContext ""

        try {
            val encTitle = URLEncoder.encode(title, "UTF-8")
            val encArtist = URLEncoder.encode(artist, "UTF-8")
            val url = "https://lrclib.net/api/get?artist_name=$encArtist&track_name=$encTitle"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SpotiFLAC-Client/2.5.0")
                .build()

            MusicApiService.apiClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@use
                    val json = JSONObject(body)
                    val syncedLrc = json.optString("syncedLyrics", "")
                    if (syncedLrc.isNotBlank()) {
                        return@withContext syncedLrc
                    }
                    val plainLrc = json.optString("plainLyrics", "")
                    if (plainLrc.isNotBlank()) {
                        return@withContext convertPlainToLrc(plainLrc, durationSec)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "LRCLIB fetch failed: ${e.message}")
        }

        return@withContext ""
    }

    private fun convertPlainToLrc(plain: String, durationSec: Int): String {
        val lines = plain.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""

        val safeDuration = durationSec.coerceAtLeast(30)
        val stepSec = (safeDuration.toFloat() / (lines.size + 2)).coerceAtLeast(3f)
        val sb = StringBuilder(lines.size * 48)
        for (idx in lines.indices) {
            val totalSec = idx * stepSec
            val min = (totalSec / 60f).toInt()
            val sec = (totalSec % 60f).toInt()
            val ms = ((totalSec - totalSec.toInt()) * 100f).toInt()
            sb.append('[')
            if (min < 10) sb.append('0')
            sb.append(min).append(':')
            if (sec < 10) sb.append('0')
            sb.append(sec).append('.')
            if (ms < 10) sb.append('0')
            sb.append(ms).append("] ").append(lines[idx]).append('\n')
        }
        return sb.toString()
    }

    fun generateFallbackLrc(title: String, artist: String, durationSec: Int): String = ""
}
