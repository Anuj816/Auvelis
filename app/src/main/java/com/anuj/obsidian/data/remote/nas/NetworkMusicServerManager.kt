package com.anuj.obsidian.data.remote.nas

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class ServerType(val displayName: String) {
    SUBSONIC("Subsonic / Navidrome / Jellyfin"),
    WEBDAV("WebDAV / Nextcloud / Synology"),
    DIRECT_HTTP("HTTP Lossless Audio Stream")
}

data class NasServerConfig(
    val id: String,
    val name: String,
    val serverType: ServerType,
    val serverUrl: String,
    val username: String = "",
    val tokenOrPassword: String = "",
    val isEnabled: Boolean = true,
    val lastConnectedTimeMs: Long = 0L
)

object NetworkMusicServerManager {
    private const val TAG = "NetworkMusicServer"
    private const val PREFS_NAME = "obsidian_nas_servers"
    private const val KEY_SERVERS_JSON = "servers_json"

    private val _servers = MutableStateFlow<List<NasServerConfig>>(emptyList())
    val servers: StateFlow<List<NasServerConfig>> = _servers.asStateFlow()

    private val URL_USERINFO_REGEX = Regex("""(https?://)([^/\s:@]+):([^@\s/]+)@""", RegexOption.IGNORE_CASE)
    private val URL_SECRET_PARAM_REGEX = Regex(
        """([?&](?:p|password|pass|pwd|t|token|s|salt|api_key|apikey|api_sig|sk|secret|auth|session|tokenOrPassword|pin)=)[^&\s]+""",
        RegexOption.IGNORE_CASE
    )
    private val UNSAFE_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")

    internal fun redactUrlSecrets(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(URL_USERINFO_REGEX, "$1[REDACTED]@")
            .replace(URL_SECRET_PARAM_REGEX, "$1[REDACTED]")
    }

    private fun sanitizeThrowable(t: Throwable): Throwable {
        val msg = t.message ?: return t
        val redacted = redactUrlSecrets(msg)
        return if (redacted == msg) t else RuntimeException(redacted)
    }

    fun init(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonStr = prefs.getString(KEY_SERVERS_JSON, null)
            if (!jsonStr.isNullOrBlank()) {
                val array = JSONArray(jsonStr)
                val list = mutableListOf<NasServerConfig>()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim()
                    val serverUrl = obj.optString("serverUrl", "").trim()
                    if (id.isBlank() || serverUrl.isBlank()) continue
                    val serverType = runCatching {
                        ServerType.valueOf(obj.optString("serverType", ServerType.SUBSONIC.name))
                    }.getOrDefault(ServerType.SUBSONIC)
                    list.add(
                        NasServerConfig(
                            id = id,
                            name = name.ifBlank { serverUrl },
                            serverType = serverType,
                            serverUrl = serverUrl,
                            username = obj.optString("username", ""),
                            tokenOrPassword = obj.optString("tokenOrPassword", ""),
                            isEnabled = obj.optBoolean("isEnabled", true),
                            lastConnectedTimeMs = obj.optLong("lastConnectedTimeMs", 0L)
                        )
                    )
                }
                _servers.value = list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load NAS servers: ${e.message}")
        }
    }

    fun saveServer(context: Context, server: NasServerConfig) {
        val current = _servers.value.filter { it.id != server.id } + server
        _servers.value = current
        persist(context, current)
    }

    fun removeServer(context: Context, serverId: String) {
        val current = _servers.value.filter { it.id != serverId }
        _servers.value = current
        persist(context, current)
    }

    suspend fun syncServerCatalog(
        context: Context,
        config: NasServerConfig,
        trackDao: TrackDao
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val discovered: List<DownloadedTrack> = when (config.serverType) {
                ServerType.SUBSONIC -> {
                    val client = SubsonicClient(config.serverUrl, config.username, config.tokenOrPassword)
                    val songs = client.searchSongs(query = "", count = 250).getOrThrow()
                    songs.map { client.toDownloadedTrack(it, config.name) }
                }
                ServerType.WEBDAV -> {
                    val client = WebDavClient(config.serverUrl, config.username, config.tokenOrPassword)
                    client.listAudioFiles(serverName = config.name, maxDepth = 3, maxTracks = 250).getOrThrow()
                }
                ServerType.DIRECT_HTTP -> {
                    val normalized = LanHttpTransport.normalizeServerUrl(config.serverUrl)
                    if (normalized.isBlank()) {
                        emptyList()
                    } else {
                        val ext = normalized.substringAfterLast('.', "flac").substringBefore('?').uppercase()
                        listOf(
                            DownloadedTrack(
                                title = config.name.ifBlank { "HTTP Audio Stream" },
                                artist = "Network Stream",
                                album = normalized.substringAfter("://").substringBefore("/"),
                                durationSeconds = 0,
                                format = ext.take(6).ifBlank { "STREAM" },
                                localFilePath = normalized,
                                providerSource = "HTTP Stream: ${config.name}",
                                tagsLoaded = true
                            )
                        )
                    }
                }
            }

            if (discovered.isEmpty()) {
                return@withContext Result.success(0)
            }

            val existingPaths = HashSet<String>()
            trackDao.forEachTrackPage(500) { page ->
                for (t in page) {
                    existingPaths.add(t.localFilePath.trim().lowercase())
                }
            }
            val newTracks = discovered.filter { it.localFilePath.trim().lowercase() !in existingPaths }
            if (newTracks.isNotEmpty()) {
                trackDao.insertTracks(newTracks)
            }
            saveServer(context, config.copy(lastConnectedTimeMs = System.currentTimeMillis()))
            Result.success(newTracks.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val safeErr = sanitizeThrowable(e)
            ObsidianCrashLogger.logException(safeErr, "NetworkMusicServerManager.syncServerCatalog")
            Result.failure(safeErr)
        }
    }

    /**
     * Downloads a remote HTTP/NAS track atomically into app-private offline storage and updates Room.
     */
    suspend fun pinTrackOffline(
        context: Context,
        track: DownloadedTrack,
        trackDao: TrackDao
    ): Result<DownloadedTrack> = withContext(Dispatchers.IO) {
        try {
            val remoteUrl = track.localFilePath.trim()
            if (!remoteUrl.startsWith("http://", ignoreCase = true) && !remoteUrl.startsWith("https://", ignoreCase = true)) {
                return@withContext Result.success(track)
            }

            val headers = mutableMapOf<String, String>()
            val matchedServer = _servers.value.firstOrNull { srv ->
                val base = LanHttpTransport.normalizeServerUrl(srv.serverUrl)
                base.isNotBlank() && remoteUrl.startsWith(base, ignoreCase = true)
            }
            if (matchedServer?.serverType == ServerType.WEBDAV) {
                WebDavClient(matchedServer.serverUrl, matchedServer.username, matchedServer.tokenOrPassword)
                    .getBasicAuthHeader()?.let { headers["Authorization"] = it }
            }

            val resp = LanHttpTransport.request(remoteUrl, method = "GET", headers = headers, timeoutMs = 45000)
            if (!resp.isSuccessful || resp.bodyBytes.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Download failed (HTTP ${resp.code})"))
            }

            val ext = track.format.lowercase().ifBlank { "flac" }
            val safeName = "${track.artist}_${track.title}".replace(UNSAFE_FILENAME_REGEX, "_").take(64)
            val offlineDir = File(context.filesDir, "nas_offline").apply { mkdirs() }
            val tmpFile = File(offlineDir, "${safeName}_${System.currentTimeMillis()}.$ext.tmp")
            val destFile = File(offlineDir, "${safeName}_${track.id}.$ext")

            tmpFile.outputStream().use { it.write(resp.bodyBytes) }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }

            val updated = track.copy(
                localFilePath = destFile.absolutePath,
                fileSizeMb = destFile.length() / (1024f * 1024f),
                providerSource = if (track.providerSource.contains("Offline", ignoreCase = true)) {
                    track.providerSource
                } else {
                    "${track.providerSource} (Offline)"
                }
            )
            trackDao.updateTrack(updated)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val safeErr = sanitizeThrowable(e)
            ObsidianCrashLogger.logException(safeErr, "NetworkMusicServerManager.pinTrackOffline")
            Result.failure(safeErr)
        }
    }

    private fun persist(context: Context, list: List<NasServerConfig>) {
        try {
            val array = JSONArray()
            list.forEach { s ->
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("serverType", s.serverType.name)
                    put("serverUrl", s.serverUrl)
                    put("username", s.username)
                    put("tokenOrPassword", s.tokenOrPassword)
                    put("isEnabled", s.isEnabled)
                    put("lastConnectedTimeMs", s.lastConnectedTimeMs)
                }
                array.put(obj)
            }
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_SERVERS_JSON, array.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save NAS servers: ${e.message}")
        }
    }
}
