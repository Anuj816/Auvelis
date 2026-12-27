package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.repository.TasteProfile
import com.anuj.obsidian.data.repository.RecommendationEngine
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.repository.discovery.PersonalizedDiscoveryBundle
import com.anuj.obsidian.data.repository.discovery.PersonalizedDiscoveryGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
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
    onlineDailyMixFallback: StateFlow<List<DownloadedTrack>>,
    discoveryCandidatePoolFlow: StateFlow<List<DownloadedTrack>>,
    currentTrackFlow: StateFlow<DownloadedTrack?>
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

    /** Exact + normalized-title lookup, so decorated online titles still match the library. */
    val downloadedTrackIndex: StateFlow<com.anuj.obsidian.util.DownloadedTrackIndex> = coalescedTracksFlow
        .map { list -> com.anuj.obsidian.util.DownloadedTrackIndex(list) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, com.anuj.obsidian.util.DownloadedTrackIndex(emptyList()))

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

    private data class DiscoverySignalPack(
        val playlistTrackIds: Set<Long>,
        val searchQueries: List<String>,
        val feedback: com.anuj.obsidian.data.repository.discovery.PersonalizationFeedbackSnapshot,
        val offlineMode: Boolean,
        val currentTrack: DownloadedTrack?
    )

    private val discoverySignalPack = combine(
        repository.allPlaylistTrackIds.map { it.toHashSet() }.distinctUntilChanged(),
        repository.searchHistory.map { list -> list.take(20).map { it.query } }.distinctUntilChanged(),
        repository.personalizationFeedbackStore.snapshot,
        settings.map { it.offlineMode }.distinctUntilChanged(),
        currentTrackFlow.distinctUntilChanged { a, b -> a?.id == b?.id && a?.localFilePath == b?.localFilePath }
    ) { playlistIds, queries, feedback, offlineMode, current ->
        DiscoverySignalPack(
            playlistTrackIds = playlistIds,
            searchQueries = queries,
            feedback = feedback,
            offlineMode = offlineMode,
            currentTrack = current
        )
    }.distinctUntilChanged()

    private val onlineCandidatePoolMerged = combine(
        discoveryCandidatePoolFlow,
        onlineDailyMixFallback
    ) { pool, fallback ->
        if (pool.isEmpty()) fallback
        else if (fallback.isEmpty()) pool
        else pool + fallback
    }.distinctUntilChanged()

    // Stage 1: taste profile. Rebuilt only when its own inputs change
    // (history / library / signals) and distinct-filtered, so online-pool
    // refreshes and track changes downstream never rebuild it.
    val tasteProfileFlow: StateFlow<TasteProfile> = combine(
        repository.playedSongHistoryFlow,
        coalescedTracksFlow,
        discoverySignalPack
    ) { history, libraryTracks, signals ->
        val playlistIds = signals.playlistTrackIds
        val hasPlaylistIds = playlistIds.isNotEmpty()
        val favorites = ArrayList<DownloadedTrack>()
        val playlistTracks = if (hasPlaylistIds) ArrayList<DownloadedTrack>(playlistIds.size) else emptyList()
        for (i in libraryTracks.indices) {
            val track = libraryTracks[i]
            if (track.isFavorite) favorites.add(track)
            if (hasPlaylistIds && track.id in playlistIds) {
                (playlistTracks as ArrayList<DownloadedTrack>).add(track)
            }
        }
        RecommendationEngine.buildTasteProfile(
            history = history,
            favoriteTracks = favorites,
            playlistTracks = playlistTracks,
            searchQueries = signals.searchQueries,
            feedback = signals.feedback
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, TasteProfile())

    // Stage 2: bundle scoring over the cached profile. Re-runs when the
    // pool, library, current track, or offline mode changes — cheap
    // relative to a full profile rebuild on every track change.
    @OptIn(FlowPreview::class)
    val personalizedDiscoveryBundle: StateFlow<PersonalizedDiscoveryBundle> = combine(
        tasteProfileFlow,
        coalescedTracksFlow,
        onlineCandidatePoolMerged,
        currentTrackFlow.distinctUntilChanged { a, b -> a?.id == b?.id && a?.localFilePath == b?.localFilePath },
        settings.map { it.offlineMode }.distinctUntilChanged()
    ) { profile, libraryTracks, onlinePool, currentlyPlaying, offlineMode ->
        val bundle = PersonalizedDiscoveryGenerator.generateBundleWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = onlinePool,
            currentlyPlaying = currentlyPlaying,
            offlineMode = offlineMode
        )
        if (bundle.discoverForYou.isNotEmpty()) {
            repository.personalizationFeedbackStore.rememberRecommendationBuckets(
                bundle.discoverForYou.map { item ->
                    PlayedSongHistory.buildSongKey(item.track.title, item.track.artist) to item.bucket
                }
            )
        }
        bundle
    }
        .conflate()
        .debounce(120L)
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, PersonalizedDiscoveryBundle())

    val recommendedForYou: StateFlow<List<DownloadedTrack>> = combine(
        personalizedDiscoveryBundle,
        dailyMixSmartPlaylist,
        onRepeatSmartPlaylist,
        coalescedTracksFlow,
        repository.personalizationFeedbackStore.snapshot
    ) { bundle, daily, repeat, all, feedback ->
        val enginePicks = bundle.discoverForYou.map { it.track }
        if (enginePicks.isNotEmpty()) {
            enginePicks
        } else {
            // The fallback must respect "Not interested" too - it is exactly the path taken
            // when negative feedback filtered everything the engine would have picked.
            val picks = ViewModelLibraryFlows.takeDistinctTracks(16, daily, repeat, all)
            if (feedback.notInterestedSongKeys.isEmpty() && feedback.notInterestedArtists.isEmpty()) {
                picks
            } else {
                picks.filterNot { track ->
                    val primary = com.anuj.obsidian.data.repository.discovery.MusicSimilarityScorer
                        .extractPrimaryArtistNorm(track.artist)
                    val blockedArtist = primary.isNotBlank() && primary in feedback.notInterestedArtists
                    val songKey = com.anuj.obsidian.data.model.PlayedSongHistory
                        .buildSongKey(track.title, track.artist)
                    blockedArtist || songKey in feedback.notInterestedSongKeys
                }
            }
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    val recommendationSubtitle: StateFlow<String> = combine(
        personalizedDiscoveryBundle,
        recentlyPlayedPersistent
    ) { bundle, recent ->
        when {
            bundle.discoverForYou.isNotEmpty() && bundle.discoverSubtitle.isNotBlank() ->
                bundle.discoverSubtitle
            recent.isNotEmpty() -> {
                val seed = recent.first()
                "Inspired by ${seed.artist.ifBlank { seed.title }}"
            }
            else -> "Curated lossless & Hi-Res picks based on your library"
        }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Lazily, "Curated lossless & Hi-Res picks based on your library")

    // Synchronous fallback index over the caller's current list, rebuilt only
    // when the list instance changes. The StateFlow index above can lag a
    // just-added track; the previous whole-library scan re-normalized the
    // query title/artists for every candidate on every online result.
    private var fallbackIndexSource: List<DownloadedTrack>? = null
    private var fallbackIndex: com.anuj.obsidian.util.DownloadedTrackIndex? = null

    fun findDownloadedTrack(item: SearchResultItem, allTracks: List<DownloadedTrack>): DownloadedTrack? {
        downloadedTrackIndex.value.find(item.title, item.artist)?.let { return it }
        val index = synchronized(this) {
            if (fallbackIndexSource !== allTracks) {
                fallbackIndex = com.anuj.obsidian.util.DownloadedTrackIndex(allTracks)
                fallbackIndexSource = allTracks
            }
            fallbackIndex
        }
        return index?.find(item.title, item.artist)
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
