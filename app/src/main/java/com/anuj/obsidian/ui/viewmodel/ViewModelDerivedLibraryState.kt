package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.repository.ObsidianRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Holds derived library/mix StateFlows and chart defaults extracted from ObsidianViewModel.
 */
internal class ViewModelDerivedLibraryState(
    scope: CoroutineScope,
    repository: ObsidianRepository,
    coalescedTracksFlow: StateFlow<List<DownloadedTrack>>,
    settings: StateFlow<AppSettings>,
    librarySortMode: StateFlow<String>,
    librarySortDescending: StateFlow<Boolean>,
    libraryFolderFilter: StateFlow<String?>,
    librarySearchFilter: StateFlow<String>,
    libraryQuickFilter: StateFlow<String>,
    recentOnlinePlayedTracks: StateFlow<List<DownloadedTrack>>,
    onlineDailyMixFallback: StateFlow<List<DownloadedTrack>>
) {
    val visibleLibraryTracks: StateFlow<List<DownloadedTrack>> = combine(
        coalescedTracksFlow,
        settings.map { it.hiddenLibraryFolders }.distinctUntilChanged()
    ) { allTracks, hiddenFolders ->
        ViewModelLibraryFlows.visibleTracks(allTracks, hiddenFolders)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val libraryAlbums: StateFlow<List<AlbumInfo>> = visibleLibraryTracks
        .map { list -> ViewModelLibraryFlows.buildAlbums(list) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val libraryArtists: StateFlow<List<ArtistInfo>> = visibleLibraryTracks
        .map { list -> ViewModelLibraryFlows.buildArtists(list) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val libraryGenres: StateFlow<List<GenreInfo>> = visibleLibraryTracks
        .map { list -> ViewModelLibraryFlows.buildGenres(list) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val detectedLibraryFolders: StateFlow<List<Pair<String, Int>>> = combine(
        coalescedTracksFlow,
        settings.map { it.linkedMusicFolders }.distinctUntilChanged()
    ) { list, linkedFolders ->
        ViewModelLibraryFlows.buildDetectedFolders(list, linkedFolders)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val detectedLibraryFolderDetails: StateFlow<List<ViewModelLibraryFlows.DetectedFolderEntry>> = combine(
        coalescedTracksFlow,
        settings.map { it.linkedMusicFolders to it.hiddenLibraryFolders }.distinctUntilChanged()
    ) { list, (linkedFolders, hiddenFolders) ->
        ViewModelLibraryFlows.buildDetectedFolderDetails(list, linkedFolders, hiddenFolders)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    @OptIn(FlowPreview::class)
    private val debouncedLibrarySearchFilter = librarySearchFilter
        .debounce { query -> if (query.isBlank()) 0L else 85L }
        .distinctUntilChanged()

    private val libraryFilterCriteria = combine(
        libraryFolderFilter,
        debouncedLibrarySearchFilter,
        libraryQuickFilter
    ) { folder, query, quick ->
        Triple(folder, query.trim(), quick)
    }

    val filteredLibraryTracks: StateFlow<List<DownloadedTrack>> = combine(
        visibleLibraryTracks,
        librarySortMode,
        librarySortDescending,
        libraryFilterCriteria
    ) { allTracks, sortMode, isDesc, (folderFilter, query, quickFilter) ->
        ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = allTracks,
            sortMode = sortMode,
            isDesc = isDesc,
            folderFilter = folderFilter,
            query = query,
            quickFilter = quickFilter
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val downloadedTrackLookup: StateFlow<Map<String, DownloadedTrack>> = coalescedTracksFlow
        .map { list ->
            HashMap<String, DownloadedTrack>((list.size * 4) / 3 + 1).apply {
                for (dt in list) {
                    put("${dt.title.trim().lowercase(java.util.Locale.ROOT)}::${dt.artist.trim().lowercase(java.util.Locale.ROOT)}", dt)
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyMap())

    val dailyMixSmartPlaylist: StateFlow<List<DownloadedTrack>> = combine(
        repository.recentlyPlayedTracksFlow,
        recentOnlinePlayedTracks,
        onlineDailyMixFallback
    ) { localRecent, onlineRecent, onlineFallback ->
        ViewModelLibraryFlows.takeDistinctTracks(16, onlineRecent, localRecent, onlineFallback)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val onRepeatSmartPlaylist: StateFlow<List<DownloadedTrack>> = combine(
        repository.onRepeatTracksFlow,
        recentOnlinePlayedTracks
    ) { localRepeat, onlineRecent ->
        ViewModelLibraryFlows.takeDistinctTracks(16, localRepeat, onlineRecent)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val forgottenFavoritesSmartPlaylist: StateFlow<List<DownloadedTrack>> = repository.forgottenFavoritesTracksFlow
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val recentlyPlayedPersistent: StateFlow<List<DownloadedTrack>> = combine(
        repository.recentlyPlayedTracksFlow,
        recentOnlinePlayedTracks
    ) { localRecent, onlineRecent ->
        ViewModelLibraryFlows.takeDistinctTracks(20, onlineRecent, localRecent)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val recommendedForYou: StateFlow<List<DownloadedTrack>> = combine(
        dailyMixSmartPlaylist,
        onRepeatSmartPlaylist,
        coalescedTracksFlow
    ) { daily, repeat, all ->
        ViewModelLibraryFlows.takeDistinctTracks(16, daily, repeat, all)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val recommendationSubtitle: StateFlow<String> = recentlyPlayedPersistent
        .map { recent ->
            val seed = recent.firstOrNull()
            if (seed != null) {
                "Inspired by ${seed.artist.ifBlank { seed.title }}"
            } else {
                "Curated lossless & Hi-Res picks based on your library"
            }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, "Curated lossless & Hi-Res picks based on your library")

    fun findDownloadedTrack(item: SearchResultItem, allTracks: List<DownloadedTrack>): DownloadedTrack? {
        val key = "${item.title.trim().lowercase(java.util.Locale.ROOT)}::${item.artist.trim().lowercase(java.util.Locale.ROOT)}"
        return downloadedTrackLookup.value[key] ?: allTracks.firstOrNull {
            it.title.equals(item.title, ignoreCase = true) &&
                it.artist.equals(item.artist, ignoreCase = true)
        }
    }

    companion object {
        fun defaultTrendingCharts(): List<TrendingChart> = listOf(
            TrendingChart(
                id = "india_top_50",
                title = "Trending India",
                subtitle = "Live Top 50 India & Bollywood Hits",
                coverUrl = "",
                iconEmoji = "🇮🇳",
                badgeColorHex = 0xFFFF9933,
                provider = "Auvelis Universal"
            ),
            TrendingChart(
                id = "global_top_50",
                title = "Global Top 50",
                subtitle = "Verified Lossless & Hi-Res Streams",
                coverUrl = "",
                provider = "Auvelis Universal"
            ),
            TrendingChart(
                id = "viral_hits",
                title = "Viral Hits",
                subtitle = "Trending Worldwide",
                coverUrl = "",
                provider = "Auvelis Universal"
            ),
            TrendingChart(
                id = "audiophile_masters",
                title = "Studio Reference Masters",
                subtitle = "Studio Reference Collection",
                coverUrl = "",
                provider = "Auvelis Universal"
            )
        )
    }
}
