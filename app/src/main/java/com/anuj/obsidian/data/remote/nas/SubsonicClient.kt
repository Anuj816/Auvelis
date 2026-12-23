package com.anuj.obsidian.data.remote.nas

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.formatHexBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Subsonic / OpenSubsonic / Navidrome / Jellyfin / Gonic Client.
 * Implements OpenSubsonic REST API with token+salt MD5 authentication and LAN-aware HTTP/HTTPS.
 */
class SubsonicClient(
    val serverUrl: String,
    val username: String,
    val tokenOrPassword: String,
    val isPlainPassword: Boolean = false
) {
    private val clientVersion = "1.16.1"
    private val appName = "AuvelisAudio"

    private fun cleanBaseUrl(): String = LanHttpTransport.normalizeServerUrl(serverUrl)

    private fun buildAuthParams(): String {
        val u = URLEncoder.encode(username, "UTF-8")
        val v = URLEncoder.encode(clientVersion, "UTF-8")
        val c = URLEncoder.encode(appName, "UTF-8")

        return if (isPlainPassword) {
            val p = URLEncoder.encode(tokenOrPassword, "UTF-8")
            "u=$u&p=$p&v=$v&c=$c&f=json"
        } else {
            val salt = generateSalt()
            val token = md5(tokenOrPassword + salt)
            "u=$u&t=$token&s=$salt&v=$v&c=$c&f=json"
        }
    }

    private fun generateSalt(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = SecureRandom()
        val sb = StringBuilder(12)
        for (i in 0 until 12) {
            sb.append(chars[rnd.nextInt(chars.length)])
        }
        return sb.toString()
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray(Charsets.UTF_8))
        return formatHexBytes(digest)
    }

    suspend fun ping(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val base = cleanBaseUrl()
            val endpoint = "$base/rest/ping.view?${buildAuthParams()}"
            val resp = LanHttpTransport.request(endpoint, method = "GET", timeoutMs = 8000)
            val json = JSONObject(resp.bodyString())
            val subResponse = json.optJSONObject("subsonic-response")
            val status = subResponse?.optString("status") ?: "failed"
            val version = subResponse?.optString("version") ?: "1.16"

            if (status == "ok") {
                Result.success("Connected (Subsonic API v$version)")
            } else {
                val error = subResponse?.optJSONObject("error")?.optString("message") ?: "Server returned status: $status"
                Result.failure(Exception(error))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getArtists(): Result<List<NasArtist>> = withContext(Dispatchers.IO) {
        try {
            val base = cleanBaseUrl()
            val endpoint = "$base/rest/getArtists.view?${buildAuthParams()}"
            val resp = LanHttpTransport.request(endpoint, method = "GET", timeoutMs = 10000)
            val json = JSONObject(resp.bodyString())
            val artistsArray = json.optJSONObject("subsonic-response")
                ?.optJSONObject("artists")
                ?.optJSONArray("index")

            val list = mutableListOf<NasArtist>()
            if (artistsArray != null) {
                for (i in 0 until artistsArray.length()) {
                    val indexObj = artistsArray.optJSONObject(i) ?: continue
                    val arts = indexObj.optJSONArray("artist") ?: continue
                    for (j in 0 until arts.length()) {
                        val art = arts.optJSONObject(j) ?: continue
                        val artistId = art.optString("id", "").trim()
                        val artistName = art.optString("name", "").trim()
                        if (artistId.isBlank() || artistName.isBlank()) continue
                        list.add(
                            NasArtist(
                                id = artistId,
                                name = artistName,
                                albumCount = art.optInt("albumCount", 0)
                            )
                        )
                    }
                }
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun searchSongs(query: String = "", count: Int = 200): Result<List<NasSong>> = withContext(Dispatchers.IO) {
        try {
            val base = cleanBaseUrl()
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val endpoint = "$base/rest/search3.view?query=$encodedQ&songCount=$count&artistCount=0&albumCount=0&${buildAuthParams()}"
            val resp = LanHttpTransport.request(endpoint, method = "GET", timeoutMs = 12000)
            val json = JSONObject(resp.bodyString())
            val songsArray = json.optJSONObject("subsonic-response")
                ?.optJSONObject("searchResult3")
                ?.optJSONArray("song")

            val songs = mutableListOf<NasSong>()
            if (songsArray != null) {
                for (i in 0 until songsArray.length()) {
                    val s = songsArray.optJSONObject(i) ?: continue
                    val songId = s.optString("id")
                    if (songId.isBlank()) continue
                    songs.add(
                        NasSong(
                            id = songId,
                            title = s.optString("title", "Unknown Track"),
                            artist = s.optString("artist", "Unknown Artist"),
                            album = s.optString("album", "Unknown Album"),
                            durationSeconds = s.optInt("duration", 0),
                            trackNumber = s.optInt("track", 1),
                            suffix = s.optString("suffix", "flac").uppercase(),
                            bitRate = s.optInt("bitRate", 1411),
                            coverArtId = s.optString("coverArt", "").ifBlank { null }
                        )
                    )
                }
            }
            Result.success(songs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun toDownloadedTrack(song: NasSong, serverName: String, serverId: String): DownloadedTrack {
        val artUrl = song.coverArtId?.let { getCoverArtUrl(it, 600) }.orEmpty()
        val format = song.suffix.ifBlank { "FLAC" }.uppercase()
        val isLossless = format in setOf("FLAC", "WAV", "ALAC", "AIFF", "DSF")
        return DownloadedTrack(
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationSeconds = song.durationSeconds,
            format = format,
            bitDepth = if (isLossless) "16-bit" else "",
            sampleRate = "44.1 kHz",
            bitrateKbps = if (song.bitRate > 0) song.bitRate else if (isLossless) 1411 else 320,
            albumArtUrl = artUrl,
            // Never persist the salted auth URL: store a credential-free ref and mint the URL at play time.
            localFilePath = "${DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX}$serverId:${song.id}",
            trackNumber = song.trackNumber.coerceAtLeast(1),
            providerSource = "Subsonic: $serverName",
            tagsLoaded = true
        )
    }

    fun getStreamUrl(songId: String, rawLossless: Boolean = true): String {
        val base = cleanBaseUrl()
        val formatParam = if (rawLossless) "&format=raw" else ""
        return "$base/rest/stream.view?id=$songId&${buildAuthParams()}$formatParam"
    }

    fun getCoverArtUrl(coverArtId: String, size: Int = 500): String {
        val base = cleanBaseUrl()
        return "$base/rest/getCoverArt.view?id=$coverArtId&size=$size&${buildAuthParams()}"
    }
}

data class NasArtist(
    val id: String,
    val name: String,
    val albumCount: Int = 0
)

data class NasSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSeconds: Int,
    val trackNumber: Int = 1,
    val suffix: String = "flac",
    val bitRate: Int = 0,
    val coverArtId: String? = null
)
