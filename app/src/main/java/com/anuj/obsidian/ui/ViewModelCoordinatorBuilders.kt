package com.anuj.obsidian.ui

import android.app.Application
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ui.viewmodel.DirectoryBrowserCoordinator
import com.anuj.obsidian.ui.viewmodel.ExtensionRegistryCoordinator
import com.anuj.obsidian.ui.viewmodel.HomeDiscoveryCoordinator
import com.anuj.obsidian.ui.viewmodel.PlaylistBookmarkStorageCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelDerivedLibraryState
import com.anuj.obsidian.ui.viewmodel.ViewModelGlobalSearchCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryPlaylistCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelPlaybackActionsCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelQueueCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelSearchCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelSettingsDspCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelSettingsPersistenceCoordinator
import com.anuj.obsidian.ui.viewmodel.ViewModelStateSyncHelper
import androidx.lifecycle.viewModelScope

internal fun ObsidianViewModel.buildGlobalSearchCoordinator(): ViewModelGlobalSearchCoordinator {
    return ViewModelGlobalSearchCoordinator(
        scope = viewModelScope,
        coalescedTracksFlow = coalescedTracksFlow
    )
}

internal fun ObsidianViewModel.buildDerivedLibraryState(): ViewModelDerivedLibraryState {
    return ViewModelDerivedLibraryState(
        scope = viewModelScope,
        repository = repository,
        coalescedTracksFlow = coalescedTracksFlow,
        settings = settings,
        librarySortMode = _librarySortMode,
        librarySortDescending = _librarySortDescending,
        libraryFolderFilter = _libraryFolderFilter,
        librarySearchFilter = _librarySearchFilter,
        libraryQuickFilter = _libraryQuickFilter,
        recentOnlinePlayedTracks = _recentOnlinePlayedTracks,
        onlineDailyMixFallback = _onlineDailyMixFallback,
        discoveryCandidatePoolFlow = discoveryCandidatePoolManager.candidates,
        currentTrackFlow = currentTrackFlow
    )
}

internal fun ObsidianViewModel.buildDirectoryBrowserCoordinator(): DirectoryBrowserCoordinator {
    return DirectoryBrowserCoordinator(getApplication())
}

internal fun ObsidianViewModel.buildExtensionRegistryCoordinator(): ExtensionRegistryCoordinator {
    return ExtensionRegistryCoordinator(
        repository = repository,
        scope = safeViewModelScope,
        settingsFlow = settings,
        allExtensionsFlow = allExtensions,
        isUpdatingExtensions = _isUpdatingExtensions,
        registryEntries = _registryEntries,
        isSyncingRegistry = _isSyncingRegistry,
        registrySyncError = _registrySyncError,
        customRepos = _customRepos
    )
}

internal fun ObsidianViewModel.buildSettingsDspCoordinator(): ViewModelSettingsDspCoordinator {
    return ViewModelSettingsDspCoordinator(
        repository = repository,
        playerManager = playerManager,
        settingsFlow = settings,
        playerStateFlow = _playerState,
        dspStateFlow = _dspState,
        visualizerFadeOpacityFlow = _visualizerFadeOpacity,
        visualizerFadeModeFlow = _visualizerFadeMode,
        sleepTimerMinutesFlow = _sleepTimerMinutes,
        syncPlayerState = { syncPlayerState() },
        showToast = { showToast(it) }
    )
}

internal fun ObsidianViewModel.buildPlaylistBookmarkStorageCoordinator(): PlaylistBookmarkStorageCoordinator {
    return PlaylistBookmarkStorageCoordinator(
        application = getApplication(),
        repository = repository,
        playerManager = playerManager,
        scope = safeViewModelScope,
        settingsFlow = settings,
        tracksFlow = tracks,
        playerStateFlow = _playerState,
        storageStatsFlow = _storageStats,
        showToast = { showToast(it) }
    )
}

internal fun ObsidianViewModel.buildHomeDiscoveryCoordinator(): HomeDiscoveryCoordinator {
    return HomeDiscoveryCoordinator(
        scope = ObsidianApplication.applicationScope,
        uiPrefsProvider = { uiPrefs },
        settingsFlow = settings,
        selectedChartIdFlow = _selectedChartId,
        urlOrSearchQueryFlow = _urlOrSearchQuery,
        trendingInIndia = _trendingInIndia,
        featuredThisWeek = _featuredThisWeek,
        onlineDailyMixFallback = _onlineDailyMixFallback,
        trendingCharts = _trendingCharts,
        onlineSearchSuggestions = _onlineSearchSuggestions,
        isRefreshingHome = _isRefreshingHome,
        isChartsLoading = _isChartsLoading,
        onDefaultSuggestionsUpdated = { searchCoordinator.setDefaultOnlineSuggestions(it) },
        registerPlayableStreams = { items -> searchCoordinator.registerPlayableStreams(items) },
        onRefreshPersonalizedPool = { force -> refreshPersonalizedDiscoveryPool(forceRefresh = force) }
    )
}

internal fun ObsidianViewModel.buildSearchCoordinator(): ViewModelSearchCoordinator {
    return ViewModelSearchCoordinator(
        viewModelScope = safeViewModelScope,
        repository = repository,
        playerManager = playerManager,
        queueController = queueController,
        searchPlaybackCoordinator = searchPlaybackCoordinator,
        settingsFlow = settings,
        tracksFlow = tracks,
        allExtensionsFlow = allExtensions,
        playerStateFlow = _playerState,
        currentPositionSecondsFlow = _currentPositionSeconds,
        currentTrackLyricsFlow = _currentTrackLyrics,
        isFetchingLyricsFlow = _isFetchingLyrics,
        urlOrSearchQueryFlow = _urlOrSearchQuery,
        isSearchingFlow = _isSearching,
        searchResultsFlow = _searchResults,
        onlineSearchSuggestionsFlow = _onlineSearchSuggestions,
        trendingChartsFlow = _trendingCharts,
        selectedChartIdFlow = _selectedChartId,
        isChartsLoadingFlow = _isChartsLoading,
        trendingInIndiaFlow = _trendingInIndia,
        featuredThisWeekFlow = _featuredThisWeek,
        recentOnlinePlayedTracksFlow = _recentOnlinePlayedTracks,
        playbackErrorMessageFlow = _playbackErrorMessage,
        latestUiPlaybackEpoch = latestUiPlaybackEpoch,
        findDownloadedTrack = ::findDownloadedTrack,
        playTrack = ::playTrack,
        playTrackRadio = ::playTrackRadio,
        showFullPlayer = ::showFullPlayer,
        loadLyricsForTrack = ::loadLyricsForTrack,
        syncPlayerState = ::syncPlayerState,
        showToast = ::showToast,
        isChartFresh = { chartId -> homeDiscoveryCoordinator.isChartFresh(chartId) },
        markChartRefreshed = { chartId -> homeDiscoveryCoordinator.markChartRefreshed(chartId) }
    )
}

internal fun ObsidianViewModel.buildQueueCoordinator(): ViewModelQueueCoordinator {
    return ViewModelQueueCoordinator(
        scope = safeViewModelScope,
        repository = repository,
        playerManager = playerManager,
        queueController = queueController,
        playerStateFlow = _playerState,
        queueUndoBannerFlow = _queueUndoBanner,
        queueShuffleScrollRevisionFlow = _queueShuffleScrollRevision,
        invalidateUpcomingCache = { stateSyncHelper.invalidateUpcomingCache() },
        syncPlayerState = ::syncPlayerState,
        showToast = ::showToast,
        setPendingFavorites = { tracks, isFavorite ->
            stateSyncHelper.setPendingFavorites(tracks, isFavorite)
        },
        clearPendingFavorites = { tracks, generation ->
            stateSyncHelper.clearPendingFavorites(tracks, generation)
        },
        pendingFavoriteFor = { track -> stateSyncHelper.pendingFavoriteFor(track) },
        restoreFavoriteCaches = { originals ->
            stateSyncHelper.restoreFavoriteCachesAfterRollback(originals)
        }
    )
}

internal fun ObsidianViewModel.buildStateSyncHelper(): ViewModelStateSyncHelper {
    return ViewModelStateSyncHelper(
        application = getApplication(),
        scope = safeViewModelScope,
        repository = repository,
        playerManager = playerManager,
        tracksFlow = tracks,
        rawCoalescedTracksFlow = rawCoalescedTracksFlow,
        favoriteOverridesFlow = favoriteOverridesFlow,
        recentlyPlayedPersistentFlow = recentlyPlayedPersistent,
        recommendedForYouFlow = recommendedForYou,
        settingsFlow = settings,
        playerStateFlow = _playerState,
        currentPositionSecondsFlow = _currentPositionSeconds,
        previousTrackFlow = _previousTrack,
        nextTrackFlow = _nextTrack,
        playbackSequenceFlow = _playbackSequence,
        isFetchingLyricsFlow = _isFetchingLyrics,
        currentTrackLyricsFlow = _currentTrackLyrics,
        lyricsStatusHintFlow = _lyricsStatusHint,
        lyricsAlternativesFlow = _lyricsAlternatives,
        selectedLyricsAlternativeIndexFlow = _selectedLyricsAlternativeIndex,
        playbackErrorMessageFlow = _playbackErrorMessage,
        visualizerFadeOpacityFlow = _visualizerFadeOpacity,
        visualizerFadeModeFlow = _visualizerFadeMode,
        isFullPlayerVisibleFlow = _isFullPlayerVisible,
        isLyricsVisibleFlow = _isLyricsVisible,
        isTagInspectorVisibleFlow = _isTagInspectorVisible,
        tagInspectorTrackFlow = _tagInspectorTrack,
        trendingChartsFlow = _trendingCharts,
        selectedChartIdFlow = _selectedChartId,
        trendingInIndiaFlow = _trendingInIndia,
        featuredThisWeekFlow = _featuredThisWeek,
        onlineDailyMixFallbackFlow = _onlineDailyMixFallback,
        discoveryCandidatePoolFlow = discoveryCandidatePoolManager.candidates,
        searchPlaybackCoordinator = searchPlaybackCoordinator,
        customReposFlow = _customRepos,
        cancelActiveDiscovery = { homeDiscoveryCoordinator.cancelActiveDiscovery() },
        refreshHomeDiscovery = { force -> refreshHomeDiscovery(forceRefresh = force) },
        syncRegistry = { force -> syncRegistry(forceRefresh = force) },
        refreshStorageStats = { refreshStorageStats(getApplication<Application>()) },
        showToast = ::showToast
    )
}

internal fun ObsidianViewModel.buildPlaybackActionsCoordinator(): ViewModelPlaybackActionsCoordinator {
    return ViewModelPlaybackActionsCoordinator(
        scope = safeViewModelScope,
        repository = repository,
        playerManager = playerManager,
        queueController = queueController,
        tracksFlow = tracks,
        dailyMixFlow = dailyMixSmartPlaylist,
        recommendedForYouFlow = recommendedForYou,
        recentlyPlayedPersistentFlow = recentlyPlayedPersistent,
        discoveryCandidatePoolFlow = discoveryCandidatePoolManager.candidates,
        allExtensionsFlow = allExtensions,
        settingsFlow = settings,
        playerStateFlow = _playerState,
        currentPositionSecondsFlow = _currentPositionSeconds,
        currentTrackLyricsFlow = _currentTrackLyrics,
        isFetchingLyricsFlow = _isFetchingLyrics,
        playbackErrorMessageFlow = _playbackErrorMessage,
        queueShuffleScrollRevisionFlow = _queueShuffleScrollRevision,
        latestUiPlaybackEpoch = latestUiPlaybackEpoch,
        getDirectoryContents = ::getDirectoryContents,
        invalidateUpcomingCache = { stateSyncHelper.invalidateUpcomingCache() },
        loadLyricsForTrack = ::loadLyricsForTrack,
        syncPlayerState = ::syncPlayerState,
        showToast = ::showToast
    )
}

internal fun ObsidianViewModel.buildLibraryPlaylistCoordinator(): ViewModelLibraryPlaylistCoordinator {
    return ViewModelLibraryPlaylistCoordinator(
        application = getApplication(),
        scope = safeViewModelScope,
        repository = repository,
        playerManager = playerManager,
        tracksFlow = tracks,
        playlistsFlow = playlists,
        allExtensionsFlow = allExtensions,
        playTrackFromList = ::playTrackFromList,
        resolveOnlineStreamUrl = { track ->
            val item = track.toSearchResultItem()
            runCatching { searchPlaybackCoordinator.resolveStreamUrl(item) }.getOrNull()
        },
        closeTagInspector = ::closeTagInspector,
        showToast = ::showToast,
        playSearchItem = { item -> playSearchResult(item, openFullPlayer = false) }
    )
}

internal fun ObsidianViewModel.buildSettingsPersistenceCoordinator(): ViewModelSettingsPersistenceCoordinator {
    return ViewModelSettingsPersistenceCoordinator(
        application = getApplication(),
        repository = repository,
        playerManager = playerManager,
        settingsFlow = settings,
        showToast = ::showToast
    )
}
