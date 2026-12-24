package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.YouTubePlaylistLink
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.youtubeplaylist.InMemoryYouTubePlaylistCache
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistAlternateMatch
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistCache
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistDetails
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistEntry
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistLoadResult
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistPage
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistPageSource
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Browsing state for one YouTube playlist. It never touches the player: playback only happens
 * through [YouTubePlaylistPlayback] when the user explicitly asks for it.
 */
internal data class YouTubePlaylistUiState(
    val isOpen: Boolean = false,
    val playlistId: String = "",
    val title: String = "",
    val channel: String = "",
    val description: String = "",
    val thumbnailUrl: String = "",
    val providerLabel: String = "YouTube",
    val totalTrackCount: Int = 0,
    val lastUpdatedEpochSeconds: Long = 0L,
    val entries: List<YouTubePlaylistEntry> = emptyList(),
    val filterQuery: String = "",
    val highlightVideoId: String = "",
    val isInitialLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isPreparingPlayback: Boolean = false,
    val hasMore: Boolean = true,
    val isEmpty: Boolean = false,
    val errorMessage: String? = null,
    val canRetry: Boolean = false,
    val isShowingCachedData: Boolean = false
) {
    /** Filter only affects what is shown; [entries] keeps the playlist's original order. */
    val visibleEntries: List<YouTubePlaylistEntry>
        get() {
            val query = filterQuery.trim()
            if (query.isBlank()) return entries
            return entries.filter { entry ->
                entry.displayTitle.contains(query, ignoreCase = true) ||
                    entry.displayArtist.contains(query, ignoreCase = true) ||
                    entry.track.channel.contains(query, ignoreCase = true)
            }
        }

    val availableEntries: List<YouTubePlaylistEntry>
        get() = entries.filter { it.isPlayable }
}

/** Explicit playback requests coming from the playlist browser. */
internal interface YouTubePlaylistPlayback {
    fun playAll(entries: List<YouTubePlaylistEntry>, playlistId: String)
    fun shuffle(entries: List<YouTubePlaylistEntry>, playlistId: String)
    fun playEntry(entry: YouTubePlaylistEntry, context: List<YouTubePlaylistEntry>, playlistId: String)
    fun addToQueue(entries: List<YouTubePlaylistEntry>, playlistId: String)
}

internal class YouTubePlaylistBrowserController(
    private val pageSourceProvider: () -> YouTubePlaylistPageSource,
    private val cache: YouTubePlaylistCache = InMemoryYouTubePlaylistCache(),
    private val pageSize: Int = 50,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val playbackPreloadLimit: Int = 300,
    /**
     * Shared cross-provider resolver (see CrossProviderTrackFallback): takes the row's item and
     * returns a playable same-song substitute from another enabled provider, or null.
     */
    private val alternateResolver: (suspend (SearchResultItem) -> SearchResultItem?)? = null
) {
    private val _state = MutableStateFlow(YouTubePlaylistUiState())
    val state: StateFlow<YouTubePlaylistUiState> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var playback: YouTubePlaylistPlayback? = null
    private var link: YouTubePlaylistLink? = null
    private var loadJob: Job? = null
    private var prepareJob: Job? = null
    private var nextPageStart = 1
    private var lastRequestedPageStart = 1
    private var loadToken = 0L

    // Main-confined (launched from the browser scope): rows ask for one resolution each and
    // duplicates are dropped here before the shared resolver's own single-flight sees them.
    private val resolvingAlternateKeys = HashSet<String>()

    fun open(
        link: YouTubePlaylistLink,
        scope: CoroutineScope,
        playback: YouTubePlaylistPlayback
    ) {
        loadJob?.cancel()
        prepareJob?.cancel()
        loadToken++
        this.link = link
        this.scope = scope
        this.playback = playback

        val cached = cache.get(link.playlistId)
        val isFreshCache = cached != null &&
            (nowMillis() - cached.savedAtMillis) < CACHE_FRESH_MS
        nextPageStart = cached?.nextPageStart ?: 1
        lastRequestedPageStart = 1
        _state.value = YouTubePlaylistUiState(
            isOpen = true,
            playlistId = link.playlistId,
            title = cached?.details?.title.orEmpty(),
            channel = cached?.details?.channel.orEmpty(),
            description = cached?.details?.description.orEmpty(),
            thumbnailUrl = cached?.details?.thumbnailUrl.orEmpty(),
            providerLabel = cached?.details?.providerLabel ?: link.providerLabel,
            totalTrackCount = cached?.details?.trackCount ?: 0,
            lastUpdatedEpochSeconds = cached?.details?.lastUpdatedEpochSeconds ?: 0L,
            entries = cached?.entries.orEmpty(),
            highlightVideoId = link.videoId,
            isInitialLoading = cached == null,
            isRefreshing = cached != null && !isFreshCache,
            hasMore = cached?.hasMore ?: true,
            isEmpty = cached != null && cached.entries.isEmpty() && !cached.hasMore,
            isShowingCachedData = cached != null
        )
        if (!isFreshCache) {
            startLoad(pageStart = 1, isRefresh = true)
        }
    }

    fun close() {
        loadJob?.cancel()
        prepareJob?.cancel()
        loadJob = null
        prepareJob = null
        loadToken++
        resolvingAlternateKeys.clear()
        link = null
        scope = null
        playback = null
        _state.value = YouTubePlaylistUiState()
    }

    fun retry() {
        val current = _state.value
        if (!current.isOpen) return
        val pageStart = lastRequestedPageStart
        startLoad(
            pageStart = pageStart,
            isRefresh = pageStart <= 1 || current.entries.isEmpty()
        )
    }

    fun loadMore() {
        val current = _state.value
        if (!current.isOpen || !current.hasMore) return
        if (current.isInitialLoading || current.isRefreshing || current.isLoadingMore) return
        if (current.isPreparingPlayback || current.entries.isEmpty()) return
        startLoad(pageStart = nextPageStart, isRefresh = false)
    }

    fun setFilter(query: String) {
        _state.update { it.copy(filterQuery = query) }
    }

    fun playAll() = prepareAndPlay(shuffle = false)

    fun shuffle() = prepareAndPlay(shuffle = true)

    fun addToQueue() {
        val current = _state.value
        if (!current.isOpen || current.availableEntries.isEmpty()) return
        playback?.addToQueue(current.availableEntries, current.playlistId)
    }

    fun addEntryToQueue(entry: YouTubePlaylistEntry) {
        val current = _state.value
        if (!current.isOpen || !entry.isPlayable) return
        playback?.addToQueue(listOf(entry), current.playlistId)
    }

    fun playEntry(entry: YouTubePlaylistEntry) {
        val current = _state.value
        if (!current.isOpen || !entry.isPlayable) return
        playback?.playEntry(entry, current.availableEntries, current.playlistId)
    }

    /**
     * Resolves ONE unavailable row on demand (called when the row becomes visible) through the
     * shared cross-provider resolver. Never resolves the whole playlist; the resolver bounds
     * concurrency and caches both hits and misses.
     */
    fun resolveEntry(entry: YouTubePlaylistEntry) {
        val scope = scope ?: return
        val resolver = alternateResolver ?: return
        if (entry.isAvailable || entry.alternate != null) return
        if (entry.track.isLive || entry.track.isUpcoming) return
        if (!resolvingAlternateKeys.add(entry.stableKey)) return
        scope.launch {
            try {
                val alternate = resolveAlternateForEntry(entry, resolver)
                if (alternate != null && _state.value.isOpen) {
                    _state.update { state ->
                        state.copy(
                            entries = state.entries.map { row ->
                                if (row.stableKey == entry.stableKey) row.copy(alternate = alternate) else row
                            }
                        )
                    }
                }
            } finally {
                resolvingAlternateKeys.remove(entry.stableKey)
            }
        }
    }

    private suspend fun resolveAlternateForEntry(
        entry: YouTubePlaylistEntry,
        resolver: suspend (SearchResultItem) -> SearchResultItem?
    ): YouTubePlaylistAlternateMatch? {
        val enabledIds = MusicApiService.getEnabledExtensionIds()
        if (enabledIds.isEmpty()) return null
        val canResolve = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        val item = UnifiedTrackCandidateStore
            .toSearchResultItemAndCandidate(entry.track, canResolve)
            .first
        val alternate = resolver(item) ?: return null
        return YouTubePlaylistAlternateMatch(playableItem = alternate)
    }

    private fun startLoad(pageStart: Int, isRefresh: Boolean) {
        val scope = scope ?: return
        val link = link ?: return
        if (loadJob?.isActive == true) return
        lastRequestedPageStart = pageStart
        val token = ++loadToken
        loadJob = scope.launch {
            _state.update {
                it.copy(
                    isInitialLoading = it.entries.isEmpty(),
                    isRefreshing = isRefresh && it.entries.isNotEmpty(),
                    isLoadingMore = !isRefresh && it.entries.isNotEmpty(),
                    errorMessage = null,
                    canRetry = false
                )
            }
            try {
                when (val result = pageSourceProvider().loadPage(link, pageStart, pageSize)) {
                    is YouTubePlaylistLoadResult.Success -> applyPage(result.page, isRefresh, token)
                    is YouTubePlaylistLoadResult.Failure -> if (token == loadToken) {
                        _state.update {
                            it.copy(errorMessage = result.message, canRetry = result.isTransient)
                        }
                    }
                    YouTubePlaylistLoadResult.Cancelled -> Unit
                }
            } finally {
                if (token == loadToken) {
                    _state.update {
                        it.copy(isInitialLoading = false, isRefreshing = false, isLoadingMore = false)
                    }
                }
            }
        }
    }

    private fun applyPage(page: YouTubePlaylistPage, isRefresh: Boolean, token: Long) {
        if (token != loadToken) return
        val current = _state.value
        val merged = (if (isRefresh) page.entries else current.entries + page.entries)
            .distinctBy { it.stableKey }
            .sortedBy { it.position }
        nextPageStart = page.pageStart + pageSize
        val details = YouTubePlaylistDetails(
            playlistId = current.playlistId.ifBlank { page.details.playlistId },
            title = page.details.title.ifBlank { current.title },
            channel = page.details.channel.ifBlank { current.channel },
            description = page.details.description.ifBlank { current.description },
            thumbnailUrl = page.details.thumbnailUrl.ifBlank { current.thumbnailUrl },
            trackCount = page.details.trackCount.takeIf { it > 0 } ?: current.totalTrackCount,
            lastUpdatedEpochSeconds = page.details.lastUpdatedEpochSeconds.takeIf { it > 0 }
                ?: current.lastUpdatedEpochSeconds,
            providerLabel = page.details.providerLabel.ifBlank { current.providerLabel }
        )
        _state.value = current.copy(
            title = details.title,
            channel = details.channel,
            description = details.description,
            thumbnailUrl = details.thumbnailUrl,
            providerLabel = details.providerLabel,
            totalTrackCount = details.trackCount,
            lastUpdatedEpochSeconds = details.lastUpdatedEpochSeconds,
            entries = merged,
            hasMore = page.hasMore,
            isEmpty = page.isEmpty && merged.isEmpty(),
            isShowingCachedData = false,
            errorMessage = null,
            canRetry = false
        )
        cache.put(
            YouTubePlaylistSnapshot(
                details = details,
                entries = merged,
                nextPageStart = nextPageStart,
                hasMore = page.hasMore,
                savedAtMillis = nowMillis()
            )
        )
    }

    private fun prepareAndPlay(shuffle: Boolean) {
        val scope = scope ?: return
        val playback = playback ?: return
        val link = link ?: return
        if (_state.value.isPreparingPlayback) return
        loadJob?.cancel()
        prepareJob?.cancel()
        prepareJob = scope.launch {
            _state.update { it.copy(isPreparingPlayback = true, errorMessage = null, canRetry = false) }
            val token = loadToken
            try {
                // Bound how much a "play all" pulls in; the browser itself stays page-by-page.
                while (_state.value.isOpen && _state.value.hasMore &&
                    _state.value.entries.size < playbackPreloadLimit
                ) {
                    when (val result = pageSourceProvider().loadPage(link, nextPageStart, pageSize)) {
                        is YouTubePlaylistLoadResult.Success -> applyPage(result.page, isRefresh = false, token = token)
                        is YouTubePlaylistLoadResult.Failure -> break
                        YouTubePlaylistLoadResult.Cancelled -> break
                    }
                }
                if (!_state.value.isOpen) return@launch
                val available = _state.value.availableEntries
                if (available.isEmpty()) {
                    _state.update {
                        it.copy(
                            errorMessage = "No playable tracks in this playlist",
                            canRetry = false
                        )
                    }
                } else if (shuffle) {
                    playback.shuffle(available, link.playlistId)
                } else {
                    playback.playAll(available, link.playlistId)
                }
            } finally {
                if (_state.value.isOpen) {
                    _state.update { it.copy(isPreparingPlayback = false) }
                }
            }
        }
    }

    private companion object {
        const val CACHE_FRESH_MS = 5 * 60 * 1000L
    }
}
