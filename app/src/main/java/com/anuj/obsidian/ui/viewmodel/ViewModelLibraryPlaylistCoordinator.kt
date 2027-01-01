package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.repository.DuplicatePurgePlan
import com.anuj.obsidian.data.repository.FolderSyncResult
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.player.AudioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private val resolveOnlineStreamUrl: suspend (PlaylistOnlineTrack) -> String?,
    private val closeTagInspector: () -> Unit,
    private val showToast: (String, Int) -> Unit,
    /** Starts streaming playback for a just-downloaded item (play-while-downloading). */
    private val playSearchItem: (SearchResultItem) -> Unit = {}
) {
    private var autoScanStartupJob: Job? = null
    private var hasCompletedInitialGrace = false

    private val _syncingFolders = MutableStateFlow<Set<String>>(emptySet())
    val syncingFolders: StateFlow<Set<String>> = _syncingFolders.asStateFlow()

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

    fun downloadSingle(item: SearchResultItem, autoPlay: Boolean = true) {
        val extSnapshot = allExtensionsFlow.value
        val enabledIds = if (extSnapshot.isEmpty()) {
            setOf("jiosaavn", "soundcloud", "ytmusic-spotiflac")
        } else {
            extSnapshot.filter { it.isEnabled && it.isInstalled }.map { it.id.lowercase() }.toSet()
        }
        val hasPlayableProvider = com.anuj.obsidian.data.remote.MusicApiService.canResolveStreamsOnDemand(enabledIds)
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
            providerSource = item.provider,
            sourceTrackId = item.id
        )
        // Play-while-downloading: start streaming from the beginning right
        // away (the download keeps writing the file in the background; this
        // play instance rides the stream, the next play uses the file).
        // Batch downloads pass autoPlay=false so they never hijack playback.
        val current = playerManager.getCurrentTrack()
        val sameAsPlaying = current != null &&
            current.title.trim().equals(item.title.trim(), ignoreCase = true) &&
            current.artist.trim().equals(item.artist.trim(), ignoreCase = true)
        val willAutoPlay = autoPlay && !sameAsPlaying && !repository.settings.value.offlineMode
        if (willAutoPlay) {
            playSearchItem(item)
            showToast("Playing while downloading ${item.title}", Toast.LENGTH_SHORT)
        } else {
            showToast("Downloading ${item.title}", Toast.LENGTH_SHORT)
        }
    }

    fun downloadTrendingChart(chart: TrendingChart) {
        chart.tracks.forEach { downloadSingle(it, autoPlay = false) }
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
                val missingLyricsSubset = healedTracks.filter { !it.hasLyrics && it.lyrics.isBlank() }.take(15)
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
        scope.launch {
            repository.addTrackToPlaylist(playlistId, trackId)
            tracksFlow.value.firstOrNull { it.id == trackId }?.let { track ->
                repository.personalizationFeedbackStore.recordSessionInteraction(
                    track = track,
                    interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.PLAYLIST_ADDED
                )
            }
        }
    }

    fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) {
        scope.launch {
            repository.addTracksToPlaylist(playlistId, trackIds)
            val idSet = trackIds.toHashSet()
            tracksFlow.value.asSequence()
                .filter { it.id in idSet }
                .take(20)
                .forEach { track ->
                    repository.personalizationFeedbackStore.recordSessionInteraction(
                        track = track,
                        interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.PLAYLIST_ADDED
                    )
                }
        }
    }

    fun createPlaylistAndAddTracks(name: String, tracksToAdd: List<DownloadedTrack>) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        scope.launch {
            val playlistId = repository.createPlaylist(cleanName, "")
            val validIds = tracksToAdd.mapNotNull { it.id.takeIf { id -> id > 0L } }.distinct()
            if (validIds.isNotEmpty()) {
                repository.addTracksToPlaylist(playlistId, validIds)
                tracksToAdd.take(20).forEach { track ->
                    repository.personalizationFeedbackStore.recordSessionInteraction(
                        track = track,
                        interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.PLAYLIST_ADDED
                    )
                }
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

    fun addOnlineTrackToPlaylist(playlistId: Long, track: PlaylistOnlineTrack) {
        scope.launch {
            repository.addOnlineTrackToPlaylist(playlistId, track)
            showToast("Added \"${track.title}\" to playlist", Toast.LENGTH_SHORT)
        }
    }

    fun createPlaylistAndAddOnlineTracks(name: String, tracks: List<PlaylistOnlineTrack>) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        if (tracks.isEmpty()) return
        scope.launch {
            val playlistId = repository.createPlaylist(cleanName, "")
            val uniqueTracks = tracks.distinctBy { it.identityKey }
            for (track in uniqueTracks) {
                repository.addOnlineTrackToPlaylist(playlistId, track)
            }
            showToast("Created playlist \"$cleanName\" (${uniqueTracks.size} online tracks)", Toast.LENGTH_SHORT)
        }
    }

    fun getPlaylistOnlineTracksFlow(playlistId: Long): Flow<List<PlaylistOnlineTrack>> =
        repository.observePlaylistOnlineTracks(playlistId)

    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        scope.launch {
            val removed = repository.removeTrackFromPlaylist(playlistId, trackId)
            if (removed) showToast("Removed from playlist", Toast.LENGTH_SHORT)
        }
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

    /** Local + online playlist tracks interleaved by their shared orderIndex (display + queue order). */
    fun getPlaylistAllTracksFlow(playlistId: Long): Flow<List<DownloadedTrack>> {
        return combine(
            repository.observePlaylistTrackEntries(playlistId),
            tracksFlow,
            repository.observePlaylistOnlineTracks(playlistId)
        ) { entries, allTracks, onlineTracks ->
            val trackMap = allTracks.associateBy { it.id }
            val merged = entries.mapNotNull { entry ->
                trackMap[entry.trackId]?.let { entry.orderIndex to it }
            } + onlineTracks.map { it.orderIndex to it.toDisplayTrack() }
            merged.sortedBy { it.first }.map { it.second }.distinctBy { it.id }
        }
    }

    fun playPlaylist(playlistId: Long, forceShuffle: Boolean = false, startTrack: DownloadedTrack? = null) {
        scope.launch {
            val entries = repository.getPlaylistTrackEntries(playlistId)
            val onlineTracks = repository.getPlaylistOnlineTracks(playlistId)
            val trackMap = tracksFlow.value.associateBy { it.id }
            val localOrdered = entries.mapNotNull { entry ->
                trackMap[entry.trackId]?.let { entry.orderIndex to it }
            }

            // Online rows resolve lazily when the queue reaches them; resolving every entry up
            // front made tapping a playlist wait on N network lookups before the first note.
            val onlineDisplay = onlineTracks.map { it.orderIndex to it.toDisplayTrack() }

            // Local and online rows share one orderIndex space: interleave, don't concatenate.
            val allPlaylistTracks = (localOrdered + onlineDisplay)
                .sortedBy { it.first }
                .map { it.second }
                .distinctBy { it.id }
            if (allPlaylistTracks.isEmpty()) {
                withContext(Dispatchers.Main) {
                    showToast("Playlist is empty", Toast.LENGTH_SHORT)
                }
                return@launch
            }
            // Map a tapped UI track (online rows have no stream URL yet) to its queued entry.
            val target = startTrack?.let { tapped -> allPlaylistTracks.firstOrNull { it.id == tapped.id } ?: tapped }
                ?: if (forceShuffle) {
                com.anuj.obsidian.ui.player.SmartShuffleAlgorithms.pickRandomUniform(allPlaylistTracks)
            } else {
                allPlaylistTracks.firstOrNull()
            }
            if (target != null) {
                // Resolve only what is about to play; the rest is filled in as the queue advances.
                val resolvedTarget = if (target.id <= 0L && target.localFilePath.isBlank()) {
                    onlineTracks.firstOrNull { it.toDisplayTrack().id == target.id }
                        ?.let { row -> resolveOnlineStreamUrl(row) }
                        ?.let { url -> target.copy(localFilePath = url) }
                        ?: target
                } else {
                    target
                }
                val playList = if (resolvedTarget.localFilePath.isNotBlank()) {
                    allPlaylistTracks.map { if (it.id == resolvedTarget.id) resolvedTarget else it }
                } else {
                    allPlaylistTracks
                }
                playTrackFromList(
                    resolvedTarget,
                    playList,
                    forceShuffle,
                    PlaybackSourceType.PLAYLIST,
                    playlistId.toString(),
                    playlistsFlow.value.firstOrNull { it.id == playlistId }?.name ?: "Playlist"
                )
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
            val key = LibraryScannerRepository.normalizeFolderIdentifier(treeUri.toString())
            _syncingFolders.update { it + key }
            try {
                val res = repository.syncFolder(
                    folderUriOrPath = key,
                    pruneMissing = true,
                    ensureLinked = true,
                    context = context
                )
                onComplete(res.addedCount)
            } finally {
                _syncingFolders.update { it - key }
            }
        }
    }

    fun syncSpecificFolder(
        folderUriOrPath: String,
        displayName: String = "",
        pruneMissing: Boolean = true,
        ensureLinked: Boolean = false,
        context: Context = application,
        onComplete: (FolderSyncResult) -> Unit = {}
    ) {
        val key = LibraryScannerRepository.normalizeFolderIdentifier(folderUriOrPath)
        if (key.isBlank()) return
        scope.launch {
            _syncingFolders.update { it + key }
            try {
                val result = repository.syncFolder(
                    folderUriOrPath = key,
                    displayName = displayName.takeIf { it.isNotBlank() },
                    pruneMissing = pruneMissing,
                    ensureLinked = ensureLinked,
                    context = context
                )
                onComplete(result)
            } finally {
                _syncingFolders.update { it - key }
            }
        }
    }

    fun syncSelectedFolders(
        folders: List<Pair<String, String>>,
        pruneUnselectedTracks: Boolean = true,
        context: Context = application,
        onComplete: (List<FolderSyncResult>) -> Unit = {}
    ) {
        val keys = folders.map { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }.filter { it.isNotBlank() }.toSet()
        scope.launch {
            if (keys.isNotEmpty()) {
                _syncingFolders.update { it + keys }
            }
            try {
                val results = repository.syncSelectedFolders(
                    folders = folders,
                    pruneUnselectedTracks = pruneUnselectedTracks,
                    context = context
                )
                onComplete(results)
            } finally {
                if (keys.isNotEmpty()) {
                    _syncingFolders.update { it - keys }
                }
            }
        }
    }

    fun updateLinkedMusicFoldersSelectionOnly(folders: List<Pair<String, String>>) {
        val normalized = folders.distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
        repository.setLinkedMusicFolders(normalized)
    }

    fun addLinkedMusicFolder(
        uriStr: String,
        displayName: String,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) {
        val norm = LibraryScannerRepository.normalizeFolderIdentifier(uriStr)
        repository.addLinkedMusicFolder(norm, displayName)
        val ctx = context ?: application
        syncSpecificFolder(
            folderUriOrPath = norm,
            displayName = displayName,
            pruneMissing = false,
            ensureLinked = false,
            context = ctx
        ) { result ->
            onComplete(result.addedCount)
        }
    }

    fun removeLinkedMusicFolder(uriStr: String, context: Context? = null) {
        scope.launch {
            repository.removeLinkedMusicFolderAndAwait(uriStr)
            if (context != null && repository.settings.value.linkedMusicFolders.isEmpty()) {
                repository.scanMediaStore(context)
            }
        }
    }

    fun setLinkedMusicFolders(
        folders: List<Pair<String, String>>,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) {
        val ctx = context ?: application
        syncSelectedFolders(
            folders = folders,
            pruneUnselectedTracks = folders.isNotEmpty(),
            context = ctx
        ) { results ->
            onComplete(results.sumOf { it.addedCount })
        }
    }
}
