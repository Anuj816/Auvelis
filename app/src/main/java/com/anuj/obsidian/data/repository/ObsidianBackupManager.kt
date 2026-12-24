package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.anuj.obsidian.BuildConfig
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.PlaylistTrack
import com.anuj.obsidian.data.model.TrackListeningStat
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import com.anuj.obsidian.data.model.SearchHistoryItem
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

data class BackupRestoreSummary(
    val playlistsRestored: Int,
    val favoritesRestored: Int,
    val statsRestored: Int,
    val historyRestored: Int,
    val settingsRestored: Boolean,
    val smartPlaylistsRestored: Int = 0,
    val bookmarksRestored: Int = 0,
    val playbackResumeRestored: Boolean = false
)

/**
 * Versioned, transactional JSON backup and restore manager for Obsidian.
 * Never exports credentials or secrets; validates schemaVersion and file size bounds;
 * restores database state inside a Room transaction with full rollback on error.
 */
object ObsidianBackupManager {

    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_BACKUP_BYTES = 5 * 1024 * 1024L // 5 MB safety limit

    @VisibleForTesting
    @Volatile
    internal var atomicTempWriterForTesting: ((File, ByteArray) -> Unit)? = null

    /**
     * Crash-safe atomic backup writer:
     * 1. Writes complete UTF-8 payload to a unique sibling `.tmp` file, flushes, and fsyncs.
     * 2. Atomically replaces [targetFile] via POSIX rename without ever deleting the previous
     *    valid backup beforehand.
     * 3. On failure, removes only the `.tmp` file so the previous valid backup remains intact.
     */
    fun writeBackupFileAtomically(targetFile: File, jsonPayload: String): File {
        val parentDir = targetFile.absoluteFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Unable to create backup directory: ${parentDir.absolutePath}")
        }
        val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
        val tmpFile = File(parentDir, "${targetFile.name}.${System.nanoTime()}.tmp")
        val bakFile = File(parentDir, "${targetFile.name}.bak")
        var committed = false
        try {
            val testWriter = atomicTempWriterForTesting
            if (testWriter != null) {
                testWriter(tmpFile, bytes)
            } else {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    fos.fd.sync()
                }
            }
            if (!tmpFile.exists() || tmpFile.length() != bytes.size.toLong()) {
                throw IOException("Temporary backup file verification failed: ${tmpFile.name}")
            }

            if (tmpFile.renameTo(targetFile)) {
                committed = true
                return targetFile
            }

            // Fallback path for filesystems that refuse rename over an existing target:
            // durably mirror the prior valid backup to `.bak` with fd.sync() first so it is never lost on failure.
            val hadPriorTarget = targetFile.exists() && targetFile.length() > 0L
            if (hadPriorTarget) {
                java.io.FileInputStream(targetFile).use { input ->
                    FileOutputStream(bakFile, false).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        var read = input.read(buf)
                        while (read >= 0) {
                            if (read > 0) fos.write(buf, 0, read)
                            read = input.read(buf)
                        }
                        fos.flush()
                        fos.fd.sync()
                    }
                }
                if (!bakFile.exists() || bakFile.length() != targetFile.length()) {
                    throw IOException("Failed to preserve prior backup file before replacement")
                }
            }
            try {
                if (targetFile.exists() && !targetFile.delete()) {
                    throw IOException("Unable to replace existing backup file")
                }
                if (!tmpFile.renameTo(targetFile)) {
                    throw IOException("Atomic rename of backup temp file failed")
                }
                if (!targetFile.exists() || targetFile.length() != bytes.size.toLong()) {
                    throw IOException("Replaced backup size verification failed")
                }
                committed = true
                runCatching { if (bakFile.exists()) bakFile.delete() }
                return targetFile
            } catch (replaceError: Throwable) {
                if (hadPriorTarget && !targetFile.exists() && bakFile.exists()) {
                    runCatching { bakFile.renameTo(targetFile) }
                }
                throw replaceError
            }
        } finally {
            if (!committed && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    suspend fun exportToUri(
        context: Context,
        uri: Uri,
        database: AppDatabase,
        settings: AppSettings,
        appVersion: String = BuildConfig.VERSION_NAME
    ): String = withContext(Dispatchers.IO) {
        val payload = buildBackupJson(
            database = database,
            settings = settings,
            appVersion = appVersion,
            context = context
        )
        val payloadBytes = payload.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size > MAX_BACKUP_BYTES) {
            // Restore refuses anything above this cap, so never write a backup that cannot be restored.
            throw IllegalStateException(
                "Backup is ${payloadBytes.size / (1024 * 1024)} MB, above the ${MAX_BACKUP_BYTES / (1024 * 1024)} MB restore limit"
            )
        }
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val filePath = uri.path ?: throw IllegalArgumentException("Backup file URI has no path")
            writeBackupFileAtomically(File(filePath), payload)
            return@withContext payload
        }

        // Snapshot prior non-empty SAF target if readable & bounded so an interrupted overwrite can roll back.
        val previousBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { existingIn ->
                readBoundedBytes(existingIn, MAX_BACKUP_BYTES)
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }

        fun writeAllBytesToDestination(bytes: ByteArray) {
            val pfd = runCatching {
                context.contentResolver.openFileDescriptor(uri, "wt")
            }.getOrNull() ?: runCatching {
                context.contentResolver.openFileDescriptor(uri, "w")
            }.getOrNull()

            if (pfd != null) {
                pfd.use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).use { out ->
                        out.write(bytes)
                        out.flush()
                        out.fd.sync()
                    }
                }
            } else {
                val outStream = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")
                }.getOrNull() ?: context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Could not open backup destination for writing")
                outStream.use { out ->
                    out.write(bytes)
                    out.flush()
                    if (out is FileOutputStream) {
                        out.fd.sync()
                    }
                }
            }
        }

        try {
            writeAllBytesToDestination(payloadBytes)
            // Verify provider-reported size when available
            val reportedSize = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (sizeIdx != -1 && cursor.moveToFirst() && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                } ?: -1L
            }.getOrDefault(-1L)
            if (reportedSize > 0L && reportedSize != payloadBytes.size.toLong()) {
                throw IOException("Exported backup size verification failed ($reportedSize != ${payloadBytes.size})")
            }
        } catch (writeErr: Throwable) {
            if (previousBytes != null) {
                runCatching { writeAllBytesToDestination(previousBytes) }
            }
            throw writeErr
        }
        payload
    }

    suspend fun importFromUri(
        context: Context,
        uri: Uri,
        database: AppDatabase,
        settingsRepository: SettingsRepository
    ): BackupRestoreSummary = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open backup file for reading")
        val rawBytes = input.use { readBoundedBytes(it, MAX_BACKUP_BYTES) }
        if (rawBytes.isEmpty()) {
            throw IllegalArgumentException("Backup file is empty")
        }
        val rawJson = try {
            String(rawBytes, Charsets.UTF_8)
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("Not enough memory to decode backup file", oom)
        }
        importFromJson(
            rawJson = rawJson,
            database = database,
            settingsRepository = settingsRepository,
            context = context
        )
    }

    internal fun readBoundedBytes(input: InputStream, maxBytes: Long = MAX_BACKUP_BYTES): ByteArray {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        try {
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException(
                        "Backup file exceeds maximum supported size of ${maxBytes / (1024 * 1024)} MB"
                    )
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("Insufficient memory while reading backup stream", oom)
        }
    }

    suspend fun buildBackupJson(
        database: AppDatabase,
        settings: AppSettings,
        appVersion: String = BuildConfig.VERSION_NAME,
        exportedAtMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ): String = withContext(Dispatchers.IO) {
        val trackDao = database.trackDao()
        val playlistDao = database.playlistDao()
        val statsDao = database.listeningStatsDao()
        val historyDao = database.playedSongHistoryDao()
        val smartPlaylistDao = database.smartPlaylistDao()
        val bookmarkDao = database.trackBookmarkDao()
        val searchHistoryDao = database.searchHistoryDao()

        val tracksById = HashMap<Long, BackupTrackRef>()
        val favArray = JSONArray()
        trackDao.forEachTrackPage(500) { page ->
            currentCoroutineContext().ensureActive()
            for (track in page) {
                val ref = BackupTrackRef(
                    id = track.id,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    localFilePath = track.localFilePath,
                    isrc = track.isrc,
                    isFavorite = track.isFavorite
                )
                tracksById[track.id] = ref
                if (track.isFavorite) {
                    favArray.put(
                        JSONObject().apply {
                            put("trackId", track.id)
                            put("title", track.title)
                            put("artist", track.artist)
                            put("localFilePath", sanitizePathOrUrlForBackup(track.localFilePath))
                            put("isrc", track.isrc)
                        }
                    )
                }
            }
        }
        val playlists = playlistDao.getAllPlaylistsList()
        val stats = statsDao.getAllStatsList()
        val playedHistory = historyDao.getRecentHistoryList(limit = 1000)
        val smartPlaylists = smartPlaylistDao.getAllSmartPlaylistsDirect()
        val bookmarks = bookmarkDao.getAllBookmarksDirect()
        val searchHistory = searchHistoryDao.getSearchHistoryDirect()
        currentCoroutineContext().ensureActive()

        val root = JSONObject().apply {
            put("app", "Obsidian")
            put("schemaVersion", CURRENT_SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("exportedAt", exportedAtMs)
            put("settings", serializeSafeSettings(settings))
            put("favorites", favArray)

            val playlistsArray = JSONArray()
            for (playlist in playlists) {
                currentCoroutineContext().ensureActive()
                val ptRows = playlistDao.getPlaylistTracks(playlist.id)
                val plTracksArray = JSONArray()
                for (pt in ptRows) {
                    val refTrack = tracksById[pt.trackId]
                    plTracksArray.put(
                        JSONObject().apply {
                            put("trackId", pt.trackId)
                            put("orderIndex", pt.orderIndex)
                            put("title", refTrack?.title ?: "")
                            put("artist", refTrack?.artist ?: "")
                            put("album", refTrack?.album ?: "")
                            put("localFilePath", sanitizePathOrUrlForBackup(refTrack?.localFilePath ?: ""))
                            put("isrc", refTrack?.isrc ?: "")
                        }
                    )
                }
                playlistsArray.put(
                    JSONObject().apply {
                        put("id", playlist.id)
                        put("name", playlist.name)
                        put("description", playlist.description)
                        put("createdAt", playlist.createdAt)
                        put("tracks", plTracksArray)
                        val onlineArray = JSONArray()
                        for (ot in playlistDao.getPlaylistOnlineTracks(playlist.id)) {
                            onlineArray.put(
                                JSONObject().apply {
                                    put("identityKey", ot.identityKey)
                                    put("title", ot.title)
                                    put("artist", ot.artist)
                                    put("album", ot.album)
                                    put("durationSeconds", ot.durationSeconds)
                                    put("albumArtUrl", sanitizePathOrUrlForBackup(ot.albumArtUrl))
                                    put("provider", ot.provider)
                                    put("searchId", ot.searchId)
                                    put("isrc", ot.isrc)
                                    put("artistId", ot.artistId)
                                    put("trackNumber", ot.trackNumber)
                                    put("orderIndex", ot.orderIndex)
                                }
                            )
                        }
                        put("onlineTracks", onlineArray)
                    }
                )
            }
            put("playlists", playlistsArray)

            val statsArray = JSONArray()
            for (stat in stats) {
                val refTrack = tracksById[stat.trackId]
                statsArray.put(
                    JSONObject().apply {
                        put("trackId", stat.trackId)
                        put("playCount", stat.playCount)
                        put("lastPlayedTimestamp", stat.lastPlayedTimestamp)
                        put("title", refTrack?.title ?: "")
                        put("artist", refTrack?.artist ?: "")
                        put("localFilePath", sanitizePathOrUrlForBackup(refTrack?.localFilePath ?: ""))
                        put("isrc", refTrack?.isrc ?: "")
                    }
                )
            }

            val historyArray = JSONArray()
            for (entry in playedHistory) {
                historyArray.put(
                    JSONObject().apply {
                        put("songKey", entry.songKey)
                        put("trackId", entry.trackId)
                        put("title", entry.title)
                        put("artist", entry.artist)
                        put("album", entry.album)
                        put("genre", entry.genre)
                        put("durationSeconds", entry.durationSeconds)
                        put("albumArtUrl", sanitizePathOrUrlForBackup(entry.albumArtUrl))
                        put("localFilePath", sanitizePathOrUrlForBackup(entry.localFilePath))
                        put("providerSource", entry.providerSource)
                        put("isrc", entry.isrc)
                        put("playCount", entry.playCount)
                        put("completedCount", entry.completedCount)
                        put("skipCount", entry.skipCount)
                        put("lastPlayedTimestamp", entry.lastPlayedTimestamp)
                    }
                )
            }

            put(
                "listeningHistory",
                JSONObject().apply {
                    put("trackStats", statsArray)
                    put("playedSongHistory", historyArray)
                }
            )

            val smartPlaylistsArray = JSONArray()
            for (sp in smartPlaylists) {
                smartPlaylistsArray.put(
                    JSONObject().apply {
                        put("name", sp.name)
                        put("description", sp.description)
                        put("matchAll", sp.matchAll)
                        put("rulesJson", sp.rulesJson)
                        put("sortBy", sp.sortBy)
                        put("maxTracks", sp.maxTracks)
                        put("createdAt", sp.createdAt)
                        put("updatedAt", sp.updatedAt)
                    }
                )
            }
            put("smartPlaylists", smartPlaylistsArray)

            val bookmarksArray = JSONArray()
            for (bm in bookmarks) {
                val refTrack = tracksById[bm.trackId]
                bookmarksArray.put(
                    JSONObject().apply {
                        put("trackId", bm.trackId)
                        put("trackKey", bm.trackKey)
                        put("positionMs", bm.positionMs)
                        put("label", bm.label)
                        put("createdAt", bm.createdAt)
                        put("title", refTrack?.title ?: "")
                        put("artist", refTrack?.artist ?: "")
                        put("localFilePath", sanitizePathOrUrlForBackup(refTrack?.localFilePath ?: ""))
                        put("isrc", refTrack?.isrc ?: "")
                    }
                )
            }
            put("bookmarks", bookmarksArray)

            val searchHistoryArray = JSONArray()
            for (item in searchHistory) {
                searchHistoryArray.put(
                    JSONObject().apply {
                        put("query", item.query)
                        put("timestamp", item.timestamp)
                    }
                )
            }
            put("searchHistory", searchHistoryArray)

            if (context != null) {
                serializePlaybackResumeState(context)?.let { put("playbackResume", it) }
                serializeDspDeviceProfiles(context)?.let { put("dspDeviceProfiles", it) }
            }
        }

        root.toString(2)
    }

    suspend fun importFromJson(
        rawJson: String,
        database: AppDatabase,
        settingsRepository: SettingsRepository,
        preCommitHook: (() -> Unit)? = null,
        context: Context? = null
    ): BackupRestoreSummary = withContext(Dispatchers.IO) {
        if (rawJson.isBlank()) {
            throw IllegalArgumentException("Backup file is empty")
        }

        val root = try {
            JSONObject(rawJson)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Malformed backup JSON: ${e.message}", e)
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("Insufficient memory to parse backup JSON", oom)
        }

        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion !in 1..CURRENT_SCHEMA_VERSION) {
            throw IllegalArgumentException(
                "Unsupported or missing backup schemaVersion ($schemaVersion). Expected 1..$CURRENT_SCHEMA_VERSION."
            )
        }

        val settingsObj = root.optJSONObject("settings")
        val favoritesArray = root.optJSONArray("favorites")
        val playlistsArray = root.optJSONArray("playlists")
        val listeningHistoryObj = root.optJSONObject("listeningHistory")
        val smartPlaylistsArray = root.optJSONArray("smartPlaylists")
        val bookmarksArray = root.optJSONArray("bookmarks")
        val searchHistoryArray = root.optJSONArray("searchHistory")
        val playbackResumeObj = root.optJSONObject("playbackResume")
        val dspProfilesObj = root.optJSONObject("dspDeviceProfiles")

        if (settingsObj == null &&
            favoritesArray == null &&
            playlistsArray == null &&
            listeningHistoryObj == null &&
            smartPlaylistsArray == null &&
            bookmarksArray == null &&
            playbackResumeObj == null
        ) {
            throw IllegalArgumentException("Backup contains no recognizable Obsidian sections")
        }

        var playlistsRestored = 0
        var favoritesRestored = 0
        var statsRestored = 0
        var historyRestored = 0
        var smartPlaylistsRestored = 0
        var bookmarksRestored = 0

        database.withTransaction {
            val trackDao = database.trackDao()
            val playlistDao = database.playlistDao()
            val statsDao = database.listeningStatsDao()
            val historyDao = database.playedSongHistoryDao()

            val existingRefs = ArrayList<BackupTrackRef>()
            trackDao.forEachTrackPage(500) { page ->
                for (track in page) {
                    existingRefs.add(
                        BackupTrackRef(
                            id = track.id,
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            localFilePath = track.localFilePath,
                            isrc = track.isrc,
                            isFavorite = track.isFavorite
                        )
                    )
                }
            }
            val matcher = TrackMatcher(existingRefs)

            // 1. Restore Favorites
            if (favoritesArray != null) {
                for (i in 0 until favoritesArray.length()) {
                    val item = favoritesArray.optJSONObject(i) ?: continue
                    val matched = matcher.find(
                        trackId = item.optLong("trackId", 0L),
                        localFilePath = item.optString("localFilePath", ""),
                        isrc = item.optString("isrc", ""),
                        title = item.optString("title", ""),
                        artist = item.optString("artist", "")
                    )
                    if (matched != null) {
                        if (!matched.isFavorite) {
                            trackDao.setFavorite(matched.id, true)
                        }
                        favoritesRestored++
                    }
                }
            }

            // 2. Restore Playlists & Track Links
            val expectedPlaylistNames = mutableListOf<String>()
            if (playlistsArray != null) {
                val restoredNames = HashSet<String>()
                for (i in 0 until playlistsArray.length()) {
                    val plObj = playlistsArray.optJSONObject(i) ?: continue
                    var name = plObj.optString("name", "").trim()
                    if (name.isBlank()) continue
                    if (!restoredNames.add(name)) {
                        // Duplicate names in one backup would otherwise clear each other's tracks.
                        var suffix = 2
                        while (true) {
                            val candidate = "$name ($suffix)"
                            if (playlistDao.getPlaylistByName(candidate) == null && restoredNames.add(candidate)) {
                                name = candidate
                                break
                            }
                            suffix++
                        }
                    }
                    val description = plObj.optString("description", "")
                    val createdAt = plObj.optLong("createdAt", System.currentTimeMillis())

                    val existingPl = playlistDao.getPlaylistByName(name)
                    val tracksArr = plObj.optJSONArray("tracks")
                    val onlineArr = plObj.optJSONArray("onlineTracks")
                    val playlistId = existingPl?.id ?: playlistDao.insertPlaylist(
                        Playlist(
                            name = name,
                            description = description,
                            createdAt = createdAt
                        )
                    )
                    expectedPlaylistNames.add(name)

                    val resolvedLinks = mutableListOf<PlaylistTrack>()
                    val seenTrackIds = HashSet<Long>()
                    if (tracksArr != null) {
                        for (j in 0 until tracksArr.length()) {
                            val tObj = tracksArr.optJSONObject(j) ?: continue
                            val matched = matcher.find(
                                trackId = tObj.optLong("trackId", 0L),
                                localFilePath = tObj.optString("localFilePath", ""),
                                isrc = tObj.optString("isrc", ""),
                                title = tObj.optString("title", ""),
                                artist = tObj.optString("artist", "")
                            )
                            if (matched != null && seenTrackIds.add(matched.id)) {
                                resolvedLinks.add(
                                    PlaylistTrack(
                                        playlistId = playlistId,
                                        trackId = matched.id,
                                        orderIndex = tObj.optInt("orderIndex", resolvedLinks.size)
                                    )
                                )
                            }
                        }
                    }
                    // Replace old rows only on a non-empty resolve: a backup with zero matching local tracks
                    // must not wipe a working same-name playlist.
                    if (resolvedLinks.isNotEmpty()) {
                        if (existingPl != null) playlistDao.clearPlaylistTracks(existingPl.id)
                        playlistDao.insertPlaylistTracks(resolvedLinks)
                    }
                    if (onlineArr != null) {
                        val resolvedOnline = mutableListOf<PlaylistOnlineTrack>()
                        val seenOnlineKeys = HashSet<String>()
                        for (j in 0 until onlineArr.length()) {
                            val oObj = onlineArr.optJSONObject(j) ?: continue
                            val identityKey = oObj.optString("identityKey", "").trim()
                            val title = oObj.optString("title", "").trim()
                            if (identityKey.isBlank() || title.isBlank()) continue
                            if (!seenOnlineKeys.add(identityKey)) continue
                            resolvedOnline.add(
                                PlaylistOnlineTrack(
                                    playlistId = playlistId,
                                    identityKey = identityKey,
                                    title = title,
                                    artist = oObj.optString("artist", ""),
                                    album = oObj.optString("album", ""),
                                    durationSeconds = oObj.optInt("durationSeconds", 0).coerceAtLeast(0),
                                    albumArtUrl = sanitizePathOrUrlForBackup(oObj.optString("albumArtUrl", "")),
                                    provider = oObj.optString("provider", ""),
                                    searchId = oObj.optString("searchId", ""),
                                    isrc = oObj.optString("isrc", ""),
                                    artistId = oObj.optString("artistId", ""),
                                    trackNumber = oObj.optInt("trackNumber", 1).coerceAtLeast(1),
                                    orderIndex = oObj.optInt("orderIndex", 0)
                                )
                            )
                        }
                        if (resolvedOnline.isNotEmpty()) {
                            if (existingPl != null) playlistDao.clearPlaylistOnlineTracks(existingPl.id)
                            for (row in resolvedOnline) playlistDao.insertPlaylistOnlineTrack(row)
                        }
                    }
                    playlistsRestored++
                }
            }

            // 3. Restore Listening History (TrackListeningStat + PlayedSongHistory)
            if (listeningHistoryObj != null) {
                val statsArr = listeningHistoryObj.optJSONArray("trackStats")
                if (statsArr != null) {
                    for (i in 0 until statsArr.length()) {
                        val sObj = statsArr.optJSONObject(i) ?: continue
                        val matched = matcher.find(
                            trackId = sObj.optLong("trackId", 0L),
                            localFilePath = sObj.optString("localFilePath", ""),
                            isrc = sObj.optString("isrc", ""),
                            title = sObj.optString("title", ""),
                            artist = sObj.optString("artist", "")
                        ) ?: continue
                        val playCount = sObj.optInt("playCount", 0).coerceAtLeast(0)
                        val lastPlayedTs = sObj.optLong("lastPlayedTimestamp", 0L).coerceAtLeast(0L)
                        val existingStat = statsDao.getStatForTrack(matched.id)
                        statsDao.insertOrUpdate(
                            TrackListeningStat(
                                trackId = matched.id,
                                playCount = maxOf(existingStat?.playCount ?: 0, playCount),
                                lastPlayedTimestamp = maxOf(existingStat?.lastPlayedTimestamp ?: 0L, lastPlayedTs)
                            )
                        )
                        statsRestored++
                    }
                }

                val historyArr = listeningHistoryObj.optJSONArray("playedSongHistory")
                if (historyArr != null) {
                    for (i in 0 until historyArr.length()) {
                        val hObj = historyArr.optJSONObject(i) ?: continue
                        val songKey = hObj.optString("songKey", "").trim()
                        val title = hObj.optString("title", "").trim()
                        val artist = hObj.optString("artist", "").trim()
                        if (songKey.isBlank() || title.isBlank()) continue

                        val matched = matcher.find(
                            trackId = hObj.optLong("trackId", 0L),
                            localFilePath = hObj.optString("localFilePath", ""),
                            isrc = hObj.optString("isrc", ""),
                            title = title,
                            artist = artist
                        )
                        val existingHistory = historyDao.getBySongKey(songKey)
                        historyDao.upsert(
                            PlayedSongHistory(
                                songKey = songKey,
                                // Never trust a backup-supplied trackId: it may point at a
                                // different song in the restored DB. Matched or existing only.
                                trackId = matched?.id ?: existingHistory?.trackId ?: 0L,
                                title = title,
                                artist = artist,
                                album = hObj.optString("album", ""),
                                genre = hObj.optString("genre", ""),
                                durationSeconds = hObj.optInt("durationSeconds", 0).coerceAtLeast(0),
                                albumArtUrl = sanitizePathOrUrlForBackup(hObj.optString("albumArtUrl", "")),
                                localFilePath = matched?.localFilePath
                                    ?: sanitizePathOrUrlForBackup(hObj.optString("localFilePath", "")),
                                providerSource = hObj.optString("providerSource", "Local"),
                                isrc = hObj.optString("isrc", ""),
                                playCount = maxOf(existingHistory?.playCount ?: 0, hObj.optInt("playCount", 1).coerceAtLeast(0)),
                                completedCount = maxOf(existingHistory?.completedCount ?: 0, hObj.optInt("completedCount", 0).coerceAtLeast(0)),
                                skipCount = maxOf(existingHistory?.skipCount ?: 0, hObj.optInt("skipCount", 0).coerceAtLeast(0)),
                                lastPlayedTimestamp = maxOf(existingHistory?.lastPlayedTimestamp ?: 0L, hObj.optLong("lastPlayedTimestamp", 0L))
                            )
                        )
                        historyRestored++
                    }
                }
            }

            // 4. Restore Smart Playlists (deduplicated by name)
            if (smartPlaylistsArray != null) {
                val smartDao = database.smartPlaylistDao()
                val existingByName = smartDao.getAllSmartPlaylistsDirect()
                    .associateBy { it.name.trim().lowercase() }
                for (i in 0 until smartPlaylistsArray.length()) {
                    val spObj = smartPlaylistsArray.optJSONObject(i) ?: continue
                    val name = spObj.optString("name", "").trim()
                    if (name.isBlank()) continue
                    val existing = existingByName[name.lowercase()]
                    val entity = SmartPlaylistEntity(
                        id = existing?.id ?: 0L,
                        name = name,
                        description = spObj.optString("description", ""),
                        matchAll = spObj.optBoolean("matchAll", true),
                        rulesJson = spObj.optString("rulesJson", "[]").ifBlank { "[]" },
                        sortBy = spObj.optString("sortBy", "RECENT").ifBlank { "RECENT" },
                        maxTracks = spObj.optInt("maxTracks", 200).coerceIn(1, 5000),
                        createdAt = spObj.optLong("createdAt", existing?.createdAt ?: System.currentTimeMillis()),
                        updatedAt = spObj.optLong("updatedAt", System.currentTimeMillis())
                    )
                    smartDao.insertSmartPlaylist(entity)
                    smartPlaylistsRestored++
                }
            }

            // 5. Restore Track Bookmarks (deduplicated by trackKey + positionMs)
            if (bookmarksArray != null) {
                val bookmarkDao = database.trackBookmarkDao()
                val existingKeys = bookmarkDao.getAllBookmarksDirect()
                    .mapTo(HashSet()) { "${it.trackKey}|${it.positionMs}" }
                for (i in 0 until bookmarksArray.length()) {
                    val bObj = bookmarksArray.optJSONObject(i) ?: continue
                    val trackKey = bObj.optString("trackKey", "").trim()
                    val positionMs = bObj.optLong("positionMs", -1L)
                    if (trackKey.isBlank() || positionMs < 0L) continue
                    val dedupKey = "$trackKey|$positionMs"
                    if (!existingKeys.add(dedupKey)) continue
                    val matched = matcher.find(
                        trackId = 0L,
                        localFilePath = sanitizePathOrUrlForBackup(bObj.optString("localFilePath", "")),
                        isrc = bObj.optString("isrc", ""),
                        title = bObj.optString("title", ""),
                        artist = bObj.optString("artist", "")
                    )
                    bookmarkDao.insertBookmark(
                        TrackBookmarkEntity(
                            trackId = matched?.id ?: 0L,
                            trackKey = trackKey,
                            positionMs = positionMs,
                            label = bObj.optString("label", ""),
                            createdAt = bObj.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                    bookmarksRestored++
                }
            }

            // 6. Restore Search History
            if (searchHistoryArray != null) {
                val searchHistoryDao = database.searchHistoryDao()
                for (i in 0 until searchHistoryArray.length()) {
                    val shObj = searchHistoryArray.optJSONObject(i) ?: continue
                    val query = shObj.optString("query", "").trim()
                    if (query.isBlank()) continue
                    searchHistoryDao.insertSearchHistory(
                        SearchHistoryItem(
                            query = query,
                            timestamp = shObj.optLong("timestamp", System.currentTimeMillis())
                        )
                    )
                }
            }

            // Optional test hook to validate full transactional rollback before commit
            preCommitHook?.invoke()

            // Verify written records before committing transaction
            val storedPlaylists = playlistDao.getAllPlaylistsList().map { it.name }.toSet()
            for (expectedName in expectedPlaylistNames) {
                if (expectedName !in storedPlaylists) {
                    throw IllegalStateException("Verification failed: playlist '$expectedName' was not written")
                }
            }
        }

        // Apply settings & non-DB preferences strictly AFTER the Room transaction commits cleanly
        var settingsRestored = false
        if (settingsObj != null) {
            applySafeSettings(settingsRepository, settingsObj)
            settingsRestored = true
        }
        val effectiveContext = context ?: settingsRepository.appContextForBackup()
        var playbackResumeRestored = false
        if (playbackResumeObj != null) {
            playbackResumeRestored = restorePlaybackResumeState(effectiveContext, settingsRepository, playbackResumeObj)
        }
        if (dspProfilesObj != null) {
            restoreDspDeviceProfiles(effectiveContext, dspProfilesObj)
        }

        BackupRestoreSummary(
            playlistsRestored = playlistsRestored,
            favoritesRestored = favoritesRestored,
            statsRestored = statsRestored,
            historyRestored = historyRestored,
            settingsRestored = settingsRestored,
            smartPlaylistsRestored = smartPlaylistsRestored,
            bookmarksRestored = bookmarksRestored,
            playbackResumeRestored = playbackResumeRestored
        )
    }

    private val SENSITIVE_QUERY_PARAM_KEYS = setOf(
        "p", "password", "pass", "pwd", "t", "token", "access_token", "refresh_token",
        "auth", "authorization", "secret", "api_key", "apikey", "sk", "session",
        "session_key", "sessionkey", "sig", "signature", "s", "salt", "tokenorpassword", "pin"
    )

    private val USERINFO_URL_REGEX = Regex("""^(https?://)[^/@\s]+@""", RegexOption.IGNORE_CASE)

    /**
     * Strips embedded userinfo (`user:pass@`) and credential/session query parameters
     * (`p=`, `t=`, `s=`, `token=`, `api_key=`, `sk=`, etc.) from any HTTP(S) path or URL
     * so NAS/Subsonic/stream session secrets never enter backup JSON.
     */
    internal fun sanitizePathOrUrlForBackup(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val withoutUserInfo = trimmed.replace(USERINFO_URL_REGEX, "$1")
        val qIndex = withoutUserInfo.indexOf('?')
        if (qIndex < 0) return withoutUserInfo

        val base = withoutUserInfo.substring(0, qIndex)
        val fragmentIndex = withoutUserInfo.indexOf('#', qIndex + 1)
        val queryPart = if (fragmentIndex >= 0) {
            withoutUserInfo.substring(qIndex + 1, fragmentIndex)
        } else {
            withoutUserInfo.substring(qIndex + 1)
        }
        val keptParams = queryPart.split('&').filter { param ->
            if (param.isBlank()) return@filter false
            val key = param.substringBefore('=').trim().lowercase()
            key !in SENSITIVE_QUERY_PARAM_KEYS &&
                !key.contains("token") &&
                !key.contains("pass") &&
                !key.contains("secret") &&
                !key.contains("auth") &&
                !key.contains("key")
        }
        return if (keptParams.isEmpty()) {
            base
        } else {
            "$base?${keptParams.joinToString("&")}"
        }
    }

    private fun sanitizeTrackJsonObject(trackObj: JSONObject) {
        if (trackObj.has("localFilePath")) {
            trackObj.put("localFilePath", sanitizePathOrUrlForBackup(trackObj.optString("localFilePath", "")))
        }
        if (trackObj.has("albumArtUrl")) {
            trackObj.put("albumArtUrl", sanitizePathOrUrlForBackup(trackObj.optString("albumArtUrl", "")))
        }
        trackObj.remove("tokenOrPassword")
        trackObj.remove("password")
        trackObj.remove("apiKey")
        trackObj.remove("lastFmSessionKey")
        trackObj.remove("lastFmApiKey")
        trackObj.remove("lastFmApiSecret")
        trackObj.remove("listenBrainzToken")
    }

    private fun sanitizeTrackJsonString(rawTrackJson: String): String {
        if (rawTrackJson.isBlank()) return ""
        return try {
            val obj = JSONObject(rawTrackJson)
            sanitizeTrackJsonObject(obj)
            obj.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun sanitizeSnapshotJsonString(rawSnapshotJson: String): String? {
        if (rawSnapshotJson.isBlank()) return null
        return try {
            val root = JSONObject(rawSnapshotJson)
            root.optJSONObject("currentTrack")?.let { sanitizeTrackJsonObject(it) }
            val sanitizeArray = { arr: JSONArray? ->
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { item ->
                            sanitizeTrackJsonObject(item)
                            item.optJSONObject("track")?.let { sanitizeTrackJsonObject(it) }
                        }
                    }
                }
            }
            sanitizeArray(root.optJSONArray("contextTracks"))
            sanitizeArray(root.optJSONArray("explicitQueue"))
            sanitizeArray(root.optJSONArray("shuffledOrder"))
            root.toString()
        } catch (_: Exception) {
            null
        }
    }

    private data class BackupTrackRef(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val localFilePath: String,
        val isrc: String,
        val isFavorite: Boolean
    )

    private class TrackMatcher(tracks: List<BackupTrackRef>) {
        private val byId = tracks.associateBy { it.id }
        private val byPath = tracks.filter { it.localFilePath.isNotBlank() }.associateBy { it.localFilePath }
        private val bySanitizedPath = tracks.filter { it.localFilePath.isNotBlank() }
            .associateBy { sanitizePathOrUrlForBackup(it.localFilePath) }
        private val byIsrc = tracks.filter { it.isrc.isNotBlank() }.associateBy { it.isrc.trim().lowercase() }
        private val byTitleArtist = tracks.associateBy {
            "${it.title.trim().lowercase()}|${it.artist.trim().lowercase()}"
        }

        fun find(
            trackId: Long,
            localFilePath: String,
            isrc: String,
            title: String,
            artist: String
        ): BackupTrackRef? {
            if (trackId > 0L) {
                byId[trackId]?.let { return it }
            }
            if (localFilePath.isNotBlank()) {
                byPath[localFilePath]?.let { return it }
                bySanitizedPath[sanitizePathOrUrlForBackup(localFilePath)]?.let { return it }
            }
            if (isrc.isNotBlank()) {
                byIsrc[isrc.trim().lowercase()]?.let { return it }
            }
            if (title.isNotBlank()) {
                byTitleArtist["${title.trim().lowercase()}|${artist.trim().lowercase()}"]?.let { return it }
            }
            return null
        }
    }

    private fun serializeSafeSettings(s: AppSettings): JSONObject {
        return JSONObject().apply {
            // NOTE: Intentionally omits any tokens, credentials, secrets, or session URLs.
            put("audioQualityId", s.audioQualityId)
            put("filenameFormat", s.filenameFormat)
            put("downloadFormat", s.downloadFormat)
            put("downloadDestinationMode", s.downloadDestinationMode)
            put("downloadConcurrentThreads", s.downloadConcurrentThreads.coerceIn(1, 5))
            put("downloadOverWifiOnly", s.downloadOverWifiOnly)
            put("autoRetryFailed", s.autoRetryFailed)
            put("embedLyrics", s.embedLyrics)
            put("generateLrcFile", s.generateLrcFile)
            put("embedMaxCoverArt", s.embedMaxCoverArt)
            put("themeMode", s.themeMode)
            put("themePreset", s.themePreset)
            put("customPrimaryColor", s.customPrimaryColor)
            put("customSecondaryColor", s.customSecondaryColor)
            put("customBackgroundColor", s.customBackgroundColor)
            put("visualizerPerformanceMode", s.visualizerPerformanceMode)
            put("gaplessPlayback", s.gaplessPlayback)
            put("crossfadeDurationSec", s.crossfadeDurationSec.toDouble())
            put("volumeNormalizationEnabled", s.volumeNormalizationEnabled)
            put("offlineMode", s.offlineMode)
            put("autoplayOnLaunch", s.autoplayOnLaunch)
            put("lastVisualizerPresetId", s.lastVisualizerPresetId)
            put("lastVisualizerPresetName", s.lastVisualizerPresetName)
            put("discordRichPresenceEnabled", s.discordRichPresenceEnabled)
            put("lastVisualizerPresetPath", s.lastVisualizerPresetPath)
            put("visualizerMasterEnabled", s.visualizerMasterEnabled)
            put("visualizerAboveChrome", s.visualizerAboveChrome)
            put("visualizerBackgroundMode", s.visualizerBackgroundMode)
            put("visualizerFpsLimit", s.visualizerFpsLimit)
            put("visualizerStyleCategory", s.visualizerStyleCategory)
            put("visualizerCycleMode", s.visualizerCycleMode)
            put("backgroundVisualizerEnabled", s.backgroundVisualizerEnabled)
            put("visualizerShowEverywhere", s.visualizerShowEverywhere)
            put("visualizerAlpha", s.visualizerAlpha.toDouble())
            put("visualizerColorMode", s.visualizerColorMode)
            put("inactivityTimeoutMinutes", s.inactivityTimeoutMinutes)
            put("autoplayMode", s.autoplayMode)
            put("advancedShuffleMode", s.advancedShuffleMode)
            put("queueReturnMode", s.queueReturnMode)
            put("headsetAutoresume", s.headsetAutoresume)
            put("headsetFadeOutOnDisconnect", s.headsetFadeOutOnDisconnect)
            put("headsetFadeOutDurationSec", s.headsetFadeOutDurationSec.toDouble())
            put("dynamicCanvasEnabled", s.dynamicCanvasEnabled)
            put("dynamicCanvasPreset", s.dynamicCanvasPreset)
            put("dynamicCanvasAlpha", s.dynamicCanvasAlpha.toDouble())
            put("dynamicMaterialYouEnabled", s.dynamicMaterialYouEnabled)
            put("autoSwitchDspByDevice", s.autoSwitchDspByDevice)
            put("scheduledAutoBackupEnabled", s.scheduledAutoBackupEnabled)
            put("defaultLibraryTab", s.defaultLibraryTab)
            put("singleProviderMode", s.singleProviderMode)
            put("preferredProviderId", s.preferredProviderId)
            put("skipSilenceEnabled", s.skipSilenceEnabled)
            put("liveLyricsInNotificationEnabled", s.liveLyricsInNotificationEnabled)
            put("playerControlsFadeEnabled", s.playerControlsFadeEnabled)
            put("playerControlsFadeOpacity", s.playerControlsFadeOpacity.toDouble())
            put("smartShuffleMode", s.smartShuffleMode)
            put("dualDeckAutoMixEnabled", s.dualDeckAutoMixEnabled)
            put("dualDeckAutoMixDurationSec", s.dualDeckAutoMixDurationSec.toDouble())
            put("dualDeckAAudioLowLatency", s.dualDeckAAudioLowLatency)
            put("dualDeckReplayGainMode", s.dualDeckReplayGainMode)
            put("customRepoUrl", sanitizePathOrUrlForBackup(s.customRepoUrl))
        }
    }

    private fun serializePlaybackResumeState(context: Context): JSONObject? {
        return try {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
            val lastTrackId = prefs.getLong("lastPlayedTrackId", 0L)
            val lastPosSec = prefs.getFloat("lastPlayedPositionSec", 0f)
            val lastTrackJson = sanitizeTrackJsonString(prefs.getString("lastPlayedTrackJson", "") ?: "")
            val isShuffle = prefs.getBoolean("isShuffle", false)
            val repeatMode = prefs.getInt("repeatMode", 0)
            val speed = prefs.getFloat("playbackSpeed", 1.0f)
            val snapshotFile = File(appCtx.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME)
            val snapshotJson = if (snapshotFile.exists() && snapshotFile.length() in 2L..(512L * 1024L)) {
                runCatching { snapshotFile.readText(Charsets.UTF_8) }.getOrNull()?.let { sanitizeSnapshotJsonString(it) }
            } else {
                null
            }
            if (lastTrackId <= 0L && lastTrackJson.isBlank() && snapshotJson.isNullOrBlank()) {
                return null
            }
            JSONObject().apply {
                put("lastPlayedTrackId", lastTrackId)
                put("lastPlayedPositionSec", lastPosSec.toDouble())
                put("lastPlayedTrackJson", lastTrackJson)
                put("isShuffle", isShuffle)
                put("repeatMode", repeatMode)
                put("playbackSpeed", speed.toDouble())
                if (!snapshotJson.isNullOrBlank()) {
                    put("playbackContextSnapshotJson", snapshotJson)
                }
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianBackupManager.serializePlaybackResumeState")
            null
        }
    }

    private fun restorePlaybackResumeState(
        context: Context,
        settingsRepository: SettingsRepository,
        obj: JSONObject
    ): Boolean {
        return try {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putLong("lastPlayedTrackId", obj.optLong("lastPlayedTrackId", 0L).coerceAtLeast(0L))
                .putFloat("lastPlayedPositionSec", obj.optDouble("lastPlayedPositionSec", 0.0).toFloat().coerceAtLeast(0f))
                .putString("lastPlayedTrackJson", obj.optString("lastPlayedTrackJson", ""))
                .putBoolean("isShuffle", obj.optBoolean("isShuffle", false))
                .putInt("repeatMode", obj.optInt("repeatMode", 0).coerceIn(0, 2))
                .putFloat("playbackSpeed", obj.optDouble("playbackSpeed", 1.0).toFloat().coerceIn(0.25f, 3.0f))
                .apply()
            val snapshotJson = obj.optString("playbackContextSnapshotJson", "")
            if (snapshotJson.isNotBlank() && snapshotJson.length <= 512 * 1024) {
                val parsed = com.anuj.obsidian.data.model.PlaybackSessionSnapshot.fromJsonString(snapshotJson)
                if (parsed != null) {
                    // Through the repository so the epoch guard/pending-write state stays
                    // consistent (a direct file write can be overwritten by an in-flight save).
                    settingsRepository.savePlaybackSessionSnapshotSync(parsed)
                }
            }
            true
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianBackupManager.restorePlaybackResumeState")
            false
        }
    }

    private fun serializeDspDeviceProfiles(context: Context): JSONObject? {
        return try {
            val prefs = context.applicationContext.getSharedPreferences("obsidian_device_dsp_profiles", Context.MODE_PRIVATE)
            val all = prefs.all
            if (all.isEmpty()) return null
            val out = JSONObject()
            for ((k, v) in all) {
                if (k.startsWith("route_") && v is String && v.isNotBlank()) {
                    out.put(k, v)
                }
            }
            if (out.length() > 0) out else null
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianBackupManager.serializeDspDeviceProfiles")
            null
        }
    }

    private fun restoreDspDeviceProfiles(context: Context, obj: JSONObject) {
        try {
            val prefs = context.applicationContext.getSharedPreferences("obsidian_device_dsp_profiles", Context.MODE_PRIVATE)
            val editor = prefs.edit()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.startsWith("route_")) {
                    val value = obj.optString(key, "")
                    if (value.isNotBlank()) {
                        editor.putString(key, value)
                    }
                }
            }
            editor.apply()
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianBackupManager.restoreDspDeviceProfiles")
        }
    }

    private fun applySafeSettings(settingsRepository: SettingsRepository, obj: JSONObject) {

        settingsRepository.updateSettings { s ->
            s.copy(
                audioQualityId = obj.optString("audioQualityId", s.audioQualityId),
                filenameFormat = obj.optString("filenameFormat", s.filenameFormat),
                downloadFormat = obj.optString("downloadFormat", s.downloadFormat),
                downloadDestinationMode = obj.optString("downloadDestinationMode", s.downloadDestinationMode),
                downloadConcurrentThreads = obj.optInt("downloadConcurrentThreads", s.downloadConcurrentThreads).coerceIn(1, 5),
                downloadOverWifiOnly = obj.optBoolean("downloadOverWifiOnly", s.downloadOverWifiOnly),
                autoRetryFailed = obj.optBoolean("autoRetryFailed", s.autoRetryFailed),
                embedLyrics = obj.optBoolean("embedLyrics", s.embedLyrics),
                generateLrcFile = obj.optBoolean("generateLrcFile", s.generateLrcFile),
                embedMaxCoverArt = obj.optBoolean("embedMaxCoverArt", s.embedMaxCoverArt),
                themeMode = obj.optString("themeMode", s.themeMode),
                themePreset = obj.optString("themePreset", s.themePreset),
                customPrimaryColor = obj.optLong("customPrimaryColor", s.customPrimaryColor),
                customSecondaryColor = obj.optLong("customSecondaryColor", s.customSecondaryColor),
                customBackgroundColor = obj.optLong("customBackgroundColor", s.customBackgroundColor),
                visualizerPerformanceMode = obj.optString("visualizerPerformanceMode", s.visualizerPerformanceMode),
                singleProviderMode = obj.optBoolean("singleProviderMode", s.singleProviderMode),
                preferredProviderId = obj.optString("preferredProviderId", s.preferredProviderId),
                defaultLibraryTab = obj.optString("defaultLibraryTab", s.defaultLibraryTab)
            )
        }
        settingsRepository.persistGaplessSettings(
            gapless = obj.optBoolean("gaplessPlayback", settingsRepository.settings.value.gaplessPlayback),
            crossfadeSec = obj.optDouble("crossfadeDurationSec", settingsRepository.settings.value.crossfadeDurationSec.toDouble()).toFloat()
        )
        settingsRepository.persistVolumeNormalization(
            obj.optBoolean("volumeNormalizationEnabled", settingsRepository.settings.value.volumeNormalizationEnabled)
        )
        settingsRepository.setOfflineMode(
            obj.optBoolean("offlineMode", settingsRepository.settings.value.offlineMode)
        )
        settingsRepository.persistAutoplayOnLaunch(
            obj.optBoolean("autoplayOnLaunch", settingsRepository.settings.value.autoplayOnLaunch)
        )
        settingsRepository.persistVisualizerMasterEnabled(
            obj.optBoolean("visualizerMasterEnabled", settingsRepository.settings.value.visualizerMasterEnabled)
        )
        settingsRepository.persistVisualizerSettings(
            presetId = obj.optInt("lastVisualizerPresetId", settingsRepository.settings.value.lastVisualizerPresetId),
            bgEnabled = obj.optBoolean("backgroundVisualizerEnabled", settingsRepository.settings.value.backgroundVisualizerEnabled),
            alpha = obj.optDouble("visualizerAlpha", settingsRepository.settings.value.visualizerAlpha.toDouble()).toFloat(),
            presetName = obj.optString("lastVisualizerPresetName", settingsRepository.settings.value.lastVisualizerPresetName),
            presetPath = obj.optString("lastVisualizerPresetPath", settingsRepository.settings.value.lastVisualizerPresetPath)
        )
        settingsRepository.persistVisualizerAboveChrome(
            obj.optBoolean("visualizerAboveChrome", settingsRepository.settings.value.visualizerAboveChrome)
        )
        settingsRepository.persistVisualizerBackgroundMode(
            obj.optString("visualizerBackgroundMode", settingsRepository.settings.value.visualizerBackgroundMode)
        )
        settingsRepository.persistVisualizerFpsLimit(
            obj.optInt("visualizerFpsLimit", settingsRepository.settings.value.visualizerFpsLimit)
        )
        settingsRepository.persistVisualizerStyleCategory(
            obj.optString("visualizerStyleCategory", settingsRepository.settings.value.visualizerStyleCategory)
        )
        settingsRepository.persistVisualizerCycleMode(
            obj.optString("visualizerCycleMode", settingsRepository.settings.value.visualizerCycleMode)
        )
        settingsRepository.persistVisualizerShowEverywhere(
            obj.optBoolean("visualizerShowEverywhere", settingsRepository.settings.value.visualizerShowEverywhere)
        )
        settingsRepository.persistVisualizerColorMode(
            obj.optString("visualizerColorMode", settingsRepository.settings.value.visualizerColorMode)
        )
        settingsRepository.persistInactivityTimeout(
            obj.optInt("inactivityTimeoutMinutes", settingsRepository.settings.value.inactivityTimeoutMinutes)
        )
        settingsRepository.persistAutoplayMode(
            obj.optString("autoplayMode", settingsRepository.settings.value.autoplayMode)
        )
        settingsRepository.persistAdvancedShuffleMode(
            obj.optString("advancedShuffleMode", settingsRepository.settings.value.advancedShuffleMode)
        )
        settingsRepository.persistQueueReturnMode(
            obj.optString("queueReturnMode", settingsRepository.settings.value.queueReturnMode)
        )
        settingsRepository.persistHeadsetActions(
            autoresume = obj.optBoolean("headsetAutoresume", settingsRepository.settings.value.headsetAutoresume),
            fadeOut = obj.optBoolean("headsetFadeOutOnDisconnect", settingsRepository.settings.value.headsetFadeOutOnDisconnect),
            fadeOutDurSec = obj.optDouble("headsetFadeOutDurationSec", settingsRepository.settings.value.headsetFadeOutDurationSec.toDouble()).toFloat()
        )
        settingsRepository.persistDynamicCanvasSettings(
            enabled = obj.optBoolean("dynamicCanvasEnabled", settingsRepository.settings.value.dynamicCanvasEnabled),
            preset = obj.optString("dynamicCanvasPreset", settingsRepository.settings.value.dynamicCanvasPreset),
            alpha = obj.optDouble("dynamicCanvasAlpha", settingsRepository.settings.value.dynamicCanvasAlpha.toDouble()).toFloat()
        )
        settingsRepository.persistDynamicMaterialYou(
            obj.optBoolean("dynamicMaterialYouEnabled", settingsRepository.settings.value.dynamicMaterialYouEnabled)
        )
        settingsRepository.persistDeviceDspAutoSwitch(
            obj.optBoolean("autoSwitchDspByDevice", settingsRepository.settings.value.autoSwitchDspByDevice)
        )
        settingsRepository.persistAutoBackupConfig(
            enabled = obj.optBoolean("scheduledAutoBackupEnabled", settingsRepository.settings.value.scheduledAutoBackupEnabled)
        )
        if (obj.has("discordRichPresenceEnabled")) {
            settingsRepository.persistDiscordRichPresence(
                obj.optBoolean("discordRichPresenceEnabled", settingsRepository.settings.value.discordRichPresenceEnabled)
            )
        }
        if (obj.has("liveLyricsInNotificationEnabled")) {
            settingsRepository.persistLiveLyricsInNotification(
                obj.optBoolean("liveLyricsInNotificationEnabled", settingsRepository.settings.value.liveLyricsInNotificationEnabled)
            )
        }
        if (obj.has("playerControlsFadeEnabled") || obj.has("playerControlsFadeOpacity")) {
            settingsRepository.persistPlayerControlsFade(
                enabled = obj.optBoolean("playerControlsFadeEnabled", settingsRepository.settings.value.playerControlsFadeEnabled),
                opacity = obj.optDouble("playerControlsFadeOpacity", settingsRepository.settings.value.playerControlsFadeOpacity.toDouble()).toFloat()
            )
        }
        if (obj.has("smartShuffleMode")) {
            settingsRepository.persistSmartShuffleMode(obj.optString("smartShuffleMode", settingsRepository.settings.value.smartShuffleMode))
        }
        if (obj.has("dualDeckAutoMixEnabled") ||
            obj.has("dualDeckAutoMixDurationSec") ||
            obj.has("dualDeckAAudioLowLatency") ||
            obj.has("dualDeckReplayGainMode")
        ) {
            settingsRepository.persistDualDeckEngineSettings(
                autoMixEnabled = obj.optBoolean("dualDeckAutoMixEnabled", settingsRepository.settings.value.dualDeckAutoMixEnabled),
                autoMixDurationSec = obj.optDouble("dualDeckAutoMixDurationSec", settingsRepository.settings.value.dualDeckAutoMixDurationSec.toDouble()).toFloat(),
                aAudioLowLatency = obj.optBoolean("dualDeckAAudioLowLatency", settingsRepository.settings.value.dualDeckAAudioLowLatency),
                replayGainMode = obj.optString("dualDeckReplayGainMode", settingsRepository.settings.value.dualDeckReplayGainMode)
            )
        }
        if (obj.has("skipSilenceEnabled") || obj.has("customRepoUrl")) {
            val skipSilence = if (obj.has("skipSilenceEnabled")) {
                obj.optBoolean("skipSilenceEnabled", settingsRepository.settings.value.skipSilenceEnabled)
            } else {
                settingsRepository.settings.value.skipSilenceEnabled
            }
            val repoUrl = if (obj.has("customRepoUrl")) {
                obj.optString("customRepoUrl", settingsRepository.settings.value.customRepoUrl).takeIf { it.isNotBlank() } ?: settingsRepository.settings.value.customRepoUrl
            } else {
                settingsRepository.settings.value.customRepoUrl
            }
            settingsRepository.updateSettings { latest ->
                latest.copy(
                    skipSilenceEnabled = skipSilence,
                    customRepoUrl = repoUrl
                )
            }
        }
    }
}
