package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.repository.DuplicatePurgePlan
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.player.AudioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Coordinates download queue actions, metadata doctor/duplicate healing,
 * tag editing, Room playlists, and local folder scanning for [com.anuj.obsidian.ui.ObsidianViewModel].
 */
internal class ViewModelLibraryPlaylistCoordinator(
    private val application: Application,
    private val scope: CoroutineScope,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val tracksFlow: StateFlow<List<DownloadedTrack>>,
    private val playlistsFlow: StateFlow<List<Playlist>>,
    private val allExtensionsFlow: StateFlow<List<ExtensionItem>>,
    private val playTrackFromList: (
        track: DownloadedTrack?,
        list: List<DownloadedTrack>,
        forceShuffle: Boolean,
        sourceType: PlaybackSourceType,
        sourceId: String,
        sourceTitle: String
    ) -> Unit,
    private val closeTagInspector: () -> Unit,
    private val showToast: (String, Int) -> Unit
) {
    private var autoScanStartupJob: Job? = null
    private var hasCompletedInitialGrace = false

    fun checkAndAutoLinkDefaultFolder(context: Context = application) {
        if (autoScanStartupJob?.isActive == true) return
        val appCtx = context.applicationContext
        autoScanStartupJob = scope.launch {
            if (!hasCompletedInitialGrace) {
                delay(1250L)
                hasCompletedInitialGrace = true
            }
            repository.autoScanSavedDirectory(appCtx)
        }
    }

    fun downloadSingle(item: SearchResultItem) {
        val extSnapshot = allExtensionsFlow.value
        val enabledIds = if (extSnapshot.isEmpty()) setOf("jiosaavn", "soundcloud") else extSnapshot.filter { it.isEnabled }.map { it.id.lowercase() }.toSet()
        val hasPlayableProvider = "jiosaavn" in enabledIds || "soundcloud" in enabledIds
        if (item.isMetadataOnly && item.streamUrl.isBlank() && !hasPlayableProvider) {
            showToast("No downloadable stream available for this source", Toast.LENGTH_SHORT)
            return
        }
        repository.startDownload(
            title = item.title,
            artist = item.artist,
            album = item.album,
            albumArtUrl = item.coverUrl,
            quality = "Lossless Audio",
            isrc = item.isrc,
            streamUrl = item.streamUrl,
            durationSeconds = item.durationSeconds,
            releaseDate = item.releaseYear,
            trackNumber = item.trackNumber,
            providerSource = item.provider
        )
        showToast("Downloading ${item.title}", Toast.LENGTH_SHORT)
    }

    fun downloadTrendingChart(chart: TrendingChart) {
        chart.tracks.forEach { downloadSingle(it) }
    }

    fun cancelDownload(taskId: Long) {
        scope.launch { repository.cancelDownload(taskId) }
    }

    fun retryTagging(taskId: Long) {
        scope.launch { repository.retryTagging(taskId) }
    }

    fun retryDownload(taskId: Long) {
        scope.launch { repository.retryDownload(taskId) }
    }

    fun retryAllFailedDownloads() {
        scope.launch {
            val retried = repository.retryAllFailedDownloads()
            if (retried > 0) {
                showToast("Retrying $retried failed download${if (retried == 1) "" else "s"}", Toast.LENGTH_SHORT)
            }
        }
    }

    fun clearCompletedDownloads() {
        scope.launch { repository.clearCompletedDownloads() }
    }

    fun batchHealTracksFromDoctor(
        healedTracks: List<DownloadedTrack>,
        fetchMissingLyrics: Boolean = true
    ) {
        if (healedTracks.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                repository.updateTracksBatch(healedTracks)
            }
            val activeTrackId = playerManager.getCurrentTrack()?.id
            if (activeTrackId != null) {
                healedTracks.firstOrNull { it.id == activeTrackId }?.let { activeHealed ->
                    runCatching { playerManager.updateTrackMetadataOnly(activeHealed) }
                }
            }
            com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()
            if (fetchMissingLyrics) {
                val missingLyricsSubset = healedTracks.filter { it.lyrics.isBlank() }.take(15)
                for (track in missingLyricsSubset) {
                    runCatching {
                        val fetched = repository.fetchAndSaveLyricsForTrack(track, forceRefresh = false)
                        if (fetched.isNotBlank()) {
                            playerManager.updateTrackLyrics(track.id, fetched, track.title, track.artist)
                        }
                    }
                }
            }
        }
    }

    fun executeDuplicatePurgePlan(plan: DuplicatePurgePlan) {
        scope.launch(Dispatchers.IO) {
            if (plan.upgradedMastersToSave.isNotEmpty()) {
                runCatching {
                    repository.updateTracksBatch(plan.upgradedMastersToSave)
                }
                val activeTrackId = playerManager.getCurrentTrack()?.id
                if (activeTrackId != null) {
                    plan.upgradedMastersToSave.firstOrNull { it.id == activeTrackId }?.let { activeMaster ->
                        runCatching { playerManager.updateTrackMetadataOnly(activeMaster) }
                    }
                }
            }
            if (plan.redundantTracksToDelete.isNotEmpty()) {
                runCatching {
                    repository.deleteTracksBatch(plan.redundantTracksToDelete)
                }
            }
            com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()
        }
    }

    fun removeTracksFromLibrary(
        tracksToRemove: List<DownloadedTrack>,
        onComplete: (Int) -> Unit = {}
    ) {
        if (tracksToRemove.isEmpty()) {
            onComplete(0)
            return
        }
        scope.launch(Dispatchers.IO) {
            val removedCount = runCatching {
                repository.deleteTracksBatch(tracksToRemove)
                tracksToRemove.size
            }.getOrDefault(0)
            com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()
            if (removedCount > 0) {
                showToast(
                    "Removed $removedCount track${if (removedCount == 1) "" else "s"} from library",
                    Toast.LENGTH_SHORT
                )
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(removedCount)
            }
        }
    }

    fun saveTags(
        trackId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        trackNum: Int = 1,
        lyrics: String = ""
    ) {
        scope.launch {
            repository.updateTrackTags(
                trackId = trackId,
                title = title,
                artist = artist,
                album = album,
                genre = genre,
                year = year,
                trackNumber = trackNum,
                lyrics = lyrics
            )
            closeTagInspector()
        }
    }

    fun updateTrackMetadata(
        track: DownloadedTrack,
        title: String,
        artist: String,
        album: String,
        genre: String = track.genre,
        releaseYear: String = track.releaseDate,
        onComplete: (Boolean) -> Unit = {}
    ) {
        scope.launch {
            val updated = track.copy(
                title = title.trim().ifBlank { track.title },
                artist = artist.trim().ifBlank { track.artist },
                album = album.trim().ifBlank { track.album },
                genre = genre.trim(),
                releaseDate = releaseYear.trim()
            )
            repository.updateTrack(updated)
            onComplete(true)
        }
    }

    fun createPlaylist(name: String, description: String = "") {
        if (name.isBlank()) return
        scope.launch {
            repository.createPlaylist(name.trim(), description.trim())
        }
    }

    fun deletePlaylist(playlist: Playlist) {
        scope.launch { repository.deletePlaylist(playlist) }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long) {
        scope.launch { repository.addTrackToPlaylist(playlistId, trackId) }
    }

    fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) {
        scope.launch { repository.addTracksToPlaylist(playlistId, trackIds) }
    }

    fun createPlaylistAndAddTracks(name: String, tracksToAdd: List<DownloadedTrack>) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        scope.launch {
            val playlistId = repository.createPlaylist(cleanName, "")
            val validIds = tracksToAdd.mapNotNull { it.id.takeIf { id -> id > 0L } }.distinct()
            if (validIds.isNotEmpty()) {
                repository.addTracksToPlaylist(playlistId, validIds)
                val msg = if (validIds.size == 1 && tracksToAdd.size == 1) {
                    "Added \"${tracksToAdd.first().title}\" to \"$cleanName\""
                } else {
                    "Added ${validIds.size} tracks to \"$cleanName\""
                }
                showToast(msg, Toast.LENGTH_SHORT)
            } else {
                showToast("Created playlist \"$cleanName\"", Toast.LENGTH_SHORT)
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        scope.launch { repository.removeTrackFromPlaylist(playlistId, trackId) }
    }

    fun reorderPlaylistTrack(playlistId: Long, fromIndex: Int, toIndex: Int) {
        scope.launch { repository.reorderPlaylistTracks(playlistId, fromIndex, toIndex) }
    }

    fun getPlaylistTracksFlow(playlistId: Long): Flow<List<DownloadedTrack>> {
        return combine(
            repository.getTrackIdsForPlaylist(playlistId),
            tracksFlow
        ) { ids, allTracks ->
            val trackMap = allTracks.associateBy { it.id }
            ids.mapNotNull { trackMap[it] }
        }
    }

    fun playPlaylist(playlistId: Long, forceShuffle: Boolean = false, startTrack: DownloadedTrack? = null) {
        scope.launch {
            val ids = repository.getTrackIdsForPlaylist(playlistId).firstOrNull() ?: emptyList()
            val trackMap = tracksFlow.value.associateBy { it.id }
            val playlistTracks = ids.mapNotNull { trackMap[it] }
            if (playlistTracks.isNotEmpty()) {
                val target = startTrack ?: if (forceShuffle) playlistTracks.randomOrNull() else playlistTracks.firstOrNull()
                if (target != null) {
                    playTrackFromList(
                        target,
                        playlistTracks,
                        forceShuffle,
                        PlaybackSourceType.PLAYLIST,
                        playlistId.toString(),
                        playlistsFlow.value.firstOrNull { it.id == playlistId }?.name ?: "Playlist"
                    )
                }
            }
        }
    }

    fun scanDeviceLocalMusic(context: Context = application, onComplete: (Int) -> Unit = {}) {
        scope.launch {
            val count = repository.scanMediaStore(context)
            onComplete(count)
        }
    }

    fun rescanLibrary(context: Context = application, onComplete: (Int) -> Unit = {}) {
        scope.launch {
            val count = repository.fullLibraryRescan(context)
            onComplete(count)
        }
    }

    fun scanSelectedDirectory(treeUri: Uri, context: Context = application, onComplete: (Int) -> Unit = {}) {
        scope.launch {
            val count = repository.scanDirectoryTree(treeUri, context)
            onComplete(count)
        }
    }

    fun addLinkedMusicFolder(
        uriStr: String,
        displayName: String,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) {
        repository.addLinkedMusicFolder(uriStr, displayName)
        val ctx = context ?: application
        runCatching { Uri.parse(uriStr) }.getOrNull()?.let { uri ->
            if (uriStr.startsWith("content://")) {
                scanSelectedDirectory(uri, ctx, onComplete)
            } else {
                rescanLibrary(ctx, onComplete)
            }
        }
    }

    fun removeLinkedMusicFolder(uriStr: String, context: Context? = null) {
        repository.removeLinkedMusicFolder(uriStr)
        if (context != null) {
            rescanLibrary(context)
        }
    }

    fun setLinkedMusicFolders(
        folders: List<Pair<String, String>>,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) {
        repository.setLinkedMusicFolders(folders)
        val ctx = context ?: application
        rescanLibrary(ctx, onComplete)
    }
}
