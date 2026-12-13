package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.data.remote.scrobble.ScrobbleFlushWorker
import com.anuj.obsidian.data.remote.scrobble.ScrobbleManager
import com.anuj.obsidian.data.repository.AutoBackupWorker
import com.anuj.obsidian.data.repository.ObsidianBackupManager
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.repository.PlaylistIoHelper
import com.anuj.obsidian.data.repository.SmartPlaylistEngine
import com.anuj.obsidian.data.repository.SmartPlaylistRule
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.util.ObsidianStorageCleanupManager
import com.anuj.obsidian.util.StorageCleanupStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Modular coordinator for bookmarks, smart playlists, M3U/PLS I/O, scrobbling,
 * storage cleanup, and backup export/import extracted from ObsidianViewModel.
 */
internal class PlaylistBookmarkStorageCoordinator(
    private val application: Application,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val scope: CoroutineScope,
    private val settingsFlow: StateFlow<AppSettings>,
    private val tracksFlow: StateFlow<List<DownloadedTrack>>,
    private val playerStateFlow: StateFlow<PlayerState>,
    private val storageStatsFlow: MutableStateFlow<StorageCleanupStats>,
    private val showToast: (String) -> Unit
) {
    private fun buildTrackBookmarkKey(track: DownloadedTrack): String =
        track.localFilePath.takeIf { it.isNotBlank() }
            ?: "${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"

    fun observeBookmarksForCurrentTrack(track: DownloadedTrack?): Flow<List<TrackBookmarkEntity>> {
        if (track == null) return flowOf(emptyList())
        return ObsidianApplication.database.trackBookmarkDao()
            .observeBookmarksForKey(buildTrackBookmarkKey(track))
    }

    fun addBookmarkAtCurrentPosition(label: String = "") {
        val current = playerStateFlow.value.currentTrack ?: return
        val posMs = playerManager.getCurrentPositionMs().coerceAtLeast(0L)
        val totalSec = (posMs / 1000L).toInt()
        val finalLabel = label.trim().ifBlank {
            "Checkpoint %d:%02d".format(totalSec / 60, totalSec % 60)
        }
        scope.launch(Dispatchers.IO) {
            ObsidianApplication.database.trackBookmarkDao().insertBookmark(
                TrackBookmarkEntity(
                    trackId = current.id,
                    trackKey = buildTrackBookmarkKey(current),
                    positionMs = posMs,
                    label = finalLabel
                )
            )
            showToast("Saved bookmark: $finalLabel")
        }
    }

    fun deleteBookmark(bookmark: TrackBookmarkEntity) {
        scope.launch(Dispatchers.IO) {
            ObsidianApplication.database.trackBookmarkDao().deleteBookmark(bookmark)
        }
    }

    fun createSmartPlaylist(
        name: String,
        description: String,
        matchAll: Boolean,
        rules: List<SmartPlaylistRule>,
        sortBy: String = "RECENT"
    ) {
        if (name.isBlank()) return
        scope.launch(Dispatchers.IO) {
            ObsidianApplication.database.smartPlaylistDao().insertSmartPlaylist(
                SmartPlaylistEntity(
                    name = name.trim(),
                    description = description.trim(),
                    matchAll = matchAll,
                    rulesJson = SmartPlaylistEngine.serializeRules(rules),
                    sortBy = sortBy
                )
            )
            showToast("Smart playlist '${name.trim()}' created")
        }
    }

    fun deleteSmartPlaylist(entity: SmartPlaylistEntity) {
        scope.launch(Dispatchers.IO) {
            ObsidianApplication.database.smartPlaylistDao().deleteSmartPlaylist(entity)
        }
    }

    fun evaluateSmartPlaylist(entity: SmartPlaylistEntity): List<DownloadedTrack> =
        SmartPlaylistEngine.evaluate(entity, tracksFlow.value)

    fun saveCurrentQueueAsPlaylist(name: String, includeUpcoming: Boolean = true) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        val state = playerStateFlow.value
        val sessionTracks = buildList {
            state.currentTrack?.let { add(it) }
            state.queueEntries.forEach { add(it.track) }
            if (includeUpcoming) {
                state.upcomingEntries.forEach { add(it.track) }
            }
        }.distinctBy { if (it.id > 0L) "id_${it.id}" else it.localFilePath.ifBlank { "${it.title}_${it.artist}" } }

        val validIds = sessionTracks.map { it.id }.filter { it > 0L }
        if (validIds.isEmpty()) {
            showToast("No saved library tracks in queue to export")
            return
        }
        scope.launch {
            val playlistId = repository.createPlaylist(cleanName, "Saved from playing queue (${validIds.size} tracks)")
            repository.addTracksToPlaylist(playlistId, validIds)
            showToast("Saved \"$cleanName\" (${validIds.size} tracks)")
        }
    }

    fun importExternalPlaylistFromUri(
        uri: Uri,
        playlistNameHint: String = "",
        onResult: (String) -> Unit = {}
    ) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val parsed = PlaylistIoHelper.readPlaylistFromUri(
                    context = application,
                    uri = uri,
                    fileNameHint = playlistNameHint
                )
                val matched = PlaylistIoHelper.matchEntriesToLibrary(
                    entries = parsed,
                    library = tracksFlow.value
                )
                if (matched.isEmpty()) {
                    val msg = "No matching local library tracks found (${parsed.size} entries parsed)"
                    showToast(msg)
                    withContext(Dispatchers.Main) { onResult(msg) }
                    return@launch
                }
                val cleanName = playlistNameHint.substringBeforeLast('.').trim()
                    .ifBlank { "Imported Playlist (${matched.size})" }
                val plId = repository.createPlaylist(cleanName, "Imported M3U/PLS playlist")
                repository.addTracksToPlaylist(plId, matched.map { it.id })
                val msg = "Imported '$cleanName' (${matched.size}/${parsed.size} tracks matched)"
                showToast(msg)
                withContext(Dispatchers.Main) { onResult(msg) }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "PlaylistBookmarkStorageCoordinator.importExternalPlaylistFromUri")
                val msg = "Playlist import failed: ${it.message}"
                showToast(msg)
                withContext(Dispatchers.Main) { onResult(msg) }
            }
        }
    }

    fun exportPlaylistToUri(
        playlist: Playlist,
        uri: Uri,
        asPls: Boolean = false,
        onResult: (String) -> Unit = {}
    ) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val ids = repository.getTrackIdsForPlaylist(playlist.id).firstOrNull().orEmpty()
                val byId = tracksFlow.value.associateBy { it.id }
                val plTracks = ids.mapNotNull { byId[it] }
                val text = if (asPls) {
                    PlaylistIoHelper.exportPls(playlist.name, plTracks)
                } else {
                    PlaylistIoHelper.exportM3u(playlist.name, plTracks)
                }
                val ok = PlaylistIoHelper.writeTextToUri(
                    context = application,
                    uri = uri,
                    content = text
                )
                val msg = if (ok) "Exported '${playlist.name}' (${plTracks.size} tracks)" else "Could not write playlist file"
                showToast(msg)
                withContext(Dispatchers.Main) { onResult(msg) }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "PlaylistBookmarkStorageCoordinator.exportPlaylistToUri")
                withContext(Dispatchers.Main) { onResult("Export failed: ${it.message}") }
            }
        }
    }

    fun saveScrobbleConfig(
        lastFmEnabled: Boolean,
        lastFmUsername: String,
        lastFmSessionKey: String,
        lastFmApiKey: String,
        lastFmApiSecret: String,
        listenBrainzEnabled: Boolean,
        listenBrainzToken: String
    ) {
        repository.persistScrobbleSettings(
            lastFmEnabled = lastFmEnabled,
            lastFmUsername = lastFmUsername,
            lastFmSessionKey = lastFmSessionKey,
            lastFmApiKey = lastFmApiKey,
            lastFmApiSecret = lastFmApiSecret,
            listenBrainzEnabled = listenBrainzEnabled,
            listenBrainzToken = listenBrainzToken
        )
        ScrobbleFlushWorker.enqueue(application)
    }

    fun authenticateLastFmSession(
        username: String,
        password: String,
        apiKey: String,
        apiSecret: String,
        onResult: (Boolean, String) -> Unit
    ) {
        scope.launch {
            val res = ScrobbleManager.authenticateLastFmMobileSession(
                username = username,
                password = password,
                apiKey = apiKey,
                apiSecret = apiSecret
            )
            res.onSuccess { (sk, resolvedUser) ->
                val cur = settingsFlow.value
                saveScrobbleConfig(
                    lastFmEnabled = true,
                    lastFmUsername = resolvedUser,
                    lastFmSessionKey = sk,
                    lastFmApiKey = apiKey.trim(),
                    lastFmApiSecret = apiSecret.trim(),
                    listenBrainzEnabled = cur.listenBrainzEnabled,
                    listenBrainzToken = cur.listenBrainzToken
                )
                onResult(true, "Connected as $resolvedUser")
            }.onFailure { err ->
                onResult(false, err.message ?: "Last.fm authentication failed")
            }
        }
    }

    fun flushPendingScrobblesNow() {
        scope.launch(Dispatchers.IO) {
            val flushed = ScrobbleManager.flushPendingScrobbles(
                pendingDao = ObsidianApplication.database.pendingScrobbleDao(),
                settings = settingsFlow.value
            )
            showToast(if (flushed > 0) "Flushed $flushed queued scrobbles" else "No pending scrobbles ready to flush")
        }
    }

    fun triggerImmediateAutoBackup(onComplete: (String) -> Unit = {}) {
        scope.launch {
            val file = AutoBackupWorker.runBackupNow(application)
            if (file != null) {
                showToast("Auto-backup saved (${file.name})")
                onComplete("Saved snapshot to ${file.name}")
            } else {
                showToast("Auto-backup failed")
                onComplete("Auto-backup failed")
            }
        }
    }

    fun refreshStorageStats(context: Context = application) {
        scope.launch {
            storageStatsFlow.value = ObsidianStorageCleanupManager.getStorageStats(context, settingsFlow.value)
        }
    }

    fun clearAllDownloadedMusic(context: Context, onComplete: (String) -> Unit = {}) {
        scope.launch {
            val all = tracksFlow.value
            repository.deleteTracksFromStorage(all, context)
            refreshStorageStats(context)
            onComplete("Cleared ${all.size} downloaded tracks")
        }
    }

    fun clearAppCache(context: Context, onComplete: (String) -> Unit = {}) {
        scope.launch {
            val (artBytes, tempBytes) = ObsidianStorageCleanupManager.clearAllTemporarySpace(context, settingsFlow.value)
            refreshStorageStats(context)
            onComplete("Freed ${ObsidianStorageCleanupManager.formatBytes(artBytes + tempBytes)}")
        }
    }

    fun clearCachedAlbumArt(context: Context, onComplete: (String) -> Unit = {}) {
        scope.launch {
            val freed = ObsidianStorageCleanupManager.clearCachedAlbumArt(context)
            refreshStorageStats(context)
            onComplete("Freed ${ObsidianStorageCleanupManager.formatBytes(freed)} of cached artwork")
        }
    }

    fun forceCheckOnlineArtworkLimit(context: Context, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        scope.launch {
            val cleared = ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(
                context = context,
                force = true
            )
            refreshStorageStats(context)
            onResult(
                cleared,
                if (cleared) "Artwork & media cache cleared and optimized" else "Unable to clear artwork cache"
            )
        }
    }

    fun clearDownloadTempFiles(context: Context, onComplete: (String) -> Unit = {}) {
        scope.launch {
            val freed = ObsidianStorageCleanupManager.clearDownloadTempFiles(context, settingsFlow.value)
            refreshStorageStats(context)
            onComplete("Freed ${ObsidianStorageCleanupManager.formatBytes(freed)} of temporary files")
        }
    }

    fun quickCleanAllStorage(context: Context, onComplete: (String) -> Unit = {}) {
        scope.launch {
            val (artBytes, tempBytes) = ObsidianStorageCleanupManager.clearAllTemporarySpace(context, settingsFlow.value)
            refreshStorageStats(context)
            onComplete("Quick clean freed ${ObsidianStorageCleanupManager.formatBytes(artBytes + tempBytes)}")
        }
    }

    fun exportBackupToUri(context: Context, uri: Uri, onResult: (String) -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            try {
                ObsidianBackupManager.exportToUri(
                    context = context,
                    uri = uri,
                    database = ObsidianApplication.database,
                    settings = settingsFlow.value
                )
                withContext(Dispatchers.Main) {
                    onResult("Backup exported successfully")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(Dispatchers.Main) {
                    onResult("Export failed: ${e.message}")
                }
            }
        }
    }

    fun importBackupFromUri(context: Context, uri: Uri, onResult: (String) -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            try {
                val summary = ObsidianBackupManager.importFromUri(
                    context = context,
                    uri = uri,
                    database = ObsidianApplication.database,
                    settingsRepository = repository.settingsRepository
                )
                withContext(Dispatchers.Main) {
                    val extras = buildList {
                        if (summary.smartPlaylistsRestored > 0) add("${summary.smartPlaylistsRestored} smart rules")
                        if (summary.bookmarksRestored > 0) add("${summary.bookmarksRestored} bookmarks")
                        if (summary.playbackResumeRestored) add("resume state")
                    }
                    val suffix = if (extras.isNotEmpty()) ", ${extras.joinToString(", ")}" else ""
                    onResult("Restored ${summary.playlistsRestored} playlists, ${summary.favoritesRestored} favorites$suffix")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(Dispatchers.Main) {
                    onResult("Restore failed: ${e.message}")
                }
            }
        }
    }
}
