package com.anuj.obsidian.ui

import com.anuj.obsidian.util.runCatchingCancellable
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anuj.obsidian.CrashLogEntry
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.RecurringCrashGroup
import com.anuj.obsidian.audio.fingerprint.LibraryMetadataEnricher
import com.anuj.obsidian.data.model.PlayerControlPrefs
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.DspPreset
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.ExtensionRegistryEntry
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.GlobalSearchResultsState
import com.anuj.obsidian.data.model.ObsidianDspPreset
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.data.model.SearchHistoryItem
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.local.AudioMetadataExtractor
import com.anuj.obsidian.ui.controller.BatchTagController
import com.anuj.obsidian.ui.controller.QueueController
import com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.player.ObsidianPlaybackTileService
import com.anuj.obsidian.ui.player.ObsidianWidgetProvider
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import com.anuj.obsidian.ui.viewmodel.FavoriteOverrideLookup
import com.anuj.obsidian.ui.viewmodel.patchTracksFavorites
import com.anuj.obsidian.ui.visualizer.VisualizerFadeController
import com.anuj.obsidian.util.DiscordLyricSnapshot
import com.anuj.obsidian.util.AvailableUpdate
import com.anuj.obsidian.util.DiscordRpcState
import com.anuj.obsidian.util.DiscordRichPresenceManager
import com.anuj.obsidian.util.GitHubUpdateChecker
import com.anuj.obsidian.util.resolveDiscordLyricSnapshot
import com.anuj.obsidian.util.StorageCleanupStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Top-level models (AppTab, AutoplayMode, FileNodeItem, PlayerState) live in ui/viewmodel/ObsidianViewModelModels.kt


class ObsidianViewModel(application: Application) : AndroidViewModel(application) {

    private val vmExceptionHandler = com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianViewModel")
    internal val safeViewModelScope: kotlinx.coroutines.CoroutineScope by lazy {
        kotlinx.coroutines.CoroutineScope(viewModelScope.coroutineContext + vmExceptionHandler)
    }

    val repository: ObsidianRepository = ObsidianApplication.repository
    val playerManager: AudioPlayerManager = ObsidianApplication.playerManager
    val libraryMetadataEnricher: LibraryMetadataEnricher = repository.libraryMetadataEnricher
    val queueController = QueueController(playerManager)
    val batchTagController = BatchTagController(application, repository.trackDaoRef)
    internal val searchPlaybackCoordinator = SearchPlaybackCoordinator()
    internal val latestUiPlaybackEpoch = java.util.concurrent.atomic.AtomicLong(0L)

    /** Discord Rich Presence manager — mirrors playback state into a Discord ACTIVITY payload. */
    internal val discordRichPresenceManager by lazy {
        DiscordRichPresenceManager(
            context = application,
            scope = safeViewModelScope,
            enabledFlow = settings.map { it.discordRichPresenceEnabled },
            currentTrackProvider = { _playerState.value.currentTrack },
            isPlayingProvider = { _playerState.value.isPlaying },
            positionSecondsProvider = { _currentPositionSeconds.value },
            durationSecondsProvider = { _playerState.value.durationSeconds },
            lyricsProvider = {
                _currentTrackLyrics.value.ifBlank {
                    _playerState.value.currentTrack?.lyrics.orEmpty()
                }
            }
        )
    }

    /** Latest GitHub release if an update is available; null when up to date. */
    private val _updateInfo = MutableStateFlow<AvailableUpdate?>(null)
    val updateInfo: StateFlow<AvailableUpdate?> = _updateInfo.asStateFlow()

    /** Checks GitHub for a newer release and publishes it to [updateInfo]. */
    fun checkForUpdates() {
        safeViewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val info = GitHubUpdateChecker.checkForUpdates(getApplication<Application>())
                    _updateInfo.value = info
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "GitHubUpdateChecker.checkForUpdates")
                    Log.d("GitHubUpdateChecker", "Update check failed: ${e.message}")
                }
            }
        }
    }

    fun dismissUpdate() {
        _updateInfo.value = null
    }

    // Navigation & Overlays
    private val _currentTab = MutableStateFlow(AppTab.HOME)
    val currentTab: StateFlow<AppTab> = _currentTab.asStateFlow()

    internal val _queueUndoBanner = MutableStateFlow<com.anuj.obsidian.ui.player.QueueUndoSnapshot?>(null)
    val queueUndoBanner: StateFlow<com.anuj.obsidian.ui.player.QueueUndoSnapshot?> = _queueUndoBanner.asStateFlow()

    internal val uiPrefs by lazy {
        getApplication<Application>().getSharedPreferences("obsidian_prefs", Context.MODE_PRIVATE)
    }

    internal val _librarySortMode = MutableStateFlow(
        uiPrefs.getString("library_sort_mode", "DATE_ADDED") ?: "DATE_ADDED"
    )
    val librarySortMode: StateFlow<String> = _librarySortMode.asStateFlow()

    internal val _librarySortDescending = MutableStateFlow(
        uiPrefs.getBoolean("library_sort_descending", true)
    )
    val librarySortDescending: StateFlow<Boolean> = _librarySortDescending.asStateFlow()

    internal val _librarySearchFilter = MutableStateFlow("")
    val librarySearchFilter: StateFlow<String> = _librarySearchFilter.asStateFlow()

    internal val _libraryFolderFilter = MutableStateFlow<String?>(null)
    val libraryFolderFilter: StateFlow<String?> = _libraryFolderFilter.asStateFlow()

    // Quick filter chips: "ALL", "FAVORITES", "LOSSLESS", "LYRICS"
    internal val _libraryQuickFilter = MutableStateFlow(
        uiPrefs.getString("library_quick_filter", "ALL") ?: "ALL"
    )
    val libraryQuickFilter: StateFlow<String> = _libraryQuickFilter.asStateFlow()

    fun setLibrarySortMode(modeName: String) {
        if (_librarySortMode.value != modeName) {
            _librarySortMode.value = modeName
            uiPrefs.edit().putString("library_sort_mode", modeName).apply()
        }
    }

    fun setLibrarySortDescending(descending: Boolean) {
        if (_librarySortDescending.value != descending) {
            _librarySortDescending.value = descending
            uiPrefs.edit().putBoolean("library_sort_descending", descending).apply()
        }
    }

    fun setLibrarySearchFilter(query: String) {
        if (_librarySearchFilter.value != query) {
            _librarySearchFilter.value = query
        }
    }

    fun setLibraryFolderFilter(folder: String?) {
        if (_libraryFolderFilter.value != folder) {
            _libraryFolderFilter.value = folder
        }
    }

    fun setLibraryQuickFilter(filterName: String) {
        if (_libraryQuickFilter.value != filterName) {
            _libraryQuickFilter.value = filterName
            uiPrefs.edit().putString("library_quick_filter", filterName).apply()
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    internal fun showToast(message: String, duration: Int = Toast.LENGTH_SHORT) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runCatching { Toast.makeText(getApplication(), message, duration).show() }
        } else {
            mainHandler.post {
                runCatching { Toast.makeText(getApplication(), message, duration).show() }
            }
        }
    }

    private val _isEnrichmentSheetVisible = MutableStateFlow(false)
    val isEnrichmentSheetVisible: StateFlow<Boolean> = _isEnrichmentSheetVisible.asStateFlow()

    private val _isSongRecognitionVisible = MutableStateFlow(false)
    val isSongRecognitionVisible: StateFlow<Boolean> = _isSongRecognitionVisible.asStateFlow()

    internal val _isFullPlayerVisible = MutableStateFlow(false)
    internal val _isLyricsVisible = MutableStateFlow(false)
    internal val _isTagInspectorVisible = MutableStateFlow(false)
    internal val _tagInspectorTrack = MutableStateFlow<DownloadedTrack?>(null)
    private val _isImmersiveVisualizerVisible = MutableStateFlow(false)
    private val _isVisualizerSelectorVisible = MutableStateFlow(false)

    // Player & Audio State
    internal val _playerState = MutableStateFlow(PlayerState())
    val playerState: StateFlow<PlayerState> = _playerState.asStateFlow()

    internal val _currentPositionSeconds = MutableStateFlow(0f)
    val currentPositionSeconds: StateFlow<Float> = _currentPositionSeconds.asStateFlow()

    internal val _dspState = MutableStateFlow(DspState())
    val dspState: StateFlow<DspState> = _dspState.asStateFlow()

    val obsidianDspState: StateFlow<ObsidianDspState> = ObsidianDspEngine.dspState

    internal val _previousTrack = MutableStateFlow<DownloadedTrack?>(null)
    val previousTrack: StateFlow<DownloadedTrack?> = _previousTrack.asStateFlow()

    internal val _nextTrack = MutableStateFlow<DownloadedTrack?>(null)
    val nextTrack: StateFlow<DownloadedTrack?> = _nextTrack.asStateFlow()

    val prefetchStatusFlow: StateFlow<Map<Long, com.anuj.obsidian.ui.player.PrefetchTrackState>> =
        playerManager.queuePrefetchManager.prefetchStatusFlow

    // Settings & Storage
    val settings: StateFlow<AppSettings> = repository.settings
    val dualDeckEngineTelemetry: StateFlow<com.anuj.obsidian.audio.dualdeck.ObsidianEngineTelemetry> =
        playerManager.dualDeckTelemetryFlow

    internal val _visualizerFadeOpacity = MutableStateFlow(repository.getVisualizerFadeOpacity())
    val visualizerFadeOpacity: StateFlow<Float> = _visualizerFadeOpacity.asStateFlow()

    internal val _visualizerFadeMode = MutableStateFlow(repository.getVisualizerFadeMode())
    val visualizerFadeMode: StateFlow<VisualizerFadeController.FadeMode> = _visualizerFadeMode.asStateFlow()

    internal val _storageStats = MutableStateFlow(StorageCleanupStats())
    val storageStats: StateFlow<StorageCleanupStats> = _storageStats.asStateFlow()

    // Library & Playlists
    val libraryExtractionStatus: StateFlow<com.anuj.obsidian.data.repository.LibraryExtractionStatus> =
        repository.libraryExtractionStatus

    internal val favoriteOverridesFlow = MutableStateFlow<FavoriteOverrideLookup>(FavoriteOverrideLookup { null })

    internal val rawTracks: StateFlow<List<DownloadedTrack>> = repository.allTracks
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val tracks: StateFlow<List<DownloadedTrack>> = combine(rawTracks, favoriteOverridesFlow) { list, lookup ->
        patchTracksFavorites(list, lookup)
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // Shared throttled stream for library aggregations: emits immediately on first load, then shares ONE coalescer across all collectors
    @OptIn(FlowPreview::class)
    internal val rawCoalescedTracksFlow: StateFlow<List<DownloadedTrack>> = rawTracks
        .sample(280L)
        .onStart { emit(rawTracks.value) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    internal val coalescedTracksFlow: StateFlow<List<DownloadedTrack>> = combine(rawCoalescedTracksFlow, favoriteOverridesFlow) { list, lookup ->
        patchTracksFavorites(list, lookup)
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val favoriteTracks: StateFlow<List<DownloadedTrack>> = repository.favoriteTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val playlists: StateFlow<List<Playlist>> = repository.allPlaylists
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val smartPlaylists: StateFlow<List<com.anuj.obsidian.data.model.SmartPlaylistEntity>> =
        ObsidianApplication.database.smartPlaylistDao().getAllSmartPlaylists()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val pendingScrobblesCount: StateFlow<Int> =
        ObsidianApplication.database.pendingScrobbleDao().observePendingCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    val abLoopStartMs: StateFlow<Long?> = playerManager.abLoopStartMsFlow
    val abLoopEndMs: StateFlow<Long?> = playerManager.abLoopEndMsFlow

    internal val _queueShuffleScrollRevision = MutableStateFlow(0)
    val queueShuffleScrollRevision: StateFlow<Int> = _queueShuffleScrollRevision.asStateFlow()

    internal val _onlineDailyMixFallback = MutableStateFlow<List<DownloadedTrack>>(emptyList())
    internal val _recentOnlinePlayedTracks = MutableStateFlow<List<DownloadedTrack>>(emptyList())

    internal val currentTrackFlow: StateFlow<DownloadedTrack?> = _playerState
        .map { it.currentTrack }
        .distinctUntilChanged { a, b -> a?.id == b?.id && a?.localFilePath == b?.localFilePath }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    internal val discoveryCandidatePoolManager by lazy {
        com.anuj.obsidian.data.repository.discovery.DiscoveryCandidatePoolManager(
            prefsProvider = { uiPrefs },
            onCandidatesResolved = { items -> searchCoordinator.registerPlayableStreams(items) }
        )
    }

    private val derivedLibraryState by lazy { buildDerivedLibraryState() }

    val visibleLibraryTracks: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.visibleLibraryTracks
    val libraryAlbums: StateFlow<List<AlbumInfo>> get() = derivedLibraryState.libraryAlbums
    val libraryArtists: StateFlow<List<ArtistInfo>> get() = derivedLibraryState.libraryArtists
    val libraryGenres: StateFlow<List<GenreInfo>> get() = derivedLibraryState.libraryGenres
    val detectedLibraryFolders: StateFlow<List<Pair<String, Int>>> get() = derivedLibraryState.detectedLibraryFolders
    internal val detectedLibraryFolderDetails: StateFlow<List<ViewModelLibraryFlows.DetectedFolderEntry>>
        get() = derivedLibraryState.detectedLibraryFolderDetails
    val filteredLibraryTracks: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.filteredLibraryTracks
    val dailyMixSmartPlaylist: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.dailyMixSmartPlaylist
    val onRepeatSmartPlaylist: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.onRepeatSmartPlaylist
    val forgottenFavoritesSmartPlaylist: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.forgottenFavoritesSmartPlaylist
    val recentlyPlayedPersistent: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.recentlyPlayedPersistent
    val personalizedDiscoveryBundle: StateFlow<com.anuj.obsidian.data.repository.discovery.PersonalizedDiscoveryBundle>
        get() = derivedLibraryState.personalizedDiscoveryBundle
    val recommendedForYou: StateFlow<List<DownloadedTrack>> get() = derivedLibraryState.recommendedForYou
    val recommendationSubtitle: StateFlow<String> get() = derivedLibraryState.recommendationSubtitle
    internal val downloadedTrackLookup: StateFlow<Map<String, DownloadedTrack>> get() = derivedLibraryState.downloadedTrackLookup
    internal val downloadedTrackIndex: StateFlow<com.anuj.obsidian.util.DownloadedTrackIndex> get() = derivedLibraryState.downloadedTrackIndex

    companion object {
        private val AUTOPLAY_MODE_BY_NAME: Map<String, AutoplayMode> =
            AutoplayMode.entries.associateBy { it.name }
    }

    fun playRecommendedMix(startTrack: DownloadedTrack? = null) =
        playbackActionsCoordinator.playRecommendedMix(startTrack)

    fun playTrackRadio(seedTrack: DownloadedTrack) =
        playbackActionsCoordinator.playTrackRadio(seedTrack)

    fun playDailyMix(
        mix: com.anuj.obsidian.data.repository.discovery.DailyMixCollection,
        startIndex: Int = 0
    ) =
        playbackActionsCoordinator.playDailyMix(mix, startIndex)

    fun playBecauseShelf(
        shelf: com.anuj.obsidian.data.repository.discovery.BecauseYouListenShelf,
        startTrack: DownloadedTrack? = null
    ) = playbackActionsCoordinator.playBecauseShelf(shelf, startTrack)

    fun markTrackNotInterested(track: DownloadedTrack, suppressArtist: Boolean = false) {
        repository.personalizationFeedbackStore.markTrackNotInterested(track, suppressArtist)
        val label = if (suppressArtist && track.artist.isNotBlank()) {
            "Showing fewer tracks like ${track.artist}"
        } else {
            "Got it — we'll tune recommendations accordingly"
        }
        showToast(label, Toast.LENGTH_SHORT)
    }

    fun resetPersonalization() {
        repository.resetPersonalization()
        discoveryCandidatePoolManager.clearCache()
        showToast("Personalisation reset (library & history kept)", Toast.LENGTH_SHORT)
    }

    internal suspend fun refreshPersonalizedDiscoveryPool(forceRefresh: Boolean = false) {
        if (settings.value.offlineMode) return
        val history = runCatching { repository.getPlayedHistorySnapshot(150) }.getOrDefault(emptyList())
        val libTracks = tracks.value
        val profile = com.anuj.obsidian.data.repository.RecommendationEngine.buildTasteProfile(
            history = history,
            favoriteTracks = libTracks.filter { it.isFavorite },
            searchQueries = searchHistory.value.take(20).map { it.query },
            feedback = repository.personalizationFeedbackStore.getSnapshot()
        )
        discoveryCandidatePoolManager.refreshCandidatePool(
            profile = profile,
            libraryTracks = libTracks,
            chartFallbackTracks = _onlineDailyMixFallback.value,
            offlineMode = settings.value.offlineMode,
            forceRefresh = forceRefresh
        )
    }

    val analyticsSummary: StateFlow<AnalyticsSummary> = repository.analyticsSummary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AnalyticsSummary())

    // Search & Discovery
    internal val _urlOrSearchQuery = MutableStateFlow("")
    val urlOrSearchQuery: StateFlow<String> = _urlOrSearchQuery.asStateFlow()

    internal val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    internal val _searchResults = MutableStateFlow<List<SearchResultItem>>(emptyList())
    val searchResults: StateFlow<List<SearchResultItem>> = _searchResults.asStateFlow()

    val searchHistory: StateFlow<List<SearchHistoryItem>> = repository.searchHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    internal val _trendingCharts = MutableStateFlow(
        com.anuj.obsidian.ui.viewmodel.ViewModelDerivedLibraryState.defaultTrendingCharts()
    )
    val trendingCharts: StateFlow<List<TrendingChart>> = _trendingCharts.asStateFlow()

    /** Last successful refresh timestamp per chart id / discovery section, for "Updated X ago" UI. */
    val chartLastUpdatedAt: StateFlow<Map<String, Long>>
        get() = homeDiscoveryCoordinator.lastUpdatedAt

    internal val _selectedChartId = MutableStateFlow("india_top_50")
    val selectedChartId: StateFlow<String> = _selectedChartId.asStateFlow()

    internal val _isChartsLoading = MutableStateFlow(false)
    val isChartsLoading: StateFlow<Boolean> = _isChartsLoading.asStateFlow()

    internal val _isRefreshingHome = MutableStateFlow(false)
    val isRefreshingHome: StateFlow<Boolean> = _isRefreshingHome.asStateFlow()

    internal val _trendingInIndia = MutableStateFlow<List<SearchResultItem>>(emptyList())
    val trendingInIndia: StateFlow<List<SearchResultItem>> = _trendingInIndia.asStateFlow()

    internal val _featuredThisWeek = MutableStateFlow<List<SearchResultItem>>(emptyList())
    val featuredThisWeek: StateFlow<List<SearchResultItem>> = _featuredThisWeek.asStateFlow()

    internal val _onlineSearchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val onlineSearchSuggestions: StateFlow<List<String>> = _onlineSearchSuggestions.asStateFlow()

    // Global Search (delegated to ViewModelGlobalSearchCoordinator)
    private val globalSearchCoordinator by lazy { buildGlobalSearchCoordinator() }
    val globalSearchQuery: StateFlow<String> get() = globalSearchCoordinator.globalSearchQuery
    val globalSearchFilter: StateFlow<GlobalSearchFilter> get() = globalSearchCoordinator.globalSearchFilter
    val globalSearchResults: StateFlow<GlobalSearchResultsState> get() = globalSearchCoordinator.globalSearchResults

    // Downloads
    val downloadTasks: StateFlow<List<DownloadTask>> = repository.downloadTasks
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val activeTasks: StateFlow<List<DownloadTask>> = repository.activeTasks
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // Extensions & Registry
    val allExtensions: StateFlow<List<ExtensionItem>> = repository.extensions
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val installedExtensions: StateFlow<List<ExtensionItem>> = allExtensions

    internal val _isUpdatingExtensions = MutableStateFlow(false)
    val isUpdatingExtensions: StateFlow<Boolean> = _isUpdatingExtensions.asStateFlow()

    internal val _registryEntries = MutableStateFlow<List<ExtensionRegistryEntry>>(emptyList())
    val registryEntries: StateFlow<List<ExtensionRegistryEntry>> = _registryEntries.asStateFlow()

    internal val _isSyncingRegistry = MutableStateFlow(false)
    val isSyncingRegistry: StateFlow<Boolean> = _isSyncingRegistry.asStateFlow()

    internal val _registrySyncError = MutableStateFlow<String?>(null)
    val registrySyncError: StateFlow<String?> = _registrySyncError.asStateFlow()

    internal val _playbackErrorMessage = MutableStateFlow<String?>(null)
    val playbackErrorMessage: StateFlow<String?> = _playbackErrorMessage.asStateFlow()

    internal val _customRepos = MutableStateFlow<Set<String>>(
        setOf("https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/registry.json")
    )
    val customRepos: StateFlow<Set<String>> = _customRepos.asStateFlow()

    // Queue & Lyrics
    internal val _playbackSequence = MutableStateFlow<List<DownloadedTrack>>(emptyList())
    val playbackSequence: StateFlow<List<DownloadedTrack>> = _playbackSequence.asStateFlow()

    internal val _isFetchingLyrics = MutableStateFlow(false)
    val isFetchingLyrics: StateFlow<Boolean> = _isFetchingLyrics.asStateFlow()
    val isLyricsLoading: StateFlow<Boolean> = _isFetchingLyrics.asStateFlow()

    internal val _currentTrackLyrics = MutableStateFlow("")
    val currentTrackLyrics: StateFlow<String> = _currentTrackLyrics.asStateFlow()

    internal val _lyricsStatusHint = MutableStateFlow<String?>(null)
    val lyricsStatusHint: StateFlow<String?> = _lyricsStatusHint.asStateFlow()

    /** All verified lyrics results (winner first) for the current track's language picker. */
    internal val _lyricsAlternatives = MutableStateFlow<List<LyricsLanguageOption>>(emptyList())
    val lyricsAlternatives: StateFlow<List<LyricsLanguageOption>> = _lyricsAlternatives.asStateFlow()

    internal val _selectedLyricsAlternativeIndex = MutableStateFlow(0)
    val selectedLyricsAlternativeIndex: StateFlow<Int> = _selectedLyricsAlternativeIndex.asStateFlow()

    // Sleep Timer
    internal val _sleepTimerMinutes = MutableStateFlow(0)
    val sleepTimerMinutes: StateFlow<Int> = _sleepTimerMinutes.asStateFlow()

    // Modular Feature Coordinators (builders extracted to ViewModelCoordinatorBuilders.kt)
    internal val directoryBrowserCoordinator by lazy { buildDirectoryBrowserCoordinator() }
    internal val extensionRegistryCoordinator by lazy { buildExtensionRegistryCoordinator() }
    internal val settingsDspCoordinator by lazy { buildSettingsDspCoordinator() }
    internal val playlistBookmarkStorageCoordinator by lazy { buildPlaylistBookmarkStorageCoordinator() }
    internal val homeDiscoveryCoordinator by lazy { buildHomeDiscoveryCoordinator() }
    internal val searchCoordinator by lazy { buildSearchCoordinator() }
    internal val queueCoordinator by lazy { buildQueueCoordinator() }
    internal val stateSyncHelper by lazy { buildStateSyncHelper() }
    internal val playbackActionsCoordinator by lazy { buildPlaybackActionsCoordinator() }
    internal val libraryPlaylistCoordinator by lazy { buildLibraryPlaylistCoordinator() }
    internal val settingsPersistenceCoordinator by lazy { buildSettingsPersistenceCoordinator() }

    // Crash Logs
    val crashLogs: StateFlow<List<CrashLogEntry>> = ObsidianCrashLogger.logs
    val recurringCrashGroups: StateFlow<List<RecurringCrashGroup>> = ObsidianCrashLogger.recurringGroups

    init {
        stateSyncHelper.attachAndObserve(AUTOPLAY_MODE_BY_NAME)
        // DSP state unification: restore persisted settings-side state into both the
        // settings flow and the engine, then mirror engine-side changes (DSP sheet,
        // parametric edits, device profiles) back into the settings flow forever.
        settingsDspCoordinator.loadPersistedDspState()
        safeViewModelScope.launch {
            com.anuj.obsidian.ui.dsp.ObsidianDspEngine.dspState.collect { engineState ->
                settingsDspCoordinator.syncDspStateFromEngine(engineState)
            }
        }
        safeViewModelScope.launch(Dispatchers.IO) {
            discoveryCandidatePoolManager.hydrateFromCache()
        }
        // Start collecting enabled state immediately so presence stays accurate when toggled.
        discordRichPresenceManager
        safeViewModelScope.launch {
            combine(_playerState, _currentPositionSeconds, _currentTrackLyrics) { state, pos, lyrics ->
                val positionMs = (pos.coerceAtLeast(0f) * 1000f).toLong()
                // Gate: resolving on every 250ms tick while Discord presence is off is
                // pure waste (parse-cache lookups + sanitize for a discarded result).
                val lyricSnapshot = if (discordRichPresenceManager.isActiveForLyrics) {
                    resolveDiscordLyricSnapshot(
                        lyrics.ifBlank { state.currentTrack?.lyrics.orEmpty() },
                        positionMs
                    )
                } else {
                    DiscordLyricSnapshot()
                }
                listOf(
                    state.currentTrack?.id,
                    state.currentTrack?.localFilePath,
                    state.currentTrack?.title,
                    state.currentTrack?.artist,
                    state.currentTrack?.album,
                    state.currentTrack?.albumArtUrl,
                    state.isPlaying,
                    state.durationSeconds,
                    (pos.coerceAtLeast(0f) / 5f).toInt(),
                    lyricSnapshot.currentLyric,
                    lyricSnapshot.nextLyric
                )
            }
                .distinctUntilChanged()
                .collect { tick ->
                    discordRichPresenceManager.refreshWithLyricSnapshot(
                        DiscordLyricSnapshot(
                            currentLyric = (tick.getOrNull(9) as? String).orEmpty(),
                            nextLyric = (tick.getOrNull(10) as? String).orEmpty()
                        )
                    )
                }
        }
    }

    override fun onCleared() {
        super.onCleared()
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.pauseAllDecks()
        com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer.stopListening()
        discordRichPresenceManager.shutdown()
    }

    fun syncPlayerState(): Unit = stateSyncHelper.syncPlayerState()

    // Navigation & Sheets
    fun selectTab(tab: AppTab) { _currentTab.value = tab }
    fun setTab(tab: AppTab) { _currentTab.value = tab }

    fun showFullPlayer(visible: Boolean) {
        _isFullPlayerVisible.value = visible
        _playerState.update { it.copy(isFullPlayerVisible = visible) }
    }

    fun showLyrics(visible: Boolean) {
        _isLyricsVisible.value = visible
        _playerState.update { it.copy(isLyricsVisible = visible) }
        if (visible) {
            _playerState.value.currentTrack?.let { loadLyricsForTrack(it) }
        }
    }

    fun toggleLyricsSheet(visible: Boolean? = null) = showLyrics(visible ?: !_isLyricsVisible.value)

    fun openTagInspector(track: DownloadedTrack? = null) {
        val target = track ?: _playerState.value.currentTrack
        _tagInspectorTrack.value = target
        _isTagInspectorVisible.value = true
        _playerState.update { it.copy(isTagInspectorVisible = true, tagInspectorTrack = target) }
    }

    fun closeTagInspector() {
        _isTagInspectorVisible.value = false
        _playerState.update { it.copy(isTagInspectorVisible = false) }
    }

    fun showImmersiveVisualizer(visible: Boolean) {
        _isImmersiveVisualizerVisible.value = visible
        _playerState.update { it.copy(isImmersiveVisualizerVisible = visible) }
    }

    fun showVisualizerSelector(visible: Boolean) {
        _isVisualizerSelectorVisible.value = visible
        _playerState.update { it.copy(isVisualizerSelectorVisible = visible) }
    }

    fun selectVisualizerPreset(preset: com.anuj.obsidian.ui.visualizer.VisualizerPreset) {
        val currentAlpha = settings.value.visualizerAlpha
        val nextAlpha = if (currentAlpha <= 0.02f) 0.85f else currentAlpha
        saveVisualizerSettings(preset.id, bgEnabled = true, alpha = nextAlpha)
    }

    fun showEnrichmentSheet(visible: Boolean) { _isEnrichmentSheetVisible.value = visible }
    fun openEnrichmentSheet() { _isEnrichmentSheetVisible.value = true }
    fun closeEnrichmentSheet() { _isEnrichmentSheetVisible.value = false }
    fun showSongRecognition(visible: Boolean) { _isSongRecognitionVisible.value = visible }
    fun openSongRecognition() { _isSongRecognitionVisible.value = true }
    fun closeSongRecognition() { _isSongRecognitionVisible.value = false }
    fun recordUserActivity() {}

    fun checkAndAutoLinkDefaultFolder(context: Context = getApplication()) =
        libraryPlaylistCoordinator.checkAndAutoLinkDefaultFolder(context)
    fun persistPlaybackContext(immediate: Boolean = false) =
        stateSyncHelper.persistPlaybackContext(immediate)
    fun dismissCoachMark(id: String) = settingsPersistenceCoordinator.dismissCoachMark(id)
    fun completeOnboarding(defaultTab: String = "SONGS") = settingsPersistenceCoordinator.completeOnboarding(defaultTab)

    // Search & Discovery
    fun onQueryChanged(query: String) = searchCoordinator.onQueryChanged(query)
    fun onQueryChange(query: String) = onQueryChanged(query)
    fun clearSearch() = searchCoordinator.clearSearch()
    fun setGlobalSearchQuery(query: String) = globalSearchCoordinator.setGlobalSearchQuery(query)
    fun setGlobalSearchFilter(filter: GlobalSearchFilter) = globalSearchCoordinator.setGlobalSearchFilter(filter)
    fun setGlobalSearchFilter(filter: String) = globalSearchCoordinator.setGlobalSearchFilter(filter)

    fun performSearchOrExtract(saveHistory: Boolean = true) = searchCoordinator.performSearchOrExtract(saveHistory)
    fun executeSearch() = performSearchOrExtract(saveHistory = true)

    fun applyHistoryQuery(query: String) {
        _urlOrSearchQuery.value = query
        performSearchOrExtract(saveHistory = true)
    }

    fun removeSearchHistory(query: String) { safeViewModelScope.launch { repository.removeSearchHistory(query) } }
    fun deleteSearchHistoryItem(query: String) = removeSearchHistory(query)
    fun clearSearchHistory() { safeViewModelScope.launch { repository.clearSearchHistory() } }
    fun clearAllSearchHistory() = clearSearchHistory()
    fun selectChart(chartId: String) = searchCoordinator.selectChart(chartId)
    fun refreshHomeDiscovery(forceRefresh: Boolean = false) =
        homeDiscoveryCoordinator.refreshHomeDiscovery(forceRefresh = forceRefresh)
    fun refreshHomeData() = refreshHomeDiscovery(forceRefresh = true)
    fun findDownloadedTrack(item: SearchResultItem): DownloadedTrack? =
        derivedLibraryState.findDownloadedTrack(item, tracks.value)

    // Playback & Streaming (strictly gated on playable streamUrl or local file)
    fun playSearchResult(item: SearchResultItem, openFullPlayer: Boolean = false) =
        searchCoordinator.playSearchResult(item, openFullPlayer)

    private var lastRandomOnlineKey: String = ""

    /** Full random playstyle: plays one random latest/trending track from the
     * online feeds (Featured + Trending + fresh unified search incl. YouTube),
     * falling back to the discovery candidate pool. Never repeats the last pick. */
    // Broad random-query pool: each tap searches a different corner of the
    // internet (catalog + YouTube unified), like YT Music shuffle stations.
    private val randomQueryPool = listOf(
        "trending songs", "latest songs", "new release songs", "bollywood hits",
        "old hindi songs", "punjabi hits", "romantic songs", "party songs",
        "lofi beats", "pop hits 2026", "english songs", "rock classics",
        "90s hits", "2000s hits", "indie pop songs", "edm hits", "jazz vibes",
        "chill songs", "sufi songs", "best songs ever", "hollywood songs", "workout songs"
    )

    fun playRandomOnlineSong(onComplete: () -> Unit = {}) {
        safeViewModelScope.launch {
            try {
                if (settings.value.offlineMode) {
                    showToast("Offline mode is on — random online play unavailable")
                    return@launch
                }
                val query = randomQueryPool.random()
                val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val seen = LinkedHashSet<String>()
                    val out = ArrayList<com.anuj.obsidian.data.model.SearchResultItem>()
                    fun addAll(items: List<com.anuj.obsidian.data.model.SearchResultItem>) {
                        for (item in items) {
                            if (item.title.isBlank()) continue
                            if (seen.add("${item.provider}|${item.id}")) out.add(item)
                        }
                    }
                    val unified = kotlinx.coroutines.withTimeoutOrNull(9_000L) {
                        com.anuj.obsidian.util.runCatchingCancellable {
                            MusicApiService.searchUnifiedTracks(query)
                        }.getOrDefault(emptyList())
                    }.orEmpty()
                    addAll(unified)
                    if (out.size < 3) {
                        val catalog = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                            com.anuj.obsidian.util.runCatchingCancellable {
                                MusicApiService.searchTracks(query)
                            }.getOrDefault(emptyList())
                        }.orEmpty()
                        addAll(catalog)
                    }
                    out
                }
                if (fetched.isNotEmpty()) {
                    // YouTube-style shuffle: shuffled queue, next/prev keep rolling
                    // random tracks from this fetch; last pick excluded up front.
                    val withoutLast = if (fetched.size > 1) {
                        fetched.filterNot { "${it.provider}|${it.id}" == lastRandomOnlineKey }
                            .ifEmpty { fetched }
                    } else {
                        fetched
                    }
                    val shuffled = withoutLast.shuffled()
                    lastRandomOnlineKey = "${shuffled.first().provider}|${shuffled.first().id}"
                    playWholePlaylist(shuffled, shuffle = false)
                } else {
                    // Fallbacks: cached chart feeds, then discovery pool, then toast.
                    val seen = LinkedHashSet<String>()
                    val fallbackCandidates = ArrayList<com.anuj.obsidian.data.model.SearchResultItem>()
                    for (item in featuredThisWeek.value + trendingInIndia.value) {
                        if (item.title.isBlank()) continue
                        if (seen.add("${item.provider}|${item.id}")) fallbackCandidates.add(item)
                    }
                    val pick = if (fallbackCandidates.size > 1) {
                        fallbackCandidates.filterNot { "${it.provider}|${it.id}" == lastRandomOnlineKey }
                            .ifEmpty { fallbackCandidates }.random()
                    } else {
                        fallbackCandidates.firstOrNull()
                    }
                    if (pick != null) {
                        lastRandomOnlineKey = "${pick.provider}|${pick.id}"
                        playSearchResult(pick, openFullPlayer = true)
                    } else {
                        val poolPick = discoveryCandidatePoolManager.candidates.value.randomOrNull()
                        if (poolPick != null) {
                            playTrackFromList(poolPick, listOf(poolPick))
                        } else {
                            showToast("Couldn't find a random song — check connection")
                        }
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (t is VirtualMachineError || t is LinkageError) throw t
                showToast("Couldn't find a random song — check connection")
            } finally {
                onComplete()
            }
        }
    }

    fun addSearchResultToQueue(item: SearchResultItem) = searchCoordinator.addSearchResultToQueue(item)
    fun queueAlbum(items: List<SearchResultItem>) = searchCoordinator.queueAlbum(items)
    fun playWholePlaylist(items: List<SearchResultItem>, shuffle: Boolean = false) =
        searchCoordinator.playWholePlaylist(items, shuffle)
    fun importAndPlayPlaylistUrl(url: String, shuffle: Boolean = false) =
        searchCoordinator.importAndPlayPlaylistUrl(url, shuffle)
    fun startArtistRadio(artistName: String, seedTitle: String = "") =
        searchCoordinator.startArtistRadio(artistName, seedTitle)
    fun downloadSingle(item: SearchResultItem, autoPlay: Boolean = true) =
        libraryPlaylistCoordinator.downloadSingle(item, autoPlay = autoPlay)
    fun triggerDownload(item: SearchResultItem) = downloadSingle(item)
    fun downloadTrendingChart(chart: TrendingChart) = libraryPlaylistCoordinator.downloadTrendingChart(chart)
    fun cancelDownload(taskId: Long) = libraryPlaylistCoordinator.cancelDownload(taskId)
    fun cancelOrDeleteDownload(task: DownloadTask) = cancelDownload(task.taskId)
    fun retryTagging(taskId: Long) = libraryPlaylistCoordinator.retryTagging(taskId)
    fun retryDownload(taskId: Long) = libraryPlaylistCoordinator.retryDownload(taskId)
    fun retryAllFailedDownloads() = libraryPlaylistCoordinator.retryAllFailedDownloads()
    fun clearCompletedDownloads() = libraryPlaylistCoordinator.clearCompletedDownloads()
    fun playTrack(track: DownloadedTrack, queue: List<DownloadedTrack>? = null): Unit =
        playbackActionsCoordinator.playTrack(track, queue)

    fun playTrackFromList(
        track: DownloadedTrack?,
        list: List<DownloadedTrack>,
        forceShuffle: Boolean = false,
        sourceType: PlaybackSourceType = PlaybackSourceType.ALL_SONGS,
        sourceId: String = "",
        sourceTitle: String = ""
    ) = playbackActionsCoordinator.playTrackFromList(track, list, forceShuffle, sourceType, sourceId, sourceTitle)

    fun playFolder(folderPath: String, shuffle: Boolean = false) =
        playbackActionsCoordinator.playFolder(folderPath, shuffle)

    /** Plays picked SAF audio files directly, without importing them into the library. */
    fun playPickedAudioFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        safeViewModelScope.launch {
            val tracks = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> buildPickedAudioTrack(uri) }
            }
            if (tracks.isEmpty()) {
                Toast.makeText(getApplication(), "No playable audio files selected", Toast.LENGTH_SHORT).show()
                return@launch
            }
            playbackActionsCoordinator.playTrackFromList(
                track = tracks.first(),
                list = tracks,
                sourceType = PlaybackSourceType.FOLDER,
                sourceId = "picked_files",
                sourceTitle = "Selected Files"
            )
        }
    }

    private fun buildPickedAudioTrack(uri: Uri): DownloadedTrack? {
        val appContext = getApplication<Application>()
        val displayName = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment ?: "Picked audio" }
        val extracted = runCatching {
            AudioMetadataExtractor.extract(appContext, uri, fallbackName = displayName)
        }.getOrNull() ?: return null
        return DownloadedTrack(
            id = -(kotlin.math.abs(uri.toString().hashCode().toLong()) + 1L),
            title = extracted.title,
            artist = extracted.artist,
            album = extracted.album,
            durationSeconds = extracted.durationSeconds,
            format = extracted.format.ifBlank { displayName.substringAfterLast(".", "AUDIO").uppercase() },
            bitDepth = extracted.bitDepth,
            sampleRate = extracted.sampleRate,
            bitrateKbps = extracted.bitrateKbps,
            albumArtUrl = extracted.albumArtPath,
            localFilePath = uri.toString(),
            lyrics = extracted.lyrics,
            releaseDate = extracted.year,
            genre = extracted.genre.ifBlank { "Local File" },
            trackNumber = extracted.trackNumber,
            providerSource = "Direct Local Playback"
        )
    }

    fun togglePlayPause() {
        playerManager.togglePlayPause()
        syncPlayerState()
    }

    fun stopPlayback() {
        // A manual stop must also cancel a pending sleep timer, or the end-of-track
        // timer would pause the next track the user plays.
        settingsDspCoordinator.cancelSleepTimer()
        playerManager.stopPlayback()
        syncPlayerState()
    }

    fun playNext(forceLoop: Boolean = false) {
        playerManager.skipToNext()
        syncPlayerState()
    }

    fun nextTrack() = playNext()

    fun playPrevious(forceSkip: Boolean = false) {
        playerManager.skipToPrevious(forceSkip)
        syncPlayerState()
    }

    fun previousTrack() = playPrevious(false)

    fun skipToNextCategory() {
        playerManager.skipToNextCategory()
        syncPlayerState()
    }

    fun skipToPreviousCategory() {
        playerManager.skipToPreviousCategory()
        syncPlayerState()
    }

    fun seekTo(seconds: Float, isScrubbing: Boolean = false) {
        val safeSeconds = if (seconds.isFinite() && seconds >= 0f) seconds else 0f
        playerManager.seekTo(safeSeconds, isScrubbing)
        _currentPositionSeconds.value = safeSeconds
    }

    fun toggleShuffle() = playbackActionsCoordinator.toggleShuffle()
    fun cycleAdvancedShuffleMode() = playbackActionsCoordinator.cycleAdvancedShuffleMode()
    fun cycleAutoplayMode() = playbackActionsCoordinator.cycleAutoplayMode()
    fun setAutoplayMode(mode: AutoplayMode) = playbackActionsCoordinator.setAutoplayMode(mode)
    fun setSpeed(speed: Float) = playbackActionsCoordinator.setSpeed(speed)
    fun setPlaybackSpeed(speed: Float) = setSpeed(speed)
    fun setPitch(pitch: Float) = playbackActionsCoordinator.setPitch(pitch)
    fun setSpeedAndPitch(speed: Float, pitch: Float) =
        playbackActionsCoordinator.setSpeedAndPitch(speed, pitch)

    // Queue Management
    fun addToQueue(track: DownloadedTrack) {
        queueController.addToQueueEnd(track)
        syncPlayerState()
    }

    fun playNextInQueue(track: DownloadedTrack) {
        queueController.playNext(track)
        syncPlayerState()
    }

    fun playNext(track: DownloadedTrack) = playNextInQueue(track)

    fun addTracksToNextQueue(tracksToAdd: List<DownloadedTrack>) {
        queueController.playNextBatch(tracksToAdd)
        syncPlayerState()
    }

    fun addTracksToQueue(tracksToAdd: List<DownloadedTrack>, playNext: Boolean = false) {
        if (playNext) {
            addTracksToNextQueue(tracksToAdd)
        } else {
            queueController.addToQueueEndBatch(tracksToAdd)
            syncPlayerState()
        }
    }

    fun dismissQueueUndo() = queueCoordinator.dismissQueueUndo()
    fun undoLastQueueAction(): Boolean = queueCoordinator.undoLastQueueAction()
    fun removeFromQueue(index: Int) = queueCoordinator.removeFromQueue(index)
    fun removeTrackFromQueueAtIndex(index: Int) = removeFromQueue(index)
    fun removeQueueEntriesByIds(entryIds: Set<String>): Int = queueCoordinator.removeQueueEntriesByIds(entryIds)

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        stateSyncHelper.invalidateUpcomingCache()
        queueController.reorderExplicitQueue(fromIndex, toIndex)
        syncPlayerState()
    }

    fun moveQueueTrack(fromIndex: Int, toIndex: Int) = moveQueueItem(fromIndex, toIndex)

    fun reorderUpcomingTrack(fromIndex: Int, toIndex: Int) {
        stateSyncHelper.invalidateUpcomingCache()
        playerManager.reorderUpcomingTrack(fromIndex, toIndex)
        syncPlayerState()
    }

    fun commitExplicitQueueOrder(entries: List<QueueEntry>) = queueCoordinator.commitExplicitQueueOrder(entries)
    fun commitUpcomingOrder(entries: List<QueueEntry>) = queueCoordinator.commitUpcomingOrder(entries)
    fun reverseQueueOrder(): Boolean = queueCoordinator.reverseQueueOrder()
    fun clearQueue() = queueCoordinator.clearQueue()
    fun clearUpcomingTracks() = queueCoordinator.clearUpcomingTracks()
    fun clearAllQueueAndUpcoming() = queueCoordinator.clearAllQueueAndUpcoming()
    fun clearPlaybackQueueCompletely() {
        queueCoordinator.clearPlaybackQueueCompletely()
        stateSyncHelper.clearPlayerState()
        showFullPlayer(false)
        repository.clearPlaybackSessionSnapshot()
        stateSyncHelper.invalidateUpcomingCache()
        val appContext = getApplication<Application>().applicationContext
        ObsidianWidgetProvider.resetWidgetsToIdle(appContext)
        ObsidianPlaybackTileService.requestTileUpdate(appContext)
        ObsidianPlaybackService.instance?.safeStopPlayback()
    }
    fun shuffleExplicitQueue() = queueCoordinator.shuffleExplicitQueue()
    fun reshuffle() = queueCoordinator.reshuffle()
    fun removeDuplicateQueueTracks(): Int = queueCoordinator.removeDuplicateQueueTracks()
    fun saveCurrentQueueAsPlaylist(name: String, includeUpcoming: Boolean = true) =
        playlistBookmarkStorageCoordinator.saveCurrentQueueAsPlaylist(name, includeUpcoming)
    fun playQueueIndex(index: Int) = playbackActionsCoordinator.playQueueIndex(index)
    fun jumpToQueueIndex(index: Int) = playQueueIndex(index)

    fun playUpcomingTrack(track: DownloadedTrack) {
        playerManager.playUpcomingTrack(track)
        syncPlayerState()
    }

    // Favorites, Tracks & Playlists
    fun toggleFavorite(track: DownloadedTrack) = queueCoordinator.toggleFavorite(track)
    fun setFavoriteBatch(tracksToUpdate: List<DownloadedTrack>, isFavorite: Boolean = true) =
        queueCoordinator.setFavoriteBatch(tracksToUpdate, isFavorite)
    fun deleteTrack(track: DownloadedTrack) { safeViewModelScope.launch { repository.deleteTrackFromStorage(track) } }
    fun batchHealTracksFromDoctor(healedTracks: List<DownloadedTrack>, fetchMissingLyrics: Boolean = true) =
        libraryPlaylistCoordinator.batchHealTracksFromDoctor(healedTracks, fetchMissingLyrics)
    fun executeDuplicatePurgePlan(plan: com.anuj.obsidian.data.repository.DuplicatePurgePlan) =
        libraryPlaylistCoordinator.executeDuplicatePurgePlan(plan)
    fun removeTracksFromLibrary(
        tracksToRemove: List<DownloadedTrack>,
        onComplete: (Int) -> Unit = {}
    ) = libraryPlaylistCoordinator.removeTracksFromLibrary(tracksToRemove, onComplete)

    fun saveTags(
        trackId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        trackNum: Int = 1,
        lyrics: String = ""
    ) = libraryPlaylistCoordinator.saveTags(trackId, title, artist, album, genre, year, trackNum, lyrics)

    fun updateTrackMetadata(
        track: DownloadedTrack,
        title: String,
        artist: String,
        album: String,
        genre: String = track.genre,
        releaseYear: String = track.releaseDate,
        onComplete: (Boolean) -> Unit = {}
    ) = libraryPlaylistCoordinator.updateTrackMetadata(track, title, artist, album, genre, releaseYear, onComplete)

    fun createPlaylist(name: String, description: String = "") =
        libraryPlaylistCoordinator.createPlaylist(name, description)
    fun deletePlaylist(playlist: Playlist) = libraryPlaylistCoordinator.deletePlaylist(playlist)
    fun addTrackToPlaylist(playlistId: Long, trackId: Long) =
        libraryPlaylistCoordinator.addTrackToPlaylist(playlistId, trackId)
    fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) =
        libraryPlaylistCoordinator.addTracksToPlaylist(playlistId, trackIds)
    fun createPlaylistAndAddTrack(name: String, track: DownloadedTrack) =
        createPlaylistAndAddTracks(name, listOf(track))
    fun createPlaylistAndAddTracks(name: String, tracksToAdd: List<DownloadedTrack>) =
        libraryPlaylistCoordinator.createPlaylistAndAddTracks(name, tracksToAdd)
    fun addOnlineTrackToPlaylist(playlistId: Long, track: PlaylistOnlineTrack) =
        libraryPlaylistCoordinator.addOnlineTrackToPlaylist(playlistId, track)
    fun createPlaylistAndAddOnlineTracks(name: String, tracks: List<PlaylistOnlineTrack>) =
        libraryPlaylistCoordinator.createPlaylistAndAddOnlineTracks(name, tracks)
    fun getPlaylistOnlineTracksFlow(playlistId: Long): Flow<List<PlaylistOnlineTrack>> =
        libraryPlaylistCoordinator.getPlaylistOnlineTracksFlow(playlistId)
    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) =
        libraryPlaylistCoordinator.removeTrackFromPlaylist(playlistId, trackId)
    fun reorderPlaylistTrack(playlistId: Long, fromIndex: Int, toIndex: Int) =
        libraryPlaylistCoordinator.reorderPlaylistTrack(playlistId, fromIndex, toIndex)
    fun getPlaylistTracksFlow(playlistId: Long): Flow<List<DownloadedTrack>> =
        libraryPlaylistCoordinator.getPlaylistTracksFlow(playlistId)
    fun getPlaylistAllTracksFlow(playlistId: Long): Flow<List<DownloadedTrack>> =
        libraryPlaylistCoordinator.getPlaylistAllTracksFlow(playlistId)
    fun playPlaylist(playlistId: Long, forceShuffle: Boolean = false, startTrack: DownloadedTrack? = null) =
        libraryPlaylistCoordinator.playPlaylist(playlistId, forceShuffle, startTrack)

    // Lyrics
    internal fun loadLyricsForTrack(track: DownloadedTrack, forceRefresh: Boolean = false) =
        stateSyncHelper.loadLyricsForTrack(track, forceRefresh)

    fun fetchLyricsForCurrentTrack(forceRefresh: Boolean = true) {
        val current = _playerState.value.currentTrack ?: return
        loadLyricsForTrack(current, forceRefresh)
    }

    fun searchCustomLyricsForCurrentTrack(customTitle: String, customArtist: String) {
        val current = _playerState.value.currentTrack ?: return
        val tempTrack = current.copy(title = customTitle.ifBlank { current.title }, artist = customArtist.ifBlank { current.artist })
        loadLyricsForTrack(tempTrack, forceRefresh = true)
    }

    fun refreshCurrentTrackLyrics() = fetchLyricsForCurrentTrack(true)

    fun selectLyricsLanguageOption(index: Int) = stateSyncHelper.selectLyricsAlternative(index)

    fun selectLyricsLanguageOption(option: LyricsLanguageOption) =
        stateSyncHelper.selectLyricsAlternativeOption(option)

    // Local Media & Folders
    val syncingFolders: StateFlow<Set<String>>
        get() = libraryPlaylistCoordinator.syncingFolders

    fun scanDeviceLocalMusic(context: Context = getApplication(), onComplete: (Int) -> Unit = {}) =
        libraryPlaylistCoordinator.scanDeviceLocalMusic(context, onComplete)
    fun rescanLibrary(context: Context = getApplication(), onComplete: (Int) -> Unit = {}) {
        libraryPlaylistCoordinator.rescanLibrary(context) { count ->
            directoryBrowserCoordinator.invalidateCache()
            onComplete(count)
        }
    }
    fun fullLibraryRescan(context: Context = getApplication(), onComplete: (Int) -> Unit = {}) = rescanLibrary(context, onComplete)
    fun scanSelectedDirectory(treeUri: Uri, context: Context = getApplication(), onComplete: (Int) -> Unit = {}) {
        libraryPlaylistCoordinator.scanSelectedDirectory(treeUri, context) { count ->
            directoryBrowserCoordinator.invalidateCache()
            onComplete(count)
        }
    }
    fun syncSpecificFolder(
        folderUriOrPath: String,
        displayName: String = "",
        pruneMissing: Boolean = true,
        ensureLinked: Boolean = false,
        context: Context = getApplication(),
        onComplete: (com.anuj.obsidian.data.repository.FolderSyncResult) -> Unit = {}
    ) {
        libraryPlaylistCoordinator.syncSpecificFolder(
            folderUriOrPath = folderUriOrPath,
            displayName = displayName,
            pruneMissing = pruneMissing,
            ensureLinked = ensureLinked,
            context = context
        ) { result ->
            directoryBrowserCoordinator.invalidateCache()
            onComplete(result)
        }
    }
    fun syncSelectedFolders(
        folders: List<Pair<String, String>>,
        pruneUnselectedTracks: Boolean = true,
        context: Context = getApplication(),
        onComplete: (List<com.anuj.obsidian.data.repository.FolderSyncResult>) -> Unit = {}
    ) {
        libraryPlaylistCoordinator.syncSelectedFolders(
            folders = folders,
            pruneUnselectedTracks = pruneUnselectedTracks,
            context = context
        ) { results ->
            directoryBrowserCoordinator.invalidateCache()
            onComplete(results)
        }
    }
    fun updateLinkedMusicFoldersSelectionOnly(folders: List<Pair<String, String>>) {
        libraryPlaylistCoordinator.updateLinkedMusicFoldersSelectionOnly(folders)
        directoryBrowserCoordinator.invalidateCache()
    }
    fun setHiddenLibraryFolders(folders: Set<String>) {
        repository.setHiddenLibraryFolders(folders)
    }
    fun setFolderVisibility(folderUriOrPath: String, visible: Boolean): Boolean {
        return repository.setFolderVisibility(folderUriOrPath, visible)
    }
    fun toggleFolderVisibility(folderUriOrPath: String): Boolean {
        val nowVisible = repository.toggleFolderVisibility(folderUriOrPath)
        val label = folderUriOrPath.substringAfterLast('/').substringAfterLast(':').ifBlank { "Folder" }
        showToast(if (nowVisible) "Showing \"$label\" in Library" else "Hidden \"$label\" from Library")
        return nowVisible
    }
    fun showAllHiddenFolders() {
        repository.showAllHiddenFolders()
        showToast("Showing all folders in Library")
    }
    suspend fun getAvailableAudioFolders(context: Context = getApplication()): List<Pair<String, Int>> =
        repository.getAvailableAudioFolders(context)

    fun addLinkedMusicFolder(
        uriStr: String,
        displayName: String,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) = libraryPlaylistCoordinator.addLinkedMusicFolder(uriStr, displayName, context) { count ->
        directoryBrowserCoordinator.invalidateCache()
        onComplete(count)
    }

    fun removeLinkedMusicFolder(uriStr: String, context: Context? = null) {
        libraryPlaylistCoordinator.removeLinkedMusicFolder(uriStr, context)
        directoryBrowserCoordinator.invalidateCache()
    }

    fun setLinkedMusicFolders(
        folders: List<Pair<String, String>>,
        context: Context? = null,
        onComplete: (Int) -> Unit = {}
    ) = libraryPlaylistCoordinator.setLinkedMusicFolders(folders, context) { count ->
        directoryBrowserCoordinator.invalidateCache()
        onComplete(count)
    }

    fun invalidateDirectoryCache() = directoryBrowserCoordinator.invalidateCache()

    suspend fun getDirectoryContents(
        path: String,
        forceRefresh: Boolean = false
    ): Pair<List<FileNodeItem>, List<DownloadedTrack>> =
        directoryBrowserCoordinator.getDirectoryContents(path, tracks.value, forceRefresh)

    // Metadata Enrichment
    fun startLibraryMetadataEnrichment(forceOverwrite: Boolean = false) =
        libraryMetadataEnricher.startBatchEnrichment(tracks.value, autoApply = true)
    fun cancelLibraryMetadataEnrichment() = libraryMetadataEnricher.cancelEnrichment()

    // Extensions & Repositories
    fun toggleExtension(ext: ExtensionItem) = extensionRegistryCoordinator.toggleExtension(ext)
    fun toggleExtensionEnabled(extId: String, enabled: Boolean) =
        extensionRegistryCoordinator.toggleExtensionEnabled(extId, enabled)
    fun setSingleProviderMode(enabled: Boolean) = extensionRegistryCoordinator.setSingleProviderMode(enabled)
    fun setPreferredProviderId(providerId: String) = extensionRegistryCoordinator.setPreferredProviderId(providerId)
    fun installExtension(entry: ExtensionRegistryEntry) = extensionRegistryCoordinator.installExtension(entry)
    fun installFromRegistry(entry: ExtensionRegistryEntry) = installExtension(entry)
    fun importCustomSflx(name: String, author: String, description: String, capabilities: String) =
        extensionRegistryCoordinator.importCustomSflx(name, author, description, capabilities)
    fun autoUpdateExtensions(onComplete: (Int) -> Unit = {}) =
        extensionRegistryCoordinator.autoUpdateExtensions(onComplete)
    fun syncRegistry(forceRefresh: Boolean = false) = extensionRegistryCoordinator.syncRegistry(forceRefresh)
    fun syncExtensionRegistries() = syncRegistry(true)
    fun addCustomRepoUrl(url: String) = extensionRegistryCoordinator.addCustomRepoUrl(url)
    fun removeCustomRepoUrl(url: String) = extensionRegistryCoordinator.removeCustomRepoUrl(url)

    // DSP Controls
    fun updateDspState(transform: (ObsidianDspState) -> ObsidianDspState) = ObsidianDspEngine.updateState(transform)
    fun applyObsidianDspPreset(preset: ObsidianDspPreset) = settingsDspCoordinator.applyObsidianDspPreset(preset)
    fun applyDspPreset(preset: DspPreset) = settingsDspCoordinator.applyDspPreset(preset)
    fun applyStudioDefault() = settingsDspCoordinator.applyStudioDefault()
    fun setDspEnabled(enabled: Boolean) = settingsDspCoordinator.setDspEnabled(enabled)
    fun setBassBoost(db: Float) = settingsDspCoordinator.setBassBoost(db)
    fun setTrebleBoost(db: Float) = settingsDspCoordinator.setTrebleBoost(db)
    fun setSoundstageWidth(width: Float) = settingsDspCoordinator.setSoundstageWidth(width)
    fun setEqGain(bandIndex: Int, gainDb: Float) = settingsDspCoordinator.setEqGain(bandIndex, gainDb)
    fun setEqBandCount(count: Int) = settingsDspCoordinator.setEqBandCount(count)
    fun setPreampGain(db: Float) = settingsDspCoordinator.setPreampGain(db)
    fun setBitPerfectDac(enabled: Boolean) = settingsDspCoordinator.setBitPerfectDac(enabled)
    fun toggleTubeWarmth() = settingsDspCoordinator.toggleTubeWarmth()
    fun toggleDynamicRangeCompression() = settingsDspCoordinator.toggleDynamicRangeCompression()
    fun setResamplingRate(rate: String) {
        _dspState.update { it.copy(resamplingRate = rate) }
        repository.persistDspState(_dspState.value)
    }
    fun resetToStandardPlayback() = settingsDspCoordinator.resetToStandardPlayback()

    // Settings & Theme
    fun setThemeMode(mode: String) = repository.persistThemeMode(mode)
    fun selectThemePreset(presetId: String) = settingsPersistenceCoordinator.selectThemePreset(presetId)
    fun setCustomColors(primaryHex: Long, secondaryHex: Long, backgroundHex: Long = 0xFF090C10L) =
        settingsPersistenceCoordinator.setCustomColors(primaryHex, secondaryHex, backgroundHex)
    fun saveVisualizerSettings(presetId: Int, bgEnabled: Boolean, alpha: Float) =
        settingsDspCoordinator.saveVisualizerSettings(presetId, bgEnabled, alpha)
    fun setVisualizerColorMode(mode: String) = repository.persistVisualizerColorMode(mode)
    fun setVisualizerMasterEnabled(enabled: Boolean) = settingsDspCoordinator.setVisualizerMasterEnabled(enabled)
    fun setVisualizerShowEverywhere(enabled: Boolean) = settingsPersistenceCoordinator.setVisualizerShowEverywhere(enabled)
    fun setBackgroundVisualizerEnabled(enabled: Boolean) = settingsDspCoordinator.setBackgroundVisualizerEnabled(enabled)
    fun setVisualizerBackgroundMode(mode: String) = repository.persistVisualizerBackgroundMode(mode)
    fun setVisualizerAboveChrome(above: Boolean) = repository.persistVisualizerAboveChrome(above)
    fun setVisualizerFpsLimit(fps: Int) = settingsDspCoordinator.setVisualizerFpsLimit(fps)
    fun setVisualizerStyleCategory(category: String) = repository.persistVisualizerStyleCategory(category)
    fun setVisualizerPerformanceMode(mode: String) = settingsDspCoordinator.setVisualizerPerformanceMode(mode)
    fun setVisualizerCycleMode(mode: String) = repository.persistVisualizerCycleMode(mode)
    fun setVisualizerFadeOpacity(opacity: Float) = settingsDspCoordinator.setVisualizerFadeOpacity(opacity)
    fun setVisualizerFadeMode(mode: VisualizerFadeController.FadeMode) = settingsDspCoordinator.setVisualizerFadeMode(mode)
    fun setPlayerControlsFade(enabled: Boolean, opacity: Float = settings.value.playerControlsFadeOpacity) =
        repository.persistPlayerControlsFade(enabled, opacity)
    fun setVisualizationsOffAndFadeControls(enabled: Boolean) =
        settingsDspCoordinator.setVisualizationsOffAndFadeControls(enabled)
    fun setInactivityTimeoutMinutes(minutes: Int) = repository.persistInactivityTimeout(minutes)
    fun updateShowLayoutBounds(show: Boolean) = repository.persistShowLayoutBounds(show)
    fun updateDownloadFormat(format: String) = repository.updateSettings { it.copy(downloadFormat = format) }
    fun updateFilenamePattern(pattern: String) = repository.updateSettings { it.copy(filenameFormat = pattern) }
    fun updateStorageDirectory(path: String) = repository.updateSettings { it.copy(storagePath = path) }
    fun setCustomDownloadFolder(uriStr: String, displayPath: String) =
        settingsPersistenceCoordinator.setCustomDownloadFolder(uriStr, displayPath)
    fun clearCustomDownloadFolder() = settingsPersistenceCoordinator.clearCustomDownloadFolder()
    fun setDownloadConcurrentThreads(threads: Int) = repository.persistDownloadEngineSettings(concurrentThreads = threads)
    fun setDownloadOverWifiOnly(enabled: Boolean) = repository.persistDownloadEngineSettings(wifiOnly = enabled)
    fun setAutoRetryFailed(enabled: Boolean) = repository.persistDownloadEngineSettings(autoRetryFailed = enabled)
    fun setDownloadDestinationMode(mode: String) = repository.persistDownloadEngineSettings(destinationMode = mode)
    fun updateQualitySetting(quality: String) = repository.updateSettings { it.copy(audioQualityId = quality) }
    fun toggleEmbedLyrics(enabled: Boolean? = null) =
        repository.updateSettings { it.copy(embedLyrics = enabled ?: !it.embedLyrics) }
    fun toggleGenerateLrc(enabled: Boolean? = null) =
        repository.updateSettings { it.copy(generateLrcFile = enabled ?: !it.generateLrcFile) }
    fun toggleEmbedMaxCoverArt(enabled: Boolean? = null) =
        repository.updateSettings { it.copy(embedMaxCoverArt = enabled ?: !it.embedMaxCoverArt) }
    fun setAutoplayOnLaunch(enabled: Boolean) = repository.persistAutoplayOnLaunch(enabled)
    fun setGaplessPlayback(enabled: Boolean) =
        repository.persistGaplessSettings(enabled, settings.value.crossfadeDurationSec)
    fun setVolumeNormalizationEnabled(enabled: Boolean) = repository.persistVolumeNormalization(enabled)
    fun setSkipSilenceEnabled(enabled: Boolean) = repository.updateSettings { it.copy(skipSilenceEnabled = enabled) }
    fun setDiscordRichPresenceEnabled(enabled: Boolean) {
        settingsPersistenceCoordinator.setDiscordRichPresenceEnabled(enabled)
    }
    val discordPresenceState: StateFlow<DiscordRpcState>
        get() = discordRichPresenceManager.connectionState
    fun setCrossfadeDuration(seconds: Float) =
        repository.persistGaplessSettings(settings.value.gaplessPlayback, seconds)
    fun setCrossfadeDuration(seconds: Int) = setCrossfadeDuration(seconds.toFloat())
    fun setOfflineMode(enabled: Boolean) = repository.setOfflineMode(enabled)

    fun setLiquidGlass(enabled: Boolean, intensity: Float) =
        repository.persistLiquidGlassSettings(enabled, intensity)

    fun setYtRelaySettings(baseUrl: String, token: String) =
        repository.persistYtRelaySettings(baseUrl, token)


    fun updatePlayerControlPrefs(transform: (PlayerControlPrefs) -> PlayerControlPrefs) =
        repository.updateSettings { it.copy(playerControlPrefs = transform(it.playerControlPrefs)) }
    fun setPlaybackEngineMode(mode: String) = settingsPersistenceCoordinator.setPlaybackEngineMode(mode)
    fun setDualDeckAutoMixConfig(enabled: Boolean, durationSec: Float) =
        repository.persistDualDeckEngineSettings(autoMixEnabled = enabled, autoMixDurationSec = durationSec)
    fun setDualDeckAAudioLowLatency(enabled: Boolean) =
        repository.persistDualDeckEngineSettings(aAudioLowLatency = enabled)
    fun setDualDeckReplayGainMode(mode: String) =
        repository.persistDualDeckEngineSettings(replayGainMode = mode)
    fun setHeadsetActions(autoresume: Boolean, fadeOut: Boolean, fadeOutDurSec: Float = 1.5f) =
        repository.persistHeadsetActions(autoresume, fadeOut, fadeOutDurSec)
    fun setAdvancedShuffleMode(mode: AdvancedShuffleMode) =
        playbackActionsCoordinator.setAdvancedShuffleMode(mode)
    fun setSmartShuffleMode(mode: ShuffleMode) =
        playbackActionsCoordinator.setSmartShuffleMode(mode)
    fun setQueueReturnMode(mode: QueueReturnMode) = settingsPersistenceCoordinator.setQueueReturnMode(mode)
    fun setDynamicCanvasSettings(enabled: Boolean, preset: String, alpha: Float = settings.value.dynamicCanvasAlpha) =
        repository.persistDynamicCanvasSettings(enabled, preset, alpha)
    fun setDynamicMaterialYouEnabled(enabled: Boolean) = repository.persistDynamicMaterialYou(enabled)
    fun setLiveLyricsInNotificationEnabled(enabled: Boolean) =
        settingsPersistenceCoordinator.setLiveLyricsInNotificationEnabled(enabled)

    fun setAutoSwitchDspByDevice(enabled: Boolean) = settingsPersistenceCoordinator.setAutoSwitchDspByDevice(enabled)
    fun setScheduledAutoBackupEnabled(enabled: Boolean) =
        settingsPersistenceCoordinator.setScheduledAutoBackupEnabled(enabled)
    fun triggerImmediateAutoBackup(onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.triggerImmediateAutoBackup(onComplete)
    fun triggerAudioLibraryAnalysis() = settingsPersistenceCoordinator.triggerAudioLibraryAnalysis()

    // A-B Section Loop & Track Bookmarks
    fun setAbLoopPointA() = playerManager.setLoopPointA()
    fun setAbLoopPointB() = playerManager.setLoopPointB()
    fun clearAbLoop() = playerManager.clearAbLoop()
    fun observeBookmarksForCurrentTrack(track: DownloadedTrack?): Flow<List<com.anuj.obsidian.data.model.TrackBookmarkEntity>> =
        playlistBookmarkStorageCoordinator.observeBookmarksForCurrentTrack(track)
    fun addBookmarkAtCurrentPosition(label: String = "") =
        playlistBookmarkStorageCoordinator.addBookmarkAtCurrentPosition(label)
    fun jumpToBookmark(bookmark: com.anuj.obsidian.data.model.TrackBookmarkEntity) =
        seekTo(bookmark.positionMs / 1000f, isScrubbing = false)
    fun deleteBookmark(bookmark: com.anuj.obsidian.data.model.TrackBookmarkEntity) =
        playlistBookmarkStorageCoordinator.deleteBookmark(bookmark)

    // Smart Playlists & M3U / PLS Import-Export
    fun createSmartPlaylist(
        name: String,
        description: String,
        matchAll: Boolean,
        rules: List<com.anuj.obsidian.data.repository.SmartPlaylistRule>,
        sortBy: String = "RECENT"
    ) = playlistBookmarkStorageCoordinator.createSmartPlaylist(name, description, matchAll, rules, sortBy)

    fun deleteSmartPlaylist(entity: com.anuj.obsidian.data.model.SmartPlaylistEntity) =
        playlistBookmarkStorageCoordinator.deleteSmartPlaylist(entity)

    fun playSmartPlaylist(entity: com.anuj.obsidian.data.model.SmartPlaylistEntity, shuffle: Boolean = false) {
        val matched = playlistBookmarkStorageCoordinator.evaluateSmartPlaylist(entity)
        if (matched.isEmpty()) {
            showToast("No library tracks currently match '${entity.name}'")
            return
        }
        val first = (if (shuffle) {
            com.anuj.obsidian.ui.player.SmartShuffleAlgorithms.pickRandomUniform(matched)
        } else {
            matched.firstOrNull()
        }) ?: return
        playTrackFromList(
            track = first,
            list = matched,
            forceShuffle = shuffle,
            sourceType = PlaybackSourceType.PLAYLIST,
            sourceId = "smart_${entity.id}",
            sourceTitle = entity.name
        )
    }

    fun importExternalPlaylistFromUri(
        uri: Uri,
        playlistNameHint: String = "",
        onResult: (String) -> Unit = {}
    ) = playlistBookmarkStorageCoordinator.importExternalPlaylistFromUri(uri, playlistNameHint, onResult)

    fun exportPlaylistToUri(
        playlist: Playlist,
        uri: Uri,
        asPls: Boolean = false,
        onResult: (String) -> Unit = {}
    ) = playlistBookmarkStorageCoordinator.exportPlaylistToUri(playlist, uri, asPls, onResult)

    // Last.fm & ListenBrainz Scrobbling Configuration
    fun saveScrobbleConfig(
        lastFmEnabled: Boolean = settings.value.lastFmEnabled,
        lastFmUsername: String = settings.value.lastFmUsername,
        lastFmSessionKey: String = settings.value.lastFmSessionKey,
        lastFmApiKey: String = settings.value.lastFmApiKey,
        lastFmApiSecret: String = settings.value.lastFmApiSecret,
        listenBrainzEnabled: Boolean = settings.value.listenBrainzEnabled,
        listenBrainzToken: String = settings.value.listenBrainzToken
    ) = playlistBookmarkStorageCoordinator.saveScrobbleConfig(
        lastFmEnabled = lastFmEnabled,
        lastFmUsername = lastFmUsername,
        lastFmSessionKey = lastFmSessionKey,
        lastFmApiKey = lastFmApiKey,
        lastFmApiSecret = lastFmApiSecret,
        listenBrainzEnabled = listenBrainzEnabled,
        listenBrainzToken = listenBrainzToken
    )

    fun authenticateLastFmSession(
        username: String,
        password: String,
        apiKey: String,
        apiSecret: String,
        onResult: (Boolean, String) -> Unit
    ) = playlistBookmarkStorageCoordinator.authenticateLastFmSession(username, password, apiKey, apiSecret, onResult)

    fun flushPendingScrobblesNow() = playlistBookmarkStorageCoordinator.flushPendingScrobblesNow()

    // Sleep Timer (-1 = end of current track)
    fun startSleepTimer(minutes: Int) = settingsDspCoordinator.startSleepTimer(minutes)
    fun extendSleepTimer(extraMinutes: Int) = settingsDspCoordinator.extendSleepTimer(extraMinutes)
    fun cancelSleepTimer() = settingsDspCoordinator.cancelSleepTimer()

    // Storage Cleanup & Backup
    fun refreshStorageStats(context: Context = getApplication()) =
        playlistBookmarkStorageCoordinator.refreshStorageStats(context)
    fun clearAllDownloadedMusic(context: Context, onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.clearAllDownloadedMusic(context, onComplete)
    fun clearAppCache(context: Context, onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.clearAppCache(context, onComplete)
    fun clearCachedAlbumArt(context: Context, onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.clearCachedAlbumArt(context, onComplete)
    fun forceCheckOnlineArtworkLimit(context: Context, onResult: (Boolean, String) -> Unit = { _, _ -> }) =
        playlistBookmarkStorageCoordinator.forceCheckOnlineArtworkLimit(context, onResult)
    fun clearDownloadTempFiles(context: Context, onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.clearDownloadTempFiles(context, onComplete)
    fun quickCleanAllStorage(context: Context, onComplete: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.quickCleanAllStorage(context, onComplete)
    fun exportBackupToUri(context: Context, uri: Uri, onResult: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.exportBackupToUri(context, uri, onResult)
    fun importBackupFromUri(context: Context, uri: Uri, onResult: (String) -> Unit = {}) =
        playlistBookmarkStorageCoordinator.importBackupFromUri(context, uri, onResult)

    // Crash Diagnostics
    fun refreshCrashLogs() = ObsidianCrashLogger.refreshLogs()
    fun clearCrashLogs() = ObsidianCrashLogger.clearCrashLogs()
}
