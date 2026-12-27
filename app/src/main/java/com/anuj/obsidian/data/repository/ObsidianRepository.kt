package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.DownloadDao
import com.anuj.obsidian.data.local.ExtensionDao
import com.anuj.obsidian.data.local.ListeningStatsDao
import com.anuj.obsidian.data.local.PlaylistDao
import com.anuj.obsidian.data.local.SearchHistoryDao
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.FullPlaybackState
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.SearchHistoryItem
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.toDownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * ObsidianRepository: Central aggregator repository for the Obsidian audio system.
 * Modularized and composed of specialized repositories for Settings, Search History, Playlists,
 * Listening Stats, Lyrics, Extensions, Scanner/Folders, and Downloads.
 */
class ObsidianRepository(
    private val context: Context,
    private val trackDao: TrackDao,
    private val extensionDao: ExtensionDao,
    private val downloadDao: DownloadDao,
    private val searchHistoryDao: SearchHistoryDao,
    private val playlistDao: PlaylistDao,
    private val listeningStatsDao: ListeningStatsDao,
    private val cachedLyricDao: com.anuj.obsidian.data.local.CachedLyricDao? = null,
    private val scope: CoroutineScope,
    private val playedSongHistoryDao: com.anuj.obsidian.data.local.PlayedSongHistoryDao? = null
) {
    // ---------------- Sub-Repositories ----------------
    val settingsRepository = SettingsRepository(context, trackDao, scope)
    val searchHistoryRepository = SearchHistoryRepository(searchHistoryDao)
    val playlistRepository = PlaylistRepository(playlistDao)

    fun pagedLibraryTracksFlow(chunkSize: Int = 250): Flow<List<DownloadedTrack>> = kotlinx.coroutines.flow.flow {
        val safeChunkSize = chunkSize.coerceAtLeast(1)
        val allAccumulated = ArrayList<DownloadedTrack>(safeChunkSize)
        var page = trackDao.getFirstTrackPage(safeChunkSize)
        allAccumulated.addAll(page.map { it.toDownloadedTrack() })
        var lastEmitted: List<DownloadedTrack> = if (page.isEmpty()) emptyList() else ArrayList(allAccumulated)
        emit(lastEmitted)

        while (page.size >= safeChunkSize) {
            val last = page[page.lastIndex]
            page = trackDao.getTracksAfterCursor(last.dateAddedTimestamp, last.id, safeChunkSize)
            if (page.isEmpty()) break
            allAccumulated.addAll(page.map { it.toDownloadedTrack() })
            lastEmitted = ArrayList(allAccumulated)
            emit(lastEmitted)
            if (page.size < safeChunkSize) break
            kotlinx.coroutines.yield()
        }

        trackDao.getAllTracks().collect { liveRows ->
            val liveTracks = liveRows.map { it.toDownloadedTrack() }
            if (liveTracks != lastEmitted) {
                lastEmitted = liveTracks
                emit(liveTracks)
            }
        }
    }.flowOn(Dispatchers.IO)

    // Single shared library flow so UI and ListeningStatsRepository never hold duplicate full-library copies
    val allTracks: Flow<List<DownloadedTrack>> = pagedLibraryTracksFlow(250)
        .conflate()
        .distinctUntilChanged()
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5000L),
            replay = 1
        )

    val listeningStatsRepository = ListeningStatsRepository(
        listeningStatsDao,
        allTracks,
        playedSongHistoryDao
    )
    val personalizationFeedbackStore =
        com.anuj.obsidian.data.repository.discovery.PersonalizationFeedbackStore.create(context)
    val lyricsRepository = LyricsRepository(context, trackDao, cachedLyricDao, settingsRepository.settings)

    /** Single-column lyrics read by track id (list flows no longer carry the payload). */
    suspend fun fetchLyricsTextForTrackId(id: Long): String =
        if (id > 0L) trackDao.getLyricsForTrack(id).orEmpty() else ""
    val extensionRepository = ExtensionRepository(extensionDao)
    val libraryScannerRepository = LibraryScannerRepository(context, trackDao, settingsRepository, scope)
    val downloadRepository = DownloadRepository(
        context = context,
        downloadDao = downloadDao,
        trackDao = trackDao,
        settingsRepository = settingsRepository,
        lyricsRepository = lyricsRepository,
        libraryScannerRepository = libraryScannerRepository,
        scope = scope
    )
    val libraryMetadataEnricher = com.anuj.obsidian.audio.fingerprint.LibraryMetadataEnricher(
        context = context,
        trackDao = trackDao,
        coroutineScope = scope
    )

    // ---------------- Flows & Live Data ----------------
    val trackDaoRef: TrackDao = trackDao
    val favoriteTracks: Flow<List<DownloadedTrack>> = trackDao.getFavoriteTracks()
        .map { rows -> rows.map { it.toDownloadedTrack() } }
    val hiResTracks: Flow<List<DownloadedTrack>> = trackDao.getHiResTracks()
        .map { rows -> rows.map { it.toDownloadedTrack() } }
    val allPlaylists: Flow<List<Playlist>> = playlistRepository.allPlaylists
    val allPlaylistTrackIds: Flow<List<Long>> = playlistRepository.allPlaylistTrackIds
    val extensions: Flow<List<ExtensionItem>> = extensionRepository.extensions
    val downloadTasks: Flow<List<DownloadTask>> = downloadRepository.downloadTasks
    val activeTasks: Flow<List<DownloadTask>> = downloadRepository.activeTasks
    val searchHistory: Flow<List<SearchHistoryItem>> = searchHistoryRepository.searchHistory
    val settings: StateFlow<AppSettings> = settingsRepository.settings

    val recentlyPlayedTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsRepository.recentlyPlayedTracksFlow
    val persistedRecentlyPlayedTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsRepository.persistedRecentlyPlayedTracksFlow
    val playedSongHistoryFlow: Flow<List<com.anuj.obsidian.data.model.PlayedSongHistory>> = listeningStatsRepository.playedSongHistoryFlow
    val onRepeatTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsRepository.onRepeatTracksFlow
    val forgottenFavoritesTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsRepository.forgottenFavoritesTracksFlow
    val analyticsSummary: Flow<AnalyticsSummary> = listeningStatsRepository.analyticsSummary

    // ---------------- Settings & Preferences Delegations ----------------
    fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsRepository.updateSettings(transform)
    fun persistThemeSettings(
        themePreset: String,
        customPrim: Long,
        customSec: Long,
        customBg: Long,
        perfMode: String,
        themeMode: String = settings.value.themeMode
    ) = settingsRepository.persistThemeSettings(themePreset, customPrim, customSec, customBg, perfMode, themeMode)
    fun persistThemeMode(themeMode: String) = settingsRepository.persistThemeMode(themeMode)
    fun persistGaplessSettings(gapless: Boolean, crossfadeSec: Float) = settingsRepository.persistGaplessSettings(gapless, crossfadeSec)
    fun persistVolumeNormalization(enabled: Boolean) = settingsRepository.persistVolumeNormalization(enabled)
    fun persistDualDeckEngineSettings(
        engineMode: String = settings.value.playbackEngineMode,
        autoMixEnabled: Boolean = settings.value.dualDeckAutoMixEnabled,
        autoMixDurationSec: Float = settings.value.dualDeckAutoMixDurationSec,
        aAudioLowLatency: Boolean = settings.value.dualDeckAAudioLowLatency,
        replayGainMode: String = settings.value.dualDeckReplayGainMode
    ) = settingsRepository.persistDualDeckEngineSettings(
        engineMode = engineMode,
        autoMixEnabled = autoMixEnabled,
        autoMixDurationSec = autoMixDurationSec,
        aAudioLowLatency = aAudioLowLatency,
        replayGainMode = replayGainMode
    )
    fun persistDspState(state: DspState) = settingsRepository.persistDspState(state)
    fun loadDspState(): DspState = settingsRepository.loadDspState()
    fun hasPersistedDspState(): Boolean = settingsRepository.hasPersistedDspState()
    fun persistLiquidGlassSettings(
        enabled: Boolean = settings.value.liquidGlassEnabled,
        intensity: Float = settings.value.liquidGlassIntensity
    ) = settingsRepository.persistLiquidGlassSettings(enabled, intensity)
    fun persistYtRelaySettings(
        baseUrl: String = settings.value.ytRelayBaseUrl,
        token: String = settings.value.ytRelayToken
    ) = settingsRepository.persistYtRelaySettings(baseUrl, token)
    fun persistVisualizerSettings(presetId: Int, bgEnabled: Boolean, alpha: Float, presetName: String = "", presetPath: String = "") =
        settingsRepository.persistVisualizerSettings(presetId, bgEnabled, alpha, presetName, presetPath)
    fun persistVisualizerCycleMode(mode: String) = settingsRepository.persistVisualizerCycleMode(mode)
    fun persistVisualizerColorMode(mode: String) = settingsRepository.persistVisualizerColorMode(mode)
    fun persistVisualizerMasterEnabled(enabled: Boolean) = settingsRepository.persistVisualizerMasterEnabled(enabled)
    fun persistVisualizerShowEverywhere(showEverywhere: Boolean) = settingsRepository.persistVisualizerShowEverywhere(showEverywhere)
    fun persistBackgroundVisualizerEnabled(enabled: Boolean) = settingsRepository.persistBackgroundVisualizerEnabled(enabled)
    fun persistVisualizerAboveChrome(aboveChrome: Boolean) = settingsRepository.persistVisualizerAboveChrome(aboveChrome)
    fun persistVisualizerBackgroundMode(mode: String) = settingsRepository.persistVisualizerBackgroundMode(mode)
    fun persistVisualizerFpsLimit(fps: Int) = settingsRepository.persistVisualizerFpsLimit(fps)
    fun persistVisualizerStyleCategory(category: String) = settingsRepository.persistVisualizerStyleCategory(category)
    fun persistAutoplayOnLaunch(enabled: Boolean) = settingsRepository.persistAutoplayOnLaunch(enabled)
    fun persistInactivityTimeout(minutes: Int) = settingsRepository.persistInactivityTimeout(minutes)
    fun persistAutoplayMode(mode: String) = settingsRepository.persistAutoplayMode(mode)
    fun persistAdvancedShuffleMode(mode: String) = settingsRepository.persistAdvancedShuffleMode(mode)
    fun persistSmartShuffleMode(mode: String) = settingsRepository.persistSmartShuffleMode(mode)
    fun persistPlayerControlsFade(enabled: Boolean, opacity: Float = settings.value.playerControlsFadeOpacity) =
        settingsRepository.persistPlayerControlsFade(enabled, opacity)
    fun persistQueueReturnMode(mode: String) = settingsRepository.persistQueueReturnMode(mode)
    fun persistHeadsetActions(autoresume: Boolean, fadeOut: Boolean, fadeOutDurSec: Float = 1.5f) =
        settingsRepository.persistHeadsetActions(autoresume, fadeOut, fadeOutDurSec)
    fun persistDynamicMaterialYou(enabled: Boolean) =
        settingsRepository.persistDynamicMaterialYou(enabled)
    fun persistLiveLyricsInNotification(enabled: Boolean) =
        settingsRepository.persistLiveLyricsInNotification(enabled)
    fun persistProgressiveBlurEnabled(enabled: Boolean) =
        settingsRepository.persistProgressiveBlurEnabled(enabled)
    fun persistDeviceDspAutoSwitch(enabled: Boolean) =
        settingsRepository.persistDeviceDspAutoSwitch(enabled)
    fun persistDiscordRichPresence(enabled: Boolean) =
        settingsRepository.persistDiscordRichPresence(enabled)
    fun persistAutoBackupConfig(enabled: Boolean, lastTimestamp: Long = settings.value.lastAutoBackupTimestamp) =
        settingsRepository.persistAutoBackupConfig(enabled, lastTimestamp)
    fun persistScrobbleSettings(
        lastFmEnabled: Boolean = settings.value.lastFmEnabled,
        lastFmUsername: String = settings.value.lastFmUsername,
        lastFmSessionKey: String = settings.value.lastFmSessionKey,
        lastFmApiKey: String = settings.value.lastFmApiKey,
        lastFmApiSecret: String = settings.value.lastFmApiSecret,
        listenBrainzEnabled: Boolean = settings.value.listenBrainzEnabled,
        listenBrainzToken: String = settings.value.listenBrainzToken
    ) = settingsRepository.persistScrobbleSettings(
        lastFmEnabled = lastFmEnabled,
        lastFmUsername = lastFmUsername,
        lastFmSessionKey = lastFmSessionKey,
        lastFmApiKey = lastFmApiKey,
        lastFmApiSecret = lastFmApiSecret,
        listenBrainzEnabled = listenBrainzEnabled,
        listenBrainzToken = listenBrainzToken
    )
    fun persistDynamicCanvasSettings(
        enabled: Boolean,
        preset: String,
        alpha: Float = settings.value.dynamicCanvasAlpha
    ) = settingsRepository.persistDynamicCanvasSettings(enabled, preset, alpha)
    fun persistShowLayoutBounds(enabled: Boolean) = settingsRepository.persistShowLayoutBounds(enabled)
    fun setOfflineMode(enabled: Boolean) = settingsRepository.setOfflineMode(enabled)
    fun saveVisualizerFadeOpacity(opacity: Float) = settingsRepository.saveVisualizerFadeOpacity(opacity)
    fun saveVisualizerFadeMode(mode: com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode) = settingsRepository.saveVisualizerFadeMode(mode)
    fun getVisualizerFadeOpacity(): Float = settingsRepository.getVisualizerFadeOpacity()
    fun getVisualizerFadeMode(): com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode = settingsRepository.getVisualizerFadeMode()
    fun addLinkedMusicFolder(folderUri: String, folderName: String) = settingsRepository.addLinkedMusicFolder(folderUri, folderName)
    fun setLinkedMusicFolders(folders: List<Pair<String, String>>) = settingsRepository.setLinkedMusicFolders(folders)
    fun removeLinkedMusicFolder(folderUri: String, externalScope: CoroutineScope = scope) =
        settingsRepository.removeLinkedMusicFolder(folderUri, externalScope)
    suspend fun removeLinkedMusicFolderAndAwait(folderUri: String) =
        settingsRepository.removeLinkedMusicFolderAndAwait(folderUri)
    fun setHiddenLibraryFolders(folders: Set<String>) = settingsRepository.setHiddenLibraryFolders(folders)
    fun setFolderVisibility(folderUriOrPath: String, visible: Boolean): Boolean =
        settingsRepository.setFolderVisibility(folderUriOrPath, visible)
    fun toggleFolderVisibility(folderUriOrPath: String): Boolean =
        settingsRepository.toggleFolderVisibility(folderUriOrPath)
    fun showAllHiddenFolders() = settingsRepository.showAllHiddenFolders()

    fun saveLastPlaybackState(track: DownloadedTrack, positionSec: Float) = settingsRepository.saveLastPlaybackState(track, positionSec)
    fun saveFullPlaybackState(
        track: DownloadedTrack?,
        positionSec: Float,
        isPlaying: Boolean,
        isShuffle: Boolean,
        repeatMode: Int,
        speed: Float,
        autoplayMode: String,
        queueTrackIds: List<Long>,
        shuffledTrackIds: List<Long>,
        shuffledIndex: Int
    ) = settingsRepository.saveFullPlaybackState(track, positionSec, isPlaying, isShuffle, repeatMode, speed, autoplayMode, queueTrackIds, shuffledTrackIds, shuffledIndex)

    suspend fun restoreFullPlaybackState(): FullPlaybackState = settingsRepository.restoreFullPlaybackState()
    suspend fun restoreActiveQueue(): List<Long> = settingsRepository.restoreActiveQueue()
    suspend fun restoreShuffledQueue(): Pair<List<Long>, Int> = settingsRepository.restoreShuffledQueue()
    fun saveActiveQueue(trackIds: List<Long>) = settingsRepository.saveActiveQueue(trackIds)
    fun saveShuffledQueue(trackIds: List<Long>, shuffledIndex: Int) = settingsRepository.saveShuffledQueue(trackIds, shuffledIndex)
    fun savePlaybackSessionSnapshot(
        snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot,
        urgent: Boolean = false
    ) = settingsRepository.savePlaybackSessionSnapshot(snapshot, urgent = urgent)
    fun savePlaybackSessionSnapshotSync(snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot) =
        settingsRepository.savePlaybackSessionSnapshotSync(snapshot)

    fun clearPlaybackSessionSnapshot() = settingsRepository.clearPlaybackSessionSnapshot()

    suspend fun restorePlaybackSessionSnapshot(): com.anuj.obsidian.data.model.PlaybackSessionSnapshot? =
        settingsRepository.restorePlaybackSessionSnapshot()

    // ---------------- Search History ----------------
    suspend fun addSearchHistory(query: String) = searchHistoryRepository.addSearchHistory(query)
    suspend fun removeSearchHistory(query: String) = searchHistoryRepository.removeSearchHistory(query)
    suspend fun clearSearchHistory() = searchHistoryRepository.clearSearchHistory()

    // ---------------- Listening Stats & Played Song History ----------------
    suspend fun recordTrackPlayed(trackId: Long, nowMs: Long = System.currentTimeMillis()) =
        listeningStatsRepository.recordTrackPlayed(trackId, nowMs)
    suspend fun recordSongStarted(track: DownloadedTrack, nowMs: Long = System.currentTimeMillis()) =
        listeningStatsRepository.recordSongStarted(track, nowMs)
    suspend fun recordSongCompleted(track: DownloadedTrack, nowMs: Long = System.currentTimeMillis()) =
        listeningStatsRepository.recordSongCompleted(track, nowMs)
    suspend fun recordSongSkipped(track: DownloadedTrack, nowMs: Long = System.currentTimeMillis()) =
        listeningStatsRepository.recordSongSkipped(track, nowMs)
    suspend fun getPlayedHistorySnapshot(limit: Int = 100): List<com.anuj.obsidian.data.model.PlayedSongHistory> =
        listeningStatsRepository.getPlayedHistorySnapshot(limit)

    /**
     * Resets personalisation feedback, adaptive exploration weights, and taste cache
     * while preserving downloaded music library and listening history records.
     */
    fun resetPersonalization(nowMs: Long = System.currentTimeMillis()) {
        personalizationFeedbackStore.resetPersonalization(nowMs)
        RecommendationEngine.trimMemoryCache()
    }

    // ---------------- Playlists ----------------
    fun getTrackIdsForPlaylist(playlistId: Long): Flow<List<Long>> = playlistRepository.getTrackIdsForPlaylist(playlistId)
    suspend fun createPlaylist(name: String, description: String = ""): Long = playlistRepository.createPlaylist(name, description)
    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long) = playlistRepository.addTrackToPlaylist(playlistId, trackId)
    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) = playlistRepository.addTracksToPlaylist(playlistId, trackIds)
    suspend fun reorderPlaylistTracks(playlistId: Long, fromIndex: Int, toIndex: Int) = playlistRepository.reorderPlaylistTracks(playlistId, fromIndex, toIndex)
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) = playlistRepository.removeTrackFromPlaylist(playlistId, trackId)
    suspend fun deletePlaylist(playlist: Playlist) = playlistRepository.deletePlaylist(playlist)
    suspend fun addOnlineTrackToPlaylist(playlistId: Long, track: PlaylistOnlineTrack) = playlistRepository.addOnlineTrackToPlaylist(playlistId, track)
    suspend fun removeOnlineTrackFromPlaylist(playlistId: Long, identityKey: String) = playlistRepository.removeOnlineTrackFromPlaylist(playlistId, identityKey)
    fun observePlaylistOnlineTracks(playlistId: Long): Flow<List<PlaylistOnlineTrack>> = playlistRepository.observePlaylistOnlineTracks(playlistId)
    suspend fun getPlaylistOnlineTracks(playlistId: Long): List<PlaylistOnlineTrack> = playlistRepository.getPlaylistOnlineTracks(playlistId)
    fun observePlaylistTrackEntries(playlistId: Long): Flow<List<com.anuj.obsidian.data.model.PlaylistTrack>> = playlistRepository.observePlaylistTrackEntries(playlistId)
    suspend fun getPlaylistTrackEntries(playlistId: Long): List<com.anuj.obsidian.data.model.PlaylistTrack> = playlistRepository.getPlaylistTrackEntries(playlistId)

    // ---------------- Extensions ----------------
    val installedExtensions: Flow<List<ExtensionItem>> = extensionRepository.extensions
    suspend fun autoUpdateExtensions(customRepoUrls: List<String> = emptyList(), forceRefresh: Boolean = false): Int =
        extensionRepository.autoUpdateExtensions(customRepoUrls, forceRefresh)
    suspend fun syncRegistryEntries(entries: List<com.anuj.obsidian.data.model.ExtensionRegistryEntry>): Int =
        extensionRepository.syncRegistryEntries(entries)
    suspend fun toggleExtension(extension: ExtensionItem) = extensionRepository.toggleExtension(extension)
    suspend fun setOnlyProviderEnabled(providerId: String) = extensionRepository.setOnlyProviderEnabled(providerId)
    suspend fun installExtension(extension: ExtensionItem) = extensionRepository.installExtension(extension)
    suspend fun uninstallExtension(extension: ExtensionItem) = extensionRepository.uninstallExtension(extension)
    suspend fun addCustomExtension(name: String, repoUrl: String, author: String, description: String) =
        extensionRepository.addCustomExtension(name, repoUrl, author, description)

    // ---------------- Lyrics ----------------
    suspend fun fetchAndSaveLyricsForTrack(track: DownloadedTrack, forceRefresh: Boolean = false): String =
        lyricsRepository.fetchAndSaveLyricsForTrack(track, forceRefresh)

    suspend fun fetchAndSaveLyricsDetailed(
        track: DownloadedTrack,
        forceRefresh: Boolean = false
    ): com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryResult =
        lyricsRepository.fetchAndSaveLyricsDetailed(track, forceRefresh)

    suspend fun updateTrackLyrics(trackId: Long, lyrics: String) {
        if (trackId > 0) {
            trackDao.updateLyrics(trackId, lyrics)
        }
    }

    // ---------------- Library Scanning & File Operations ----------------
    val libraryExtractionStatus: kotlinx.coroutines.flow.StateFlow<LibraryExtractionStatus>
        get() = libraryScannerRepository.extractionStatus
    fun startBackgroundTagSync() = libraryScannerRepository.startBackgroundTagSync()
    suspend fun enrichTrackOnDemand(track: DownloadedTrack): DownloadedTrack? =
        libraryScannerRepository.enrichTrackOnDemand(track)
    suspend fun deduplicateDatabaseTracks() = libraryScannerRepository.deduplicateDatabaseTracks()
    suspend fun scanDirectoryTree(treeUri: Uri, context: Context): Int = libraryScannerRepository.scanDirectoryTree(treeUri, context)
    suspend fun getAvailableAudioFolders(context: Context): List<Pair<String, Int>> = libraryScannerRepository.getAvailableAudioFolders(context)
    suspend fun autoScanSavedDirectory(context: Context) = libraryScannerRepository.autoScanSavedDirectory(context)
    suspend fun scanMediaStore(context: Context): Int = libraryScannerRepository.scanMediaStore(context)
    suspend fun fullLibraryRescan(context: Context): Int = libraryScannerRepository.fullLibraryRescan(context)
    suspend fun syncFolder(
        folderUriOrPath: String,
        displayName: String? = null,
        pruneMissing: Boolean = true,
        ensureLinked: Boolean = false,
        context: Context
    ): FolderSyncResult = libraryScannerRepository.syncFolder(
        folderUriOrPath = folderUriOrPath,
        displayName = displayName,
        pruneMissing = pruneMissing,
        ensureLinked = ensureLinked,
        context = context
    )
    suspend fun syncSelectedFolders(
        folders: List<Pair<String, String>>,
        pruneUnselectedTracks: Boolean = false,
        context: Context
    ): List<FolderSyncResult> = libraryScannerRepository.syncSelectedFolders(
        folders = folders,
        pruneUnselectedTracks = pruneUnselectedTracks,
        context = context
    )
    suspend fun importAudioFile(uri: Uri, context: Context) = libraryScannerRepository.importAudioFile(uri, context)
    suspend fun importLocalAudioFiles(uris: List<Uri>): Int = libraryScannerRepository.importLocalAudioFiles(uris)
    suspend fun updateTrackTags(
        trackId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        trackNumber: Int = 1,
        discNumber: Int = 1,
        lyrics: String = ""
    ) = libraryScannerRepository.updateTrackTags(trackId, title, artist, album, genre, year, trackNumber, discNumber, lyrics)

    // ---------------- Download Engine ----------------
    fun startDownload(
        title: String,
        artist: String,
        album: String,
        albumArtUrl: String,
        quality: String = "Lossless Audio",
        lyrics: String = "",
        isrc: String = "",
        streamUrl: String = "",
        durationSeconds: Int = 210,
        isTemp: Boolean = false,
        releaseDate: String = "2024",
        genre: String = "Lossless",
        trackNumber: Int = 1,
        providerSource: String = "",
        sourceTrackId: String = "",
        onComplete: ((String) -> Unit)? = null
    ) = downloadRepository.startDownload(
        title = title,
        artist = artist,
        album = album,
        albumArtUrl = albumArtUrl,
        quality = quality,
        lyrics = lyrics,
        isrc = isrc,
        streamUrl = streamUrl,
        durationSeconds = durationSeconds,
        isTemp = isTemp,
        releaseDate = releaseDate,
        genre = genre,
        trackNumber = trackNumber,
        providerSource = providerSource,
        sourceTrackId = sourceTrackId,
        onComplete = onComplete
    )

    suspend fun clearCompletedDownloads() = downloadRepository.clearCompletedDownloads()
    suspend fun cancelDownload(taskId: Long) = downloadRepository.cancelDownload(taskId)
    suspend fun retryDownload(taskId: Long) = downloadRepository.retryDownload(taskId)
    suspend fun retryAllFailedDownloads() = downloadRepository.retryAllFailedDownloads()
    suspend fun retryTagging(taskId: Long) = downloadRepository.retryTagging(taskId)
    fun persistDownloadEngineSettings(
        concurrentThreads: Int = settingsRepository.settings.value.downloadConcurrentThreads,
        wifiOnly: Boolean = settingsRepository.settings.value.downloadOverWifiOnly,
        autoRetryFailed: Boolean = settingsRepository.settings.value.autoRetryFailed,
        destinationMode: String = settingsRepository.settings.value.downloadDestinationMode
    ) = settingsRepository.persistDownloadEngineSettings(
        concurrentThreads = concurrentThreads,
        wifiOnly = wifiOnly,
        autoRetryFailed = autoRetryFailed,
        destinationMode = destinationMode
    )

    // ---------------- Direct Track CRUD ----------------
    suspend fun getAllTracksList(): List<DownloadedTrack> = withContext(Dispatchers.IO) {
        trackDao.getAllTracksList()
    }

    suspend fun getTrackById(id: Long): DownloadedTrack? = withContext(Dispatchers.IO) {
        trackDao.getTrackById(id)
    }

    private val favoriteMutex = Mutex()

    private suspend fun findFavoriteTarget(track: DownloadedTrack): DownloadedTrack? = when {
        track.id > 0L -> trackDao.getTrackById(track.id)
            ?: track.localFilePath.takeIf { it.isNotBlank() }?.let { trackDao.getTrackByPath(it) }
        track.localFilePath.isNotBlank() -> trackDao.getTrackByPath(track.localFilePath)
        else -> null
    }

    suspend fun setFavoriteTrack(track: DownloadedTrack, isFavorite: Boolean): DownloadedTrack =
        withContext(Dispatchers.IO) {
            favoriteMutex.withLock {
                val existing = findFavoriteTarget(track)
                if (existing != null) {
                    // Always issue the UPDATE so Room emits a fresh list and pending intents can reconcile.
                    if (existing.id > 0L) {
                        trackDao.setFavorite(existing.id, isFavorite)
                    }
                    existing.copy(isFavorite = isFavorite)
                } else {
                    val baseTrack = if (track.id > 0L) track else track.copy(id = 0L)
                    val updated = baseTrack.copy(isFavorite = isFavorite)
                    val insertedId = trackDao.insertTrack(updated)
                    updated.copy(id = if (insertedId > 0L) insertedId else baseTrack.id)
                }
            }
        }

    suspend fun toggleFavorite(track: DownloadedTrack): DownloadedTrack = withContext(Dispatchers.IO) {
        favoriteMutex.withLock {
            val existing = findFavoriteTarget(track)
            if (existing != null && existing.id > 0L) {
                val affected = trackDao.toggleFavoriteById(existing.id)
                if (affected > 0) {
                    val nextFav = trackDao.getFavoriteFlagById(existing.id) ?: !existing.isFavorite
                    return@withLock existing.copy(isFavorite = nextFav)
                }
            }
            val nextFav = !(existing?.isFavorite ?: track.isFavorite)
            if (existing != null) {
                if (existing.id > 0L) trackDao.setFavorite(existing.id, nextFav)
                existing.copy(isFavorite = nextFav)
            } else {
                val baseTrack = if (track.id > 0L) track else track.copy(id = 0L)
                val updated = baseTrack.copy(isFavorite = nextFav)
                val insertedId = trackDao.insertTrack(updated)
                updated.copy(id = if (insertedId > 0L) insertedId else baseTrack.id)
            }
        }
    }

    suspend fun setFavoriteTracksBatch(
        tracks: List<DownloadedTrack>,
        isFavorite: Boolean
    ): List<DownloadedTrack> = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext emptyList()
        favoriteMutex.withLock {
            val result = ArrayList<DownloadedTrack>(tracks.size)
            val pendingIds = ArrayList<Long>(tracks.size)
            val pendingIdSet = HashSet<Long>(tracks.size)
            val pendingFallback = ArrayList<Pair<Int, DownloadedTrack>>()
            for (track in tracks) {
                val existing = findFavoriteTarget(track)
                if (existing != null) {
                    if (existing.id > 0L) {
                        pendingIds.add(existing.id)
                        pendingIdSet.add(existing.id)
                    } else {
                        pendingFallback.add(result.size to existing)
                    }
                    result.add(existing.copy(isFavorite = isFavorite))
                } else {
                    val baseTrack = if (track.id > 0L) track else track.copy(id = 0L)
                    val updated = baseTrack.copy(isFavorite = isFavorite)
                    val insertedId = trackDao.insertTrack(updated)
                    result.add(updated.copy(id = if (insertedId > 0L) insertedId else baseTrack.id))
                }
            }
            if (pendingIds.isNotEmpty()) {
                val affected = trackDao.setFavoriteByIdsChunked(pendingIds, isFavorite)
                if (affected != pendingIdSet.size) {
                    for (id in pendingIdSet) trackDao.setFavorite(id, isFavorite)
                }
            }
            for ((index, existing) in pendingFallback) {
                if (existing.id > 0L) trackDao.setFavorite(existing.id, isFavorite)
                result[index] = existing.copy(isFavorite = isFavorite)
            }
            result
        }
    }

    // List-flow projections carry lyrics="" (see LibraryTrackRow): writing
    // such a row back would wipe saved lyrics. Restore them from the DB
    // row when the projection says lyrics exist. Matches updateTrackTags'
    // existing blank-keeps-existing semantics.
    private suspend fun DownloadedTrack.withSavedLyricsIfProjected(): DownloadedTrack =
        if (lyrics.isBlank() && hasLyrics && id > 0L) {
            copy(lyrics = trackDao.getLyricsForTrack(id).orEmpty())
        } else {
            this
        }

    suspend fun updateTrack(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        trackDao.updateTrack(track.withSavedLyricsIfProjected())
    }

    suspend fun updateTracksBatch(tracks: List<DownloadedTrack>) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        for (chunk in tracks.chunked(500)) {
            trackDao.updateTracks(chunk.map { it.withSavedLyricsIfProjected() })
        }
    }

    suspend fun insertTrack(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        trackDao.insertTrack(track)
    }

    suspend fun insertAllTracks(tracks: List<DownloadedTrack>) = withContext(Dispatchers.IO) {
        trackDao.insertTracks(tracks)
    }

    suspend fun deleteTrack(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        trackDao.deleteTrackWithDependents(track)
    }

    suspend fun deleteTracksBatch(tracks: List<DownloadedTrack>) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        val ids = tracks.mapNotNull { it.id.takeIf { id -> id > 0L } }
        if (ids.isNotEmpty()) {
            trackDao.deleteTracksByIdsChunked(ids)
        }
        val orphans = tracks.filter { it.id <= 0L }
        if (orphans.isNotEmpty()) {
            trackDao.deleteTracks(orphans)
        }
    }

    suspend fun deleteTrackFromStorage(track: DownloadedTrack, context: Context? = null) = withContext(Dispatchers.IO) {
        deleteTrackFilesQuietly(track)
        trackDao.deleteTrackWithDependents(track)
    }

    suspend fun deleteTracksFromStorage(tracks: List<DownloadedTrack>, context: Context? = null) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        for (track in tracks) {
            deleteTrackFilesQuietly(track)
        }
        val ids = tracks.mapNotNull { it.id.takeIf { id -> id > 0L } }
        if (ids.isNotEmpty()) {
            trackDao.deleteTracksByIdsChunked(ids)
        }
        val orphans = tracks.filter { it.id <= 0L }
        if (orphans.isNotEmpty()) {
            trackDao.deleteTracks(orphans)
        }
    }

    private fun deleteTrackFilesQuietly(track: DownloadedTrack, context: Context? = null) {
        try {
            val rawPath = track.localFilePath
            if (rawPath.startsWith("content://")) {
                // SAF-imported track: delete the document itself, not just the library row.
                val uri = Uri.parse(rawPath)
                context?.let { ctx ->
                    runCatching {
                        if (DocumentsContract.isDocumentUri(ctx, uri)) {
                            DocumentsContract.deleteDocument(ctx.contentResolver, uri)
                        } else {
                            ctx.contentResolver.delete(uri, null, null) > 0
                        }
                    }
                }
                return
            }
            if (rawPath.isNotBlank()) {
                val file = File(rawPath)
                if (file.exists()) {
                    file.delete()
                }
                val lrcFile = File(file.parentFile, file.nameWithoutExtension + ".lrc")
                if (lrcFile.exists()) {
                    lrcFile.delete()
                }
            }
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianRepository.deleteTrackFromStorage")
        }
    }

    suspend fun removeTrackFromLibraryOnly(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        trackDao.deleteTrackWithDependents(track)
    }

    suspend fun sanitizeLibraryMetadata() = withContext(Dispatchers.IO) {
        try {
            trackDao.clearLossyBitDepths()
            trackDao.sanitizeFakeSampleRates()
            trackDao.sanitizeUnknownSampleRates()
            trackDao.sanitizeUnknownBitDepths()
            trackDao.forEachTrackPage(250) { page ->
                val toUpdate = ArrayList<DownloadedTrack>()
                for (t in page) {
                    try {
                        if (t.localFilePath.isNotBlank() && !t.localFilePath.startsWith("http")) {
                            val file = File(t.localFilePath)
                            if (file.exists() && file.isFile) {
                                val realFormat = file.extension.uppercase().ifBlank { t.format }
                                val fmtLower = realFormat.lowercase()
                                val isLossless = fmtLower in LOSSLESS_EXTENSIONS
                                val needsBitDepth = isLossless && (t.bitDepth.isBlank() || t.bitDepth.equals("UNKNOWN", true))
                                val hasLossyBitDepth = !isLossless && t.bitDepth.isNotBlank()
                                val needsSampleRate = t.sampleRate.isBlank() || t.sampleRate.equals("UNKNOWN", true)
                                val needsDuration = t.durationSeconds <= 0
                                val needsFormat = realFormat.isNotBlank() && realFormat != t.format

                                if (!needsBitDepth && !needsSampleRate && !needsDuration) {
                                    if (hasLossyBitDepth || needsFormat) {
                                        toUpdate.add(
                                            t.copy(
                                                bitDepth = if (isLossless) t.bitDepth else "",
                                                format = realFormat
                                            )
                                        )
                                    }
                                    continue
                                }

                                val real = com.anuj.obsidian.data.local.AudioMetadataExtractor.extract(
                                    context = context,
                                    uri = android.net.Uri.fromFile(file),
                                    fallbackName = file.name,
                                    docFile = null,
                                    localFilePath = t.localFilePath
                                )
                                val realBitDepth = if (isLossless) {
                                    real.bitDepth.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) } ?: t.bitDepth
                                } else {
                                    ""
                                }
                                val realSampleRate = real.sampleRate.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) } ?: t.sampleRate
                                val realDuration = if (real.durationSeconds > 0) real.durationSeconds else t.durationSeconds

                                if (realBitDepth != t.bitDepth || realSampleRate != t.sampleRate || realFormat != t.format || (realDuration > 0 && realDuration != t.durationSeconds)) {
                                    toUpdate.add(
                                        t.copy(
                                            bitDepth = realBitDepth,
                                            sampleRate = realSampleRate,
                                            format = realFormat,
                                            durationSeconds = realDuration
                                        )
                                    )
                                }
                            }
                        }
                    } catch (trackErr: Throwable) {
                        if (trackErr is kotlinx.coroutines.CancellationException) throw trackErr
                        ObsidianCrashLogger.logException(trackErr, "ObsidianRepository.sanitizeLibraryMetadata.track")
                    }
                }
                if (toUpdate.isNotEmpty()) {
                    runCatching { trackDao.updateTracks(toUpdate) }.onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        ObsidianCrashLogger.logException(err, "ObsidianRepository.sanitizeLibraryMetadata.updateBatch")
                        for (item in toUpdate) {
                            com.anuj.obsidian.util.runCatchingCancellable { trackDao.updateTrack(item) }.onFailure { itemErr ->
                                ObsidianCrashLogger.logException(itemErr, "ObsidianRepository.sanitizeLibraryMetadata.updateSingle(${item.id})")
                            }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "ObsidianRepository.sanitizeLibraryMetadata")
        }
    }

    // ---------------- Search & Discovery ----------------
    suspend fun parseUrlOrSearch(query: String): List<SearchResultItem> {
        if (settingsRepository.settings.value.offlineMode) {
            val q = query.trim()
            val queryTokens = if (q.isEmpty()) emptyList() else q.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
            val matched = ArrayList<SearchResultItem>()
            trackDao.forEachTrackPage(500) { page ->
                for (track in page) {
                    val matchesAll = queryTokens.isEmpty() || queryTokens.all { token ->
                        track.title.contains(token, ignoreCase = true) ||
                            track.artist.contains(token, ignoreCase = true) ||
                            track.album.contains(token, ignoreCase = true) ||
                            track.genre.contains(token, ignoreCase = true) ||
                            track.providerSource.contains(token, ignoreCase = true) ||
                            track.localFilePath.contains(token, ignoreCase = true)
                    }
                    if (matchesAll) {
                        matched.add(
                            SearchResultItem(
                                id = track.id.toString(),
                                title = track.title,
                                artist = track.artist,
                                album = track.album,
                                durationSeconds = track.durationSeconds,
                                coverUrl = track.albumArtUrl,
                                streamUrl = track.localFilePath,
                                provider = "Local (Offline)",
                                bitDepth = track.bitDepth,
                                sampleRate = track.sampleRate,
                                isrc = track.isrc,
                                releaseYear = track.releaseDate
                            )
                        )
                    }
                }
            }
            return matched
        }
        return MusicApiService.searchTracks(query)
    }

    private companion object {
        val LOSSLESS_EXTENSIONS = setOf("flac", "alac", "wav", "dsf", "dff", "aiff", "aif", "pcm")
        val WHITESPACE_REGEX = "\\s+".toRegex()
    }
}
