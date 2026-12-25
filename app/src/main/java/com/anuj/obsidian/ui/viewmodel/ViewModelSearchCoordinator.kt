package com.anuj.obsidian.ui.viewmodel

import android.widget.Toast
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.SpotiFlacModule
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.controller.QueueController
import com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Max concurrent stream resolutions when queueing a whole album. Matches the lowest device tier's
 * OkHttp per-host limit (3) so bounded parallelism never queues behind itself on a POTATO device.
 */
private const val QUEUE_ALBUM_RESOLVE_CONCURRENCY = 3

internal class ViewModelSearchCoordinator(
    private val viewModelScope: CoroutineScope,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val queueController: QueueController,
    private val searchPlaybackCoordinator: SearchPlaybackCoordinator,
    private val settingsFlow: StateFlow<AppSettings>,
    private val tracksFlow: StateFlow<List<DownloadedTrack>>,
    private val allExtensionsFlow: StateFlow<List<ExtensionItem>>,
    private val playerStateFlow: MutableStateFlow<PlayerState>,
    private val currentPositionSecondsFlow: MutableStateFlow<Float>,
    private val currentTrackLyricsFlow: MutableStateFlow<String>,
    private val isFetchingLyricsFlow: MutableStateFlow<Boolean>,
    private val urlOrSearchQueryFlow: MutableStateFlow<String>,
    private val isSearchingFlow: MutableStateFlow<Boolean>,
    private val searchResultsFlow: MutableStateFlow<List<SearchResultItem>>,
    private val onlineSearchSuggestionsFlow: MutableStateFlow<List<String>>,
    private val trendingChartsFlow: MutableStateFlow<List<TrendingChart>>,
    private val selectedChartIdFlow: MutableStateFlow<String>,
    private val isChartsLoadingFlow: MutableStateFlow<Boolean>,
    private val trendingInIndiaFlow: MutableStateFlow<List<SearchResultItem>>,
    private val featuredThisWeekFlow: MutableStateFlow<List<SearchResultItem>>,
    private val recentOnlinePlayedTracksFlow: MutableStateFlow<List<DownloadedTrack>>,
    private val playbackErrorMessageFlow: MutableStateFlow<String?>,
    private val latestUiPlaybackEpoch: AtomicLong,
    private val findDownloadedTrack: (SearchResultItem) -> DownloadedTrack?,
    private val playTrack: (DownloadedTrack) -> Unit,
    private val playTrackRadio: (DownloadedTrack) -> Unit,
    private val showFullPlayer: (Boolean) -> Unit,
    private val loadLyricsForTrack: (DownloadedTrack) -> Unit,
    private val syncPlayerState: () -> Unit,
    private val showToast: (String, Int) -> Unit,
    private val isChartFresh: (String) -> Boolean = { true },
    private val markChartRefreshed: (String) -> Unit = {}
) {
    private var defaultOnlineSuggestions: List<String> = emptyList()
    private var searchDebounceJob: Job? = null
    private var suggestionDebounceJob: Job? = null
    private var currentSearchJob: Job? = null
    private var currentPlaybackResolveJob: Job? = null
    private var chartLoadJob: Job? = null
    private val searchRequestSeq = AtomicLong(0L)
    private val chartRequestSeq = AtomicLong(0L)

    fun setDefaultOnlineSuggestions(suggestions: List<String>) {
        defaultOnlineSuggestions = suggestions
    }

    fun onQueryChanged(query: String) {
        urlOrSearchQueryFlow.value = query
        searchDebounceJob?.cancel()
        suggestionDebounceJob?.cancel()

        val trimmed = query.trim()
        if (trimmed.length >= 2) {
            val isOfflineOrNoNet = settingsFlow.value.offlineMode ||
                !NetworkReachabilityObserver.isNetworkAvailable

            // Keep typing 60/120fps on main thread: move library suggestion scan off Main onto Default
            suggestionDebounceJob = viewModelScope.launch {
                delay(60L)
                val localMatches = withContext(Dispatchers.Default) {
                    tracksFlow.value
                        .asSequence()
                        .filter { it.title.contains(trimmed, ignoreCase = true) || it.artist.contains(trimmed, ignoreCase = true) }
                        .map { "${it.artist} - ${it.title}" }
                        .distinct()
                        .take(4)
                        .toList()
                }
                if (urlOrSearchQueryFlow.value.trim() != trimmed) return@launch
                if (localMatches.isNotEmpty()) {
                    onlineSearchSuggestionsFlow.value = localMatches
                }
                if (isOfflineOrNoNet) return@launch

                delay(180L)
                if (urlOrSearchQueryFlow.value.trim() != trimmed) return@launch
                val remoteSuggestions = withContext(Dispatchers.IO) {
                    com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.fetchLiveSearchSuggestions(trimmed) }.getOrDefault(emptyList())
                }
                if (urlOrSearchQueryFlow.value.trim() == trimmed) {
                    onlineSearchSuggestionsFlow.value = (localMatches + remoteSuggestions).distinct().take(8)
                }
            }

            if (!isOfflineOrNoNet) {
                isSearchingFlow.value = true
                searchDebounceJob = viewModelScope.launch {
                    delay(380L)
                    if (urlOrSearchQueryFlow.value.trim() == trimmed) {
                        performSearchOrExtract(saveHistory = false)
                    }
                }
            } else {
                currentSearchJob?.cancel()
                isSearchingFlow.value = false
            }
        } else if (trimmed.isEmpty()) {
            currentSearchJob?.cancel()
            isSearchingFlow.value = false
            searchResultsFlow.value = emptyList()
            onlineSearchSuggestionsFlow.value = defaultOnlineSuggestions
        } else {
            currentSearchJob?.cancel()
            isSearchingFlow.value = false
            onlineSearchSuggestionsFlow.value = defaultOnlineSuggestions.filter {
                it.contains(trimmed, ignoreCase = true)
            }.ifEmpty { defaultOnlineSuggestions }
        }
    }

    fun clearSearch() {
        searchRequestSeq.incrementAndGet()
        searchDebounceJob?.cancel()
        suggestionDebounceJob?.cancel()
        currentSearchJob?.cancel()
        isSearchingFlow.value = false
        urlOrSearchQueryFlow.value = ""
        searchResultsFlow.value = emptyList()
        onlineSearchSuggestionsFlow.value = defaultOnlineSuggestions
    }

    fun performSearchOrExtract(saveHistory: Boolean = true) {
        val query = urlOrSearchQueryFlow.value.trim()
        if (query.isBlank()) {
            isSearchingFlow.value = false
            searchResultsFlow.value = emptyList()
            return
        }

        searchDebounceJob?.cancel()
        currentSearchJob?.cancel()
        val requestSeq = searchRequestSeq.incrementAndGet()
        if (settingsFlow.value.offlineMode || !NetworkReachabilityObserver.isNetworkAvailable) {
            isSearchingFlow.value = false
            if (saveHistory) {
                showToast("Offline mode active — connect to search online", Toast.LENGTH_SHORT)
            }
            return
        }
        currentSearchJob = ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            isSearchingFlow.value = true
            if (saveHistory) {
                onlineSearchSuggestionsFlow.value = emptyList()
            }
            try {
                if (saveHistory) {
                    repository.addSearchHistory(query)
                }
                val availableResults = withContext(Dispatchers.IO) {
                    val results = MusicApiService.searchUnifiedTracks(
                        query,
                        onPartialResults = { partial ->
                            // Progressive emit: catalog hits render immediately;
                            // the merged final list replaces them on arrival.
                            if (searchRequestSeq.get() == requestSeq &&
                                urlOrSearchQueryFlow.value.trim() == query
                            ) {
                                val normalizedPartial = MusicApiService.normalizeItemsPlayability(
                                    partial, MusicApiService.getEnabledExtensionIds()
                                )
                                registerPlayableStreams(normalizedPartial)
                                searchResultsFlow.value = normalizedPartial
                            }
                        }
                    )
                    val enabledIds = MusicApiService.getEnabledExtensionIds()
                    val normalized = MusicApiService.normalizeItemsPlayability(results, enabledIds)
                    registerPlayableStreams(normalized)
                    normalized
                }
                if (searchRequestSeq.get() != requestSeq || urlOrSearchQueryFlow.value.trim() != query) {
                    return@launch
                }
                searchResultsFlow.value = availableResults
                // A pasted link is an explicit "play this" intent: start the top result
                // immediately instead of making the user tap it. Only on explicit searches
                // (saveHistory), never on the debounced as-you-type pass.
                val isLinkQuery = query.startsWith("http://", ignoreCase = true) ||
                    query.startsWith("https://", ignoreCase = true) ||
                    query.startsWith("spotify:", ignoreCase = true) ||
                    query.startsWith("deezer:", ignoreCase = true)
                // Only single songs auto-play: playlist/album links stay a browse-only list.
                val looksLikeCollection = query.contains("playlist", ignoreCase = true) ||
                    query.contains("album", ignoreCase = true) ||
                    query.contains("list=", ignoreCase = true) ||
                    query.contains("/sets/", ignoreCase = true)
                if (saveHistory && isLinkQuery && !looksLikeCollection && availableResults.size == 1) {
                    playSearchResult(availableResults.first(), openFullPlayer = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                ObsidianCrashLogger.logException(e, "ObsidianViewModel.performSearchOrExtract")
            } finally {
                if (searchRequestSeq.get() == requestSeq && urlOrSearchQueryFlow.value.trim() == query) {
                    isSearchingFlow.value = false
                }
            }
        }
    }

    fun registerPlayableStreams(items: List<SearchResultItem>): List<DownloadedTrack> {
        val converted = mutableListOf<DownloadedTrack>()
        items.forEach { item ->
            val primaryUrl = item.streamUrl
                .split(",")
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                ?: ""
            if (primaryUrl.isNotBlank()) {
                searchPlaybackCoordinator.prewarmStreamUrl(item, primaryUrl)
                val track = searchPlaybackCoordinator.convertSearchResultToTrack(item, primaryUrl)
                playerManager.registerDirectStreamUrl(track, primaryUrl)
                converted.add(track)
            }
        }
        return converted
    }

    fun selectChart(chartId: String) {
        selectedChartIdFlow.value = chartId
        // Fast path ONLY when the chart is populated AND its last successful refresh is still fresh.
        val existingTracks = trendingChartsFlow.value.firstOrNull { it.id == chartId }?.tracks.orEmpty()
        val isFresh = isChartFresh(chartId)
        val canUseNetwork = !settingsFlow.value.offlineMode && NetworkReachabilityObserver.isNetworkAvailable
        if (!ChartRefreshPolicy.shouldFetch(existingTracks.size, isFresh, !canUseNetwork)) {
            isChartsLoadingFlow.value = false
            return
        }
        val needsForceNetwork = !isFresh
        chartLoadJob?.cancel()
        val chartReqSeq = chartRequestSeq.incrementAndGet()
        chartLoadJob = ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            // Keep already-published tracks on screen while a stale chart revalidates.
            isChartsLoadingFlow.value = existingTracks.isEmpty()
            try {
                val normalizedChartTracks = withContext(Dispatchers.IO) {
                    val tracksForChart = com.anuj.obsidian.util.runCatchingCancellable {
                        MusicApiService.fetchLiveTrendingChart(chartId, forceRefresh = needsForceNetwork)
                    }.getOrDefault(emptyList())
                    val enabledIds = MusicApiService.getEnabledExtensionIds()
                    val normalized = MusicApiService.normalizeItemsPlayability(tracksForChart, enabledIds)
                    if (normalized.isNotEmpty()) {
                        registerPlayableStreams(normalized)
                    }
                    normalized
                }
                if (chartRequestSeq.get() != chartReqSeq) {
                    return@launch
                }
                if (normalizedChartTracks.isNotEmpty()) {
                    markChartRefreshed(chartId)
                    if (chartId == "india_top_50" && (trendingInIndiaFlow.value.isEmpty() || needsForceNetwork)) {
                        trendingInIndiaFlow.value = normalizedChartTracks.take(16)
                    }
                    trendingChartsFlow.update { list ->
                        list.map { if (it.id == chartId) it.copy(tracks = normalizedChartTracks) else it }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.w("ObsidianViewModel", "loadTrendingChart failed: ${e.message}")
            } finally {
                if (chartRequestSeq.get() == chartReqSeq && selectedChartIdFlow.value == chartId) {
                    isChartsLoadingFlow.value = false
                }
            }
        }
    }

    fun playSearchResult(item: SearchResultItem, openFullPlayer: Boolean = false) {
        currentPlaybackResolveJob?.cancel()
        val localMatch = findDownloadedTrack(item)?.takeIf { it.hasPlayableSource() }
        if (localMatch != null) {
            android.util.Log.i("ObsidianApi", "playSearchResult('${item.title}'): playing existing local file")
            playTrack(localMatch)
            if (openFullPlayer) {
                showFullPlayer(true)
            }
            return
        }

        val extSnapshot = allExtensionsFlow.value
        val enabledIds = if (extSnapshot.isEmpty()) {
            setOf("jiosaavn", "soundcloud", "ytmusic-spotiflac")
        } else {
            extSnapshot.filter { it.isEnabled && it.isInstalled }.map { it.id.lowercase() }.toSet()
        }
        val hasPlayableProvider = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        if (item.isMetadataOnly && item.streamUrl.isBlank() && !hasPlayableProvider) {
            android.util.Log.w("ObsidianApi", "playSearchResult('${item.title}'): blocked — streamUrl=EMPTY (metadata-only from ${item.provider})")
            playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
            playbackErrorMessageFlow.value = "No playable stream from this source"
            showToast("No playable stream from this source", Toast.LENGTH_SHORT)
            return
        }

        val requestEpoch = latestUiPlaybackEpoch.incrementAndGet()
        val hasImmediateStream = item.hasPlayableStream()
        if (hasImmediateStream) {
            val previewTrack = searchPlaybackCoordinator.convertSearchResultToTrack(item, item.streamUrl)
            currentPositionSecondsFlow.value = 0f
            currentTrackLyricsFlow.value = ""
            isFetchingLyricsFlow.value = false
            playerStateFlow.update {
                it.copy(
                    currentTrack = previewTrack,
                    durationSeconds = previewTrack.durationSeconds,
                    isPlaying = true,
                    loadingType = PlaybackLoadingType.NETWORK_BUFFERING
                )
            }
            if (openFullPlayer) {
                showFullPlayer(true)
            }
        } else {
            playerStateFlow.update {
                it.copy(loadingType = PlaybackLoadingType.NETWORK_BUFFERING)
            }
        }

        currentPlaybackResolveJob = ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            val streamUrl = withContext(Dispatchers.IO) {
                searchPlaybackCoordinator.resolveStreamUrl(item) ?: ""
            }
            if (latestUiPlaybackEpoch.get() != requestEpoch) {
                android.util.Log.d("ObsidianApi", "playSearchResult('${item.title}'): ignoring stale callback (epoch=$requestEpoch vs current=${latestUiPlaybackEpoch.get()})")
                return@launch
            }
            if (streamUrl.isBlank()) {
                android.util.Log.w("ObsidianApi", "playSearchResult('${item.title}'): blocked after resolve — streamUrl=EMPTY")
                if (!hasPlayableProvider) {
                    searchResultsFlow.update { list ->
                        list.map { if (it.id == item.id) it.copy(isMetadataOnly = true) else it }
                    }
                }
                val errDetail = searchPlaybackCoordinator.lastResolutionError
                    ?.takeIf { it.isNotBlank() }
                    ?: "No playable stream from this source"
                playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                playbackErrorMessageFlow.value = errDetail
                showToast(errDetail, Toast.LENGTH_SHORT)
                return@launch
            }
            android.util.Log.i("ObsidianApi", "playSearchResult('${item.title}'): streamUrl=SET, starting playback")
            if (item.streamUrl.isBlank() || item.isMetadataOnly) {
                searchResultsFlow.update { list ->
                    list.map { if (it.id == item.id) it.copy(streamUrl = streamUrl, isMetadataOnly = false) else it }
                }
            }
            val track = searchPlaybackCoordinator.convertSearchResultToTrack(item, streamUrl)
            playerManager.registerDirectStreamUrl(track, streamUrl)
            recentOnlinePlayedTracksFlow.update { current ->
                (listOf(track) + current)
                    .distinctBy { "${it.title.lowercase().trim()}::${it.artist.lowercase().trim()}" }
                    .take(20)
            }

            if (!hasImmediateStream) {
                currentPositionSecondsFlow.value = 0f
                currentTrackLyricsFlow.value = ""
                isFetchingLyricsFlow.value = false
                playerStateFlow.update {
                    it.copy(
                        currentTrack = track,
                        durationSeconds = track.durationSeconds,
                        isPlaying = true,
                        loadingType = PlaybackLoadingType.NETWORK_BUFFERING
                    )
                }
                if (openFullPlayer) {
                    showFullPlayer(true)
                }
            }

            // Spotify/YouTube-style: start a fresh radio around the tapped song so Up Next is
            // recommendations built from the latest history, not the raw search/chart list.
            playTrackRadio(track)
            loadLyricsForTrack(track)
            syncPlayerState()
        }
    }

    fun addSearchResultToQueue(item: SearchResultItem) {
        val extSnapshot = allExtensionsFlow.value
        val enabledIds = if (extSnapshot.isEmpty()) setOf("jiosaavn", "soundcloud", "ytmusic-spotiflac") else extSnapshot.filter { it.isEnabled && it.isInstalled }.map { it.id.lowercase() }.toSet()
        val hasPlayableProvider = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        if (item.isMetadataOnly && item.streamUrl.isBlank() && !hasPlayableProvider) {
            showToast("No playable stream from this source", Toast.LENGTH_SHORT)
            return
        }
        // Fast path: enqueue instantly with the best already-known URL and
        // upgrade the registered stream in the background. The old flow
        // awaited full provider resolution (seconds of probing) before the
        // track even entered the queue, so taps felt dead.
        val immediateUrl = searchPlaybackCoordinator.immediateStreamUrl(item)
        if (!immediateUrl.isNullOrBlank()) {
            val track = searchPlaybackCoordinator.convertSearchResultToTrack(item, immediateUrl)
            playerManager.registerDirectStreamUrl(track, immediateUrl)
            queueController.addToQueueEnd(track)
            syncPlayerState()
            showToast("Added to queue", Toast.LENGTH_SHORT)
            ObsidianApplication.applicationScope.launch(Dispatchers.IO) {
                val upgraded = searchPlaybackCoordinator.resolveStreamUrl(item)
                if (!upgraded.isNullOrBlank() && upgraded != immediateUrl) {
                    playerManager.registerDirectStreamUrl(track, upgraded)
                }
            }
            return
        }
        ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            val streamUrl = withContext(Dispatchers.IO) {
                searchPlaybackCoordinator.resolveStreamUrl(item)
            }
            if (streamUrl.isNullOrBlank()) {
                val errDetail = searchPlaybackCoordinator.lastResolutionError
                    ?.takeIf { it.isNotBlank() }
                    ?: "No playable stream from this source"
                showToast(errDetail, Toast.LENGTH_SHORT)
                return@launch
            }
            val track = searchPlaybackCoordinator.convertSearchResultToTrack(item, streamUrl)
            playerManager.registerDirectStreamUrl(track, streamUrl)
            queueController.addToQueueEnd(track)
            syncPlayerState()
            showToast("Added to queue", Toast.LENGTH_SHORT)
        }
    }

    fun queueAlbum(items: List<SearchResultItem>) {
        val playableCandidates = items.filter {
            it.hasPlayableStream() || it.title.isNotBlank()
        }
        if (playableCandidates.isEmpty()) return
        ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            var addedCount = 0
            // Resolve up to QUEUE_ALBUM_RESOLVE_CONCURRENCY streams at once, but await and enqueue
            // strictly in list order so queue order, toasts, and cancellation semantics are unchanged.
            coroutineScope {
                val resolveSlots = Semaphore(QUEUE_ALBUM_RESOLVE_CONCURRENCY)
                val resolutions = playableCandidates.map { item ->
                    async(Dispatchers.IO) {
                        resolveSlots.withPermit { searchPlaybackCoordinator.resolveStreamUrl(item) }
                    }
                }
                resolutions.forEachIndexed { index, resolution ->
                    val streamUrl = resolution.await()
                    if (!streamUrl.isNullOrBlank()) {
                        val track = searchPlaybackCoordinator.convertSearchResultToTrack(playableCandidates[index], streamUrl)
                        playerManager.registerDirectStreamUrl(track, streamUrl)
                        queueController.addToQueueEnd(track)
                        addedCount++
                    }
                }
            }
            if (addedCount > 0) {
                syncPlayerState()
                showToast("Added $addedCount tracks to queue", Toast.LENGTH_SHORT)
            } else {
                showToast("No playable streams found in collection", Toast.LENGTH_SHORT)
            }
        }
    }

    fun playWholePlaylist(items: List<SearchResultItem>, shuffle: Boolean = false) {
        if (items.isEmpty()) return
        val playableItems = items.filter {
            it.hasPlayableStream() || it.title.isNotBlank()
        }
        if (playableItems.isEmpty()) {
            playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
            playbackErrorMessageFlow.value = "No playable tracks found in playlist"
            return
        }

        currentPlaybackResolveJob?.cancel()
        val candidates = if (shuffle) {
            com.anuj.obsidian.ui.player.SmartShuffleAlgorithms.shuffledUniform(playableItems)
        } else {
            playableItems
        }
        val requestEpoch = latestUiPlaybackEpoch.incrementAndGet()
        playerStateFlow.update { it.copy(loadingType = PlaybackLoadingType.NETWORK_BUFFERING) }

        currentPlaybackResolveJob = ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            var firstPlayableIdx = -1
            var firstTrack: DownloadedTrack? = null
            var firstStream = ""

            withContext(Dispatchers.IO) {
                for ((idx, item) in candidates.withIndex()) {
                    if (latestUiPlaybackEpoch.get() != requestEpoch) break
                    val primaryUrl = item.streamUrl.split(",")
                        .map { it.trim() }
                        .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                        ?: com.anuj.obsidian.util.runCatchingCancellable { searchPlaybackCoordinator.resolveStreamUrl(item) }.getOrNull().orEmpty()
                    if (primaryUrl.isNotBlank()) {
                        val resolvedTrack = searchPlaybackCoordinator.convertSearchResultToTrack(item, primaryUrl)
                        playerManager.registerDirectStreamUrl(resolvedTrack, primaryUrl)
                        firstTrack = resolvedTrack
                        firstStream = primaryUrl
                        firstPlayableIdx = idx
                        break
                    }
                }
            }

            if (latestUiPlaybackEpoch.get() != requestEpoch) {
                return@launch
            }

            val starter = firstTrack
            if (starter == null || firstStream.isBlank()) {
                playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                playbackErrorMessageFlow.value = "No verified stream found for these tracks"
                showToast("No verified stream found for these tracks", Toast.LENGTH_SHORT)
                return@launch
            }

            val remainingTracks = candidates.drop(firstPlayableIdx + 1).map { res ->
                val direct = res.streamUrl.split(",")
                    .map { it.trim() }
                    .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                    ?: ""
                val track = searchPlaybackCoordinator.convertSearchResultToTrack(res, direct)
                if (direct.isNotBlank()) {
                    playerManager.registerDirectStreamUrl(track, direct)
                }
                track
            }
            val fullContext = listOf(starter) + remainingTracks

            showFullPlayer(true)
            playerManager.playTrack(
                track = starter,
                directStreamUrl = firstStream,
                contextTracks = fullContext,
                sourceType = PlaybackSourceType.SEARCH,
                sourceId = "playlist_${System.currentTimeMillis()}"
            )
            queueController.clearExplicitQueue()
            remainingTracks.forEach { queueController.addToQueueEnd(it) }
            syncPlayerState()
            showToast("Playing playlist (${fullContext.size} tracks)", Toast.LENGTH_SHORT)
        }
    }

    fun importAndPlayPlaylistUrl(url: String, shuffle: Boolean = false) {
        val clean = url.trim()
        if (clean.isBlank()) return
        val youtubePlaylistLink = com.anuj.obsidian.data.remote.YouTubePlaylistLinks.parse(clean)
        if (youtubePlaylistLink != null) {
            // YouTube playlists open the in-app browser instead of touching playback:
            // opening must never clear the queue, replace the current song, or start audio.
            val ytEngine = if (ObsidianApplication.isInitialized) {
                com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(ObsidianApplication.instance)
            } else null
            YouTubePlaylistBrowser.open(
                link = youtubePlaylistLink,
                scope = viewModelScope,
                pageSource = if (ytEngine != null) {
                    com.anuj.obsidian.data.remote.youtubeplaylist.YtDlpYouTubePlaylistPageSource(ytEngine)
                } else {
                    com.anuj.obsidian.data.remote.youtubeplaylist.UnavailableYouTubePlaylistPageSource
                },
                playback = com.anuj.obsidian.ui.controller.YouTubePlaylistPlaybackBridge(
                    scope = viewModelScope,
                    searchPlaybackCoordinator = searchPlaybackCoordinator,
                    playerManager = playerManager,
                    queueController = queueController,
                    playWholePlaylist = { items, shuffleItems -> playWholePlaylist(items, shuffleItems) },
                    queueAlbum = { items -> queueAlbum(items) },
                    showFullPlayer = { visible -> showFullPlayer(visible) },
                    syncPlayerState = { syncPlayerState() },
                    showToast = { message -> showToast(message, Toast.LENGTH_SHORT) }
                ),
                // One shared cross-provider resolver for browsing AND playback; rows call it
                // on demand, it bounds concurrency and caches hits and misses.
                alternateResolver = { item ->
                    com.anuj.obsidian.data.remote.unified.CrossProviderTrackFallback
                        .findAlternateSource(item)
                        ?.item
                }
            )
            return
        }
        searchDebounceJob?.cancel()
        currentSearchJob?.cancel()
        val requestSeq = searchRequestSeq.incrementAndGet()
        isSearchingFlow.value = true
        urlOrSearchQueryFlow.value = clean
        currentSearchJob = ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            try {
                val results = withContext(Dispatchers.IO) {
                    SpotiFlacModule.extractLink(clean).ifEmpty {
                        MusicApiService.resolveSpotifyAlbumOrPlaylistTracks(clean)
                    }
                }
                if (searchRequestSeq.get() != requestSeq) {
                    return@launch
                }
                val enabledIds = MusicApiService.getEnabledExtensionIds()
                val normalized = MusicApiService.normalizeItemsPlayability(results, enabledIds)
                searchResultsFlow.value = normalized
                if (normalized.isNotEmpty()) {
                    playWholePlaylist(normalized, shuffle = shuffle)
                } else {
                    playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                    playbackErrorMessageFlow.value = "Could not extract tracks from link"
                    showToast("Could not extract tracks from link", Toast.LENGTH_LONG)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ObsidianCrashLogger.logException(e, "importAndPlayPlaylistUrl")
                showToast("Error loading playlist: ${e.message}", Toast.LENGTH_SHORT)
            } finally {
                if (searchRequestSeq.get() == requestSeq) {
                    isSearchingFlow.value = false
                }
            }
        }
    }

    fun startArtistRadio(artistName: String, seedTitle: String = "") {
        ObsidianApplication.applicationScope.launch(Dispatchers.Main) {
            val query = "$artistName $seedTitle".trim()
            val rawResults = withContext(Dispatchers.IO) {
                com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchUnifiedTracks(query) }.getOrDefault(emptyList())
            }
            val directPlayable = rawResults.filter {
                it.streamUrl.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.streamUrl)
            }
            val results = directPlayable.ifEmpty { rawResults.filter { !it.isMetadataOnly } }
            val firstResult = results.firstOrNull()
            if (firstResult != null) {
                playSearchResult(firstResult, openFullPlayer = true)
                results.drop(1).take(15).forEach { addSearchResultToQueue(it) }
            }
        }
    }
}

/**
 * Freshness gate for chart selection: a populated chart is only skipped while its last
 * successful refresh is fresh; stale charts revalidate even when old tracks are on screen.
 */
internal object ChartRefreshPolicy {
    fun shouldFetch(existingTrackCount: Int, isFresh: Boolean, offlineOrNoNetwork: Boolean): Boolean =
        !offlineOrNoNetwork && (existingTrackCount == 0 || !isFresh)
}
