package com.anuj.obsidian.data.remote.nas

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.SecretPrefsCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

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

    private val secretCrypto = SecretPrefsCrypto()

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
                var hasLegacyPlaintextSecret = false
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim()
                    val serverUrl = obj.optString("serverUrl", "").trim()
                    if (id.isBlank() || serverUrl.isBlank()) continue
                    val serverType = runCatching {
                        ServerType.valueOf(obj.optString("serverType", ServerType.SUBSONIC.name))
                    }.getOrDefault(ServerType.SUBSONIC)
                    val storedSecret = obj.optString("tokenOrPassword", "")
                    val secret = when {
                        storedSecret.isEmpty() -> ""
                        storedSecret.startsWith(SecretPrefsCrypto.PREFIX) -> secretCrypto.decrypt(storedSecret).orEmpty()
                        else -> {
                            // Legacy plaintext: keep it usable this session, re-encrypt when persisting below.
                            hasLegacyPlaintextSecret = true
                            storedSecret
                        }
                    }
                    list.add(
                        NasServerConfig(
                            id = id,
                            name = name.ifBlank { serverUrl },
                            serverType = serverType,
                            serverUrl = serverUrl,
                            username = obj.optString("username", ""),
                            tokenOrPassword = secret,
                            isEnabled = obj.optBoolean("isEnabled", true),
                            lastConnectedTimeMs = obj.optLong("lastConnectedTimeMs", 0L)
                        )
                    )
                }
                _servers.value = list
                if (hasLegacyPlaintextSecret) {
                    // Encrypts in place; if encryption is unavailable the credential is dropped from disk
                    // but stays in memory for this session (same policy as SettingsRepository.putSecret).
                    persist(context, list)
                }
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

    /**
     * Mints a fresh authenticated Subsonic stream URL for a persisted
     * `auvelis-subsonic:<serverId>:<songId>` ref, or null when the ref/server is unknown.
     * The salted URL is intentionally never persisted.
     */
    fun resolveStreamUrl(ref: String): String? {
        val raw = ref.trim()
        if (!raw.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)) return null
        val body = raw.substring(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX.length)
        val serverId = body.substringBefore(':', "")
        val songId = body.substringAfter(':', "")
        if (serverId.isBlank() || songId.isBlank()) return null
        val server = _servers.value.firstOrNull {
            it.id == serverId && it.isEnabled && it.serverType == ServerType.SUBSONIC
        } ?: return null
        return SubsonicClient(server.serverUrl, server.username, server.tokenOrPassword)
            .getStreamUrl(songId, rawLossless = true)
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
                    songs.map { client.toDownloadedTrack(it, config.name, config.id) }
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

            // Rewrite legacy salted Subsonic stream URLs of this server into credential-free refs,
            // so upgrading does not duplicate every existing track on the next sync.
            val normalizedBase = LanHttpTransport.normalizeServerUrl(config.serverUrl)
            if (config.serverType == ServerType.SUBSONIC && normalizedBase.isNotBlank()) {
                val legacyStreamPrefix = "$normalizedBase/rest/stream.view"
                trackDao.forEachTrackPage(500) { page ->
                    for (t in page) {
                        val stored = t.localFilePath.trim()
                        if (!stored.startsWith(legacyStreamPrefix, ignoreCase = true)) continue
                        val songId = stored.substringAfter("?", "")
                            .split('&')
                            .firstOrNull { it.substringBefore('=').equals("id", ignoreCase = true) }
                            ?.substringAfter('=', "")
                            ?.takeIf { it.isNotBlank() }
                            ?: continue
                        trackDao.updateTrack(
                            t.copy(localFilePath = "${DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX}${config.id}:$songId")
                        )
                    }
                }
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
            val rawSource = track.localFilePath.trim()
            val remoteUrl = if (rawSource.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)) {
                resolveStreamUrl(rawSource)
                    ?: return@withContext Result.failure(IllegalStateException("Subsonic server unavailable for this track"))
            } else {
                rawSource
            }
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

            val ext = track.format.lowercase().ifBlank { "flac" }
            val safeName = "${track.artist}_${track.title}".replace(UNSAFE_FILENAME_REGEX, "_").take(64)
            val offlineDir = File(context.filesDir, "nas_offline").apply { mkdirs() }
            val tmpFile = File(offlineDir, "${safeName}_${System.currentTimeMillis()}.$ext.tmp")
            val destFile = File(offlineDir, "${safeName}_${track.id}.$ext")

            var renamed = false
            try {
                val bytesWritten = LanHttpTransport.downloadToFile(
                    urlString = remoteUrl,
                    destFile = tmpFile,
                    headers = headers,
                    timeoutMs = 45000,
                    // Offline audio regularly exceeds the 16 MB in-memory response cap.
                    maxBytes = 2L * 1024L * 1024L * 1024L
                )
                if (bytesWritten <= 0L) throw IOException("Downloaded file is empty")
                // Atomic replace on the same filesystem: the previous good file survives any failure above.
                if (!tmpFile.renameTo(destFile)) throw IOException("Failed to move downloaded file into place")
                renamed = true
            } finally {
                if (!renamed) tmpFile.delete()
            }

            val updated = track.copy(
                lyrics = if (track.lyrics.isNotBlank() || track.id <= 0L) {
                    track.lyrics
                } else {
                    trackDao.getLyricsForTrack(track.id).orEmpty()
                },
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
                val encryptedSecret = secretCrypto.encrypt(s.tokenOrPassword)
                if (encryptedSecret == null) {
                    Log.w(TAG, "Credential encryption unavailable; storing no credential for ${s.name}")
                }
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("serverType", s.serverType.name)
                    put("serverUrl", s.serverUrl)
                    put("username", s.username)
                    put("tokenOrPassword", encryptedSecret ?: "")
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
