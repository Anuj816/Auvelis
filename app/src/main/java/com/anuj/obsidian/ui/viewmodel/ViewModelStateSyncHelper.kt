package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.AuthoritativePlaybackState
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.data.remote.lyrics.LyricsMatchVerifier
import com.anuj.obsidian.data.remote.lyrics.LyricsMetadataNormalizer
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.repository.RecommendationEngine
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.VisualizerFadeController
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates player callbacks, authoritative state synchronization, lyrics loading,
 * session snapshot persistence, and startup/settings binding for [com.anuj.obsidian.ui.ObsidianViewModel].
 */
internal class ViewModelStateSyncHelper(
    private val application: Application,
    private val scope: CoroutineScope,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val tracksFlow: StateFlow<List<DownloadedTrack>>,
    private val rawCoalescedTracksFlow: StateFlow<List<DownloadedTrack>>,
    private val favoriteOverridesFlow: MutableStateFlow<FavoriteOverrideLookup>,
    private val recentlyPlayedPersistentFlow: StateFlow<List<DownloadedTrack>>,
    private val recommendedForYouFlow: StateFlow<List<DownloadedTrack>>,
    private val settingsFlow: StateFlow<AppSettings>,
    private val playerStateFlow: MutableStateFlow<PlayerState>,
    private val currentPositionSecondsFlow: MutableStateFlow<Float>,
    private val previousTrackFlow: MutableStateFlow<DownloadedTrack?>,
    private val nextTrackFlow: MutableStateFlow<DownloadedTrack?>,
    private val playbackSequenceFlow: MutableStateFlow<List<DownloadedTrack>>,
    private val isFetchingLyricsFlow: MutableStateFlow<Boolean>,
    private val currentTrackLyricsFlow: MutableStateFlow<String>,
    private val lyricsStatusHintFlow: MutableStateFlow<String?>,
    private val lyricsAlternativesFlow: MutableStateFlow<List<LyricsLanguageOption>>,
    private val selectedLyricsAlternativeIndexFlow: MutableStateFlow<Int>,
    private val playbackErrorMessageFlow: MutableStateFlow<String?>,
    private val visualizerFadeOpacityFlow: StateFlow<Float>,
    private val visualizerFadeModeFlow: StateFlow<VisualizerFadeController.FadeMode>,
    private val isFullPlayerVisibleFlow: StateFlow<Boolean>,
    private val isLyricsVisibleFlow: StateFlow<Boolean>,
    private val isTagInspectorVisibleFlow: StateFlow<Boolean>,
    private val tagInspectorTrackFlow: MutableStateFlow<DownloadedTrack?>,
    private val trendingChartsFlow: StateFlow<List<TrendingChart>>,
    private val selectedChartIdFlow: StateFlow<String>,
    private val trendingInIndiaFlow: StateFlow<List<SearchResultItem>>,
    private val featuredThisWeekFlow: StateFlow<List<SearchResultItem>>,
    private val onlineDailyMixFallbackFlow: StateFlow<List<DownloadedTrack>>,
    private val discoveryCandidatePoolFlow: StateFlow<List<DownloadedTrack>>,
    private val searchPlaybackCoordinator: SearchPlaybackCoordinator,
    private val customReposFlow: MutableStateFlow<Set<String>>,
    private val cancelActiveDiscovery: () -> Unit,
    private val refreshHomeDiscovery: (Boolean) -> Unit,
    private val syncRegistry: (Boolean) -> Unit,
    private val refreshStorageStats: () -> Unit,
    private val showToast: (String, Int) -> Unit
) {
    private var lyricsFetchJob: Job? = null
    private val lyricsLookupGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var lazyTagEnrichJob: Job? = null
    private var persistPlaybackContextJob: Job? = null

    @Volatile private var tracksByIdMap: Map<Long, DownloadedTrack> = emptyMap()
    @Volatile private var tracksByPathMap: Map<String, DownloadedTrack> = emptyMap()
    @Volatile private var latestPlayedSongHistory: List<PlayedSongHistory> = emptyList()
    @Volatile private var cachedOnlineChartTracks: List<DownloadedTrack> = emptyList()

    private var lastSyncedQueueFingerprint: Int = Int.MIN_VALUE
    private var hasSyncedUpcomingCache: Boolean = false
    private var cachedExplicitEntries: List<QueueEntry> = emptyList()
    private var cachedUpcomingEntries: List<QueueEntry> = emptyList()
    private var cachedUpcomingTracks: List<DownloadedTrack> = emptyList()
    private var cachedContextTracks: List<DownloadedTrack> = emptyList()

    private data class PendingFavorite(
        val track: DownloadedTrack,
        val isFavorite: Boolean,
        val generation: Long
    )

    private val favoriteLock = Any()
    private val pendingFavorites = LinkedHashMap<String, PendingFavorite>()
    private var pendingFavoriteGeneration = 0L
    private val emptyFavoriteLookup = FavoriteOverrideLookup { null }

    private var hasCompletedStateSync: Boolean = false
    private var lastSyncQueueRevision: Long = Long.MIN_VALUE
    private var lastSyncPlayingNow: Boolean = false
    private var lastSyncRawTrack: DownloadedTrack? = null
    private var lastSyncPrevTrack: DownloadedTrack? = null
    private var lastSyncNextTrack: DownloadedTrack? = null
    private var lastSyncDurationSec: Int = Int.MIN_VALUE
    private var lastSyncLoadingType: PlaybackLoadingType = PlaybackLoadingType.NONE
    private var lastSyncTracksCount: Int = Int.MIN_VALUE
    private var lastSyncDbFavorite: Boolean? = null
    private var lastSyncRepeatMode: Int = Int.MIN_VALUE
    private var lastSyncSmartShuffle: ShuffleMode = ShuffleMode.OFF
    private var lastSyncAutoplay: AutoplayMode = AutoplayMode.AUTOPLAY_LIBRARY
    private var lastSyncFullPlayer: Boolean = false
    private var lastSyncLyrics: Boolean = false
    private var lastSyncTagInspector: Boolean = false
    private var lastSyncTagInspectorTrack: DownloadedTrack? = null

    private var activeTrackedTrack: DownloadedTrack? = null
    private var activeTrackMaxPosSec: Float = 0f
    private var activeTrackDurationSec: Int = 0
    private var activeTrackTerminalRecorded: Boolean = false

    fun invalidateUpcomingCache() {
        lastSyncedQueueFingerprint = Int.MIN_VALUE
        hasSyncedUpcomingCache = false
        hasCompletedStateSync = false
    }

    fun setPendingFavorites(tracks: List<DownloadedTrack>, isFavorite: Boolean): Long {
        if (tracks.isEmpty()) return -1L
        val lookup = FavoriteTrackLookup(tracks.map { it to isFavorite })
        synchronized(favoriteLock) {
            val generation = ++pendingFavoriteGeneration
            for (track in tracks) {
                val key = favoriteMetaKey(track)
                val iterator = pendingFavorites.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.key == key || favoriteTrackMatches(track, entry.value.track)) {
                        iterator.remove()
                    }
                }
                pendingFavorites[key] = PendingFavorite(track, isFavorite, generation)
            }
            applyFavoriteOverridesToCachedState(lookup)
            publishFavoriteOverridesLocked()
            return generation
        }
    }

    fun clearPendingFavorites(tracks: List<DownloadedTrack>, generation: Long) {
        synchronized(favoriteLock) {
            for (track in tracks) {
                val key = favoriteMetaKey(track)
                val direct = pendingFavorites[key]
                if (direct != null && direct.generation == generation) {
                    pendingFavorites.remove(key)
                }
                if (pendingFavorites.isEmpty()) break
                val iterator = pendingFavorites.entries.iterator()
                while (iterator.hasNext()) {
                    val pending = iterator.next().value
                    if (pending.generation == generation && favoriteTrackMatches(track, pending.track)) {
                        iterator.remove()
                    }
                }
            }
            publishFavoriteOverridesLocked()
        }
    }

    fun pendingFavoriteFor(track: DownloadedTrack): Boolean? {
        synchronized(favoriteLock) {
            pendingFavorites[favoriteMetaKey(track)]?.let { return it.isFavorite }
            for (pending in pendingFavorites.values) {
                if (favoriteTrackMatches(track, pending.track)) return pending.isFavorite
            }
            return null
        }
    }

    fun snapshotPendingFavorites(): FavoriteOverrideLookup {
        val snapshot = synchronized(favoriteLock) {
            if (pendingFavorites.isEmpty()) null else pendingFavorites.values.map { it.track to it.isFavorite }
        }
        return if (snapshot == null) FavoriteOverrideLookup { null } else FavoriteTrackLookup(snapshot)
    }

    fun reconcilePendingFavorites(tracks: List<DownloadedTrack>) {
        synchronized(favoriteLock) {
            if (pendingFavorites.isEmpty()) return
            var removed = false
            val iterator = pendingFavorites.entries.iterator()
            while (iterator.hasNext()) {
                val pending = iterator.next().value
                val persisted = tracks.any { candidate ->
                    candidate.isFavorite == pending.isFavorite && favoriteTrackMatches(candidate, pending.track)
                }
                if (persisted) {
                    iterator.remove()
                    removed = true
                }
            }
            if (removed) publishFavoriteOverridesLocked()
        }
    }

    private fun publishFavoriteOverridesLocked() {
        favoriteOverridesFlow.value = if (pendingFavorites.isEmpty()) {
            emptyFavoriteLookup
        } else {
            FavoriteTrackLookup(pendingFavorites.values.map { it.track to it.isFavorite })
        }
    }

    fun restoreFavoriteCachesAfterRollback(originals: List<Pair<DownloadedTrack, Boolean>>) {
        if (originals.isEmpty()) return
        val lookup = FavoriteTrackLookup(originals)
        synchronized(favoriteLock) {
            applyFavoriteOverridesToCachedState(lookup)
        }
        invalidateUpcomingCache()
    }

    private fun applyFavoriteOverridesToCachedState(lookup: FavoriteOverrideLookup) {
        previousTrackFlow.value = previousTrackFlow.value?.let { patchTrackFavorite(it, lookup) }
        nextTrackFlow.value = nextTrackFlow.value?.let { patchTrackFavorite(it, lookup) }
        tagInspectorTrackFlow.value = tagInspectorTrackFlow.value?.let { patchTrackFavorite(it, lookup) }
        playbackSequenceFlow.value = patchTracksFavorites(playbackSequenceFlow.value, lookup)
        cachedExplicitEntries = patchQueueEntriesFavorites(cachedExplicitEntries, lookup)
        cachedUpcomingEntries = patchQueueEntriesFavorites(cachedUpcomingEntries, lookup)
        cachedUpcomingTracks = patchTracksFavorites(cachedUpcomingTracks, lookup)
        cachedContextTracks = patchTracksFavorites(cachedContextTracks, lookup)
        cachedOnlineChartTracks = patchTracksFavorites(cachedOnlineChartTracks, lookup)
    }

    private fun isSameTrackedTrack(a: DownloadedTrack?, b: DownloadedTrack?): Boolean {
        if (a == null || b == null) return false
        if (a.id > 0L && b.id > 0L && a.id == b.id) return true
        if (a.localFilePath.isNotBlank() && a.localFilePath == b.localFilePath) return true
        return a.title.equals(b.title, ignoreCase = true) && a.artist.equals(b.artist, ignoreCase = true)
    }

    private fun finalizeTrackedTrackOutcome(
        prevTrack: DownloadedTrack?,
        maxReachedSec: Float,
        resolvedDurationSec: Int
    ) {
        if (prevTrack == null || activeTrackTerminalRecorded) return
        val dur = if (resolvedDurationSec > 0) resolvedDurationSec else prevTrack.durationSeconds
        // One canonical rule across both analytics stores: a play counts at >= 90% heard.
        val isCompleted = dur > 0 && maxReachedSec >= dur * 0.90f
        val isEarlySkip = !isCompleted &&
            maxReachedSec >= 1.5f &&
            (dur <= 0 || maxReachedSec < dur * 0.90f)
        if (!isCompleted && !isEarlySkip) return
        activeTrackTerminalRecorded = true
        scope.launch(Dispatchers.IO) {
            if (isCompleted) {
                repository.recordSongCompleted(prevTrack)
                repository.personalizationFeedbackStore.recordSessionInteraction(
                    track = prevTrack,
                    interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.COMPLETED
                )
            } else {
                repository.recordSongSkipped(prevTrack)
                repository.personalizationFeedbackStore.recordSessionInteraction(
                    track = prevTrack,
                    interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.SKIPPED
                )
            }
        }
    }

    private fun recordTrackedTrackStarted(newTrack: DownloadedTrack) {
        activeTrackedTrack = newTrack
        activeTrackMaxPosSec = 0f
        activeTrackDurationSec = newTrack.durationSeconds
        activeTrackTerminalRecorded = false
        scope.launch(Dispatchers.IO) {
            repository.recordSongStarted(newTrack)
            repository.personalizationFeedbackStore.recordSessionInteraction(
                track = newTrack,
                interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.PLAY_START
            )
        }
    }

    fun attachAndObserve(autoplayModeByName: Map<String, AutoplayMode>) {
        var lastSavedTime = 0L
        playerManager.setCallbacks(
            onProgress = { posSec, durSec ->
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    handleProgressTick(posSec, durSec, lastSavedTime).also { updated ->
                        lastSavedTime = updated
                    }
                } else {
                    scope.launch(Dispatchers.Main.immediate) {
                        lastSavedTime = handleProgressTick(posSec, durSec, lastSavedTime)
                    }
                }
            },
            onCompletion = {
                scope.launch(Dispatchers.Main) {
                    // One terminal outcome per tracked play: the completion callback, the
                    // 90% transition finalizer and the completion record must not stack.
                    if (activeTrackTerminalRecorded) return@launch
                    val track = playerStateFlow.value.currentTrack ?: activeTrackedTrack
                    if (track != null) {
                        activeTrackTerminalRecorded = true
                        scope.launch(Dispatchers.IO) {
                            // recordSongCompleted records the track play itself, so a second
                            // recordTrackPlayed here would be a double count.
                            repository.recordSongCompleted(track)
                            repository.personalizationFeedbackStore.recordSessionInteraction(
                                track = track,
                                interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.COMPLETED
                            )
                        }
                    }
                }
            },
            onLoadingState = { loadingType ->
                scope.launch(Dispatchers.Main) {
                    playerStateFlow.update { it.copy(loadingType = loadingType) }
                }
            },
            onQueueChanged = { _ ->
                scope.launch(Dispatchers.Main) {
                    val latestExplicit = playerManager.playbackStateFlow.value.explicitQueue
                    playerStateFlow.update { state ->
                        if (state.queueEntries == latestExplicit) state
                        else state.copy(queueEntries = latestExplicit)
                    }
                    persistPlaybackContext()
                }
            },
            onError = {
                scope.launch(Dispatchers.Main) {
                    playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                }
            },
            onErrorMessage = { msg ->
                scope.launch(Dispatchers.Main) {
                    playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                    playbackErrorMessageFlow.value = msg
                    showToast(msg, Toast.LENGTH_SHORT)
                }
            },
            onTrackTransitioned = { newTrack ->
                scope.launch(Dispatchers.Main) {
                    val prevTrack = activeTrackedTrack ?: playerStateFlow.value.currentTrack
                    val prevTrackId = playerStateFlow.value.currentTrack?.id
                    if (newTrack == null) {
                        // Full clear: drop tracked state without recording a misleading skip.
                        activeTrackedTrack = null
                        activeTrackMaxPosSec = 0f
                        activeTrackDurationSec = 0
                        activeTrackTerminalRecorded = false
                    } else if (!isSameTrackedTrack(prevTrack, newTrack)) {
                        finalizeTrackedTrackOutcome(prevTrack, activeTrackMaxPosSec, activeTrackDurationSec)
                        recordTrackedTrackStarted(newTrack)
                    }
                    if (newTrack != null && newTrack.id != prevTrackId && !playerManager.isSettlingSeek()) {
                        currentPositionSecondsFlow.value = (playerManager.getCurrentPositionMs().coerceAtLeast(0L)) / 1000f
                    }
                    playerStateFlow.update { it.copy(currentTrack = newTrack, isPlaying = playerManager.isPlaying()) }
                    persistPlaybackContext()
                    if (newTrack != null) {
                        loadLyricsForTrack(newTrack)
                        if (!newTrack.tagsLoaded &&
                            newTrack.id > 0L &&
                            newTrack.localFilePath.isNotBlank() &&
                            !newTrack.localFilePath.startsWith("http", ignoreCase = true) &&
                            !newTrack.localFilePath.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)
                        ) {
                            lazyTagEnrichJob?.cancel()
                            lazyTagEnrichJob = scope.launch(Dispatchers.IO) {
                                // Wait until track start & player transition settle before disk tag parsing
                                delay(2200L)
                                if (!com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isAppForeground) {
                                    return@launch
                                }
                                val enriched = repository.enrichTrackOnDemand(newTrack)
                                if (enriched != null &&
                                    (enriched.title != newTrack.title ||
                                        enriched.artist != newTrack.artist ||
                                        enriched.album != newTrack.album ||
                                        enriched.albumArtUrl != newTrack.albumArtUrl ||
                                        enriched.bitDepth != newTrack.bitDepth ||
                                        enriched.sampleRate != newTrack.sampleRate ||
                                        enriched.durationSeconds != newTrack.durationSeconds ||
                                        enriched.lyrics != newTrack.lyrics)
                                ) {
                                    withContext(Dispatchers.Main) {
                                        if (playerStateFlow.value.currentTrack?.id == enriched.id) {
                                            playerManager.updateTrackMetadataOnly(enriched)
                                            if (enriched.lyrics.isNotBlank() && currentTrackLyricsFlow.value.isBlank()) {
                                                currentTrackLyricsFlow.value = enriched.lyrics
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        )

        scope.launch {
            playerManager.playbackStateFlow.collect { auth -> syncPlayerState(auth) }
        }
        scope.launch(Dispatchers.IO) {
            repository.playedSongHistoryFlow.collect { history ->
                latestPlayedSongHistory = history
            }
        }
        val savedRepos = settingsFlow.value.customRepoUrl
            .split(",")
            .map { it.trim() }
            .filter { it.startsWith("https://") }
        if (savedRepos.isNotEmpty()) {
            customReposFlow.update { it + savedRepos }
        }

        val initialSettings = settingsFlow.value
        val savedSmartShuffle = ShuffleMode.entries.firstOrNull {
            it.name.equals(initialSettings.smartShuffleMode, ignoreCase = true)
        } ?: ShuffleMode.OFF
        val savedAdvShuffle = AdvancedShuffleMode.entries.firstOrNull {
            it.name.equals(initialSettings.advancedShuffleMode, ignoreCase = true)
        } ?: AdvancedShuffleMode.SHUFFLE_OFF
        val savedAutoplay = autoplayModeByName[initialSettings.autoplayMode] ?: AutoplayMode.AUTOPLAY_LIBRARY

        playerManager.setVisualizerFadeOpacity(visualizerFadeOpacityFlow.value)
        playerManager.setVisualizerFadeMode(visualizerFadeModeFlow.value)
        playerManager.setAutoplayMode(savedAutoplay)
        playerManager.setOnlineChartTracksProvider {
            if (settingsFlow.value.offlineMode) emptyList() else cachedOnlineChartTracks
        }
        playerManager.setNextRecommendedTrackProvider { seedTrack ->
            val isOnlineSeed = PlaybackQueueResolutionHelper.isOnlineTrack(seedTrack)
            val isOfflineMode = settingsFlow.value.offlineMode
            val recentIds = playerManager.getRecentAutoplayTrackIds()
            val recentList = recentlyPlayedPersistentFlow.value
            val recentLimit = minOf(4, recentList.size)
            val recentKeys = HashSet<String>(recentLimit)
            for (i in 0 until recentLimit) {
                val recent = recentList[i]
                recentKeys.add(PlayedSongHistory.buildSongKey(recent.title, recent.artist))
            }
            val feedbackSnapshot = repository.personalizationFeedbackStore.getSnapshot()
            if (isOnlineSeed && !isOfflineMode) {
                val chartPool = cachedOnlineChartTracks
                val discoveryPool = discoveryCandidatePoolFlow.value
                val onlineRecs = recommendedForYouFlow.value.filter { PlaybackQueueResolutionHelper.isOnlineTrack(it) }
                val combinedOnline = buildList(discoveryPool.size + chartPool.size + onlineRecs.size) {
                    addAll(discoveryPool)
                    addAll(onlineRecs)
                    addAll(chartPool)
                }
                RecommendationEngine.pickNextAutoplayTrack(
                    currentTrack = seedTrack,
                    cachedRecommendations = combinedOnline,
                    history = latestPlayedSongHistory,
                    libraryTracks = if (combinedOnline.isEmpty()) tracksFlow.value else emptyList(),
                    recentTrackIds = recentIds,
                    recentSongKeys = recentKeys,
                    feedback = feedbackSnapshot
                )
            } else {
                // Offline song playback: NEVER pull from online charts or online recommendations.
                RecommendationEngine.pickNextAutoplayTrack(
                    currentTrack = seedTrack,
                    cachedRecommendations = recommendedForYouFlow.value,
                    history = latestPlayedSongHistory,
                    libraryTracks = tracksFlow.value,
                    recentTrackIds = recentIds,
                    recentSongKeys = recentKeys,
                    excludeOnlineTracks = true,
                    feedback = feedbackSnapshot
                )
            }
        }
        val savedQueueReturn = com.anuj.obsidian.data.model.QueueReturnMode.entries.firstOrNull {
            it.name.equals(initialSettings.queueReturnMode, ignoreCase = true)
        } ?: com.anuj.obsidian.data.model.QueueReturnMode.RETURN_TO_PREVIOUS
        playerManager.setQueueReturnMode(savedQueueReturn)
        if (savedSmartShuffle != ShuffleMode.OFF) {
            playerManager.setShuffleMode(savedSmartShuffle)
        } else if (savedAdvShuffle != AdvancedShuffleMode.SHUFFLE_OFF) {
            playerManager.setAdvancedShuffleMode(savedAdvShuffle)
        }
        playerManager.onPlaybackPreferencesChangedCallback = {
            repository.persistAdvancedShuffleMode(playerManager.getAdvancedShuffleMode().name)
            repository.persistSmartShuffleMode(playerManager.getSmartShuffleMode().name)
            repository.persistAutoplayMode(playerManager.getAutoplayMode().name)
            invalidateUpcomingCache()
        }

        scope.launch {
            val snap = withContext(Dispatchers.IO) {
                com.anuj.obsidian.util.runCatchingCancellable { repository.restorePlaybackSessionSnapshot() }.getOrNull()
            }
            if (snap?.currentTrack != null && playerManager.getCurrentTrack() == null) {
                playerManager.restoreSessionSnapshot(snap, autoPlay = initialSettings.autoplayOnLaunch)
                val restoredTrack = playerManager.getCurrentTrack() ?: snap.currentTrack
                currentPositionSecondsFlow.value = snap.positionSec.coerceAtLeast(0f)
                loadLyricsForTrack(restoredTrack)
                syncPlayerState()
            }
        }

        scope.launch {
            val isPotato = DevicePerformanceManager.getDeviceTier(application) == DevicePerformanceTier.POTATO
            delay(if (isPotato) 950L else 550L)
            if (!settingsFlow.value.offlineMode && NetworkReachabilityObserver.isNetworkAvailable) {
                refreshHomeDiscovery(false)
                delay(if (isPotato) 2_200L else 1_500L)
                syncRegistry(false)
            }
            delay(1_800L)
            refreshStorageStats()
        }

        scope.launch {
            var wasOnline = NetworkReachabilityObserver.debouncedReachabilityState.value.hasActiveInternet
            NetworkReachabilityObserver.debouncedReachabilityState
                .map { it.hasActiveInternet }
                .distinctUntilChanged()
                .collect { isOnline ->
                    if (isOnline && !wasOnline) {
                        if (!settingsFlow.value.offlineMode) {
                            refreshHomeDiscovery(false)
                            delay(1_200L)
                            if (!settingsFlow.value.offlineMode && NetworkReachabilityObserver.isNetworkAvailable) {
                                syncRegistry(false)
                            }
                        }
                    }
                    wasOnline = isOnline
                }
        }

        scope.launch(Dispatchers.Default) {
            rawCoalescedTracksFlow.collect { list ->
                val byId = HashMap<Long, DownloadedTrack>(list.size)
                val byPath = HashMap<String, DownloadedTrack>(list.size)
                for (tr in list) {
                    if (tr.id > 0L) byId[tr.id] = tr
                    if (tr.localFilePath.isNotBlank()) byPath[tr.localFilePath] = tr
                }
                tracksByIdMap = byId
                tracksByPathMap = byPath
                reconcilePendingFavorites(list)
                if (list.isNotEmpty()) {
                    val libraryList = patchTracksFavorites(list, snapshotPendingFavorites())
                    playerManager.setLibraryTracks(libraryList)
                } else {
                    withContext(Dispatchers.Main) {
                        syncPlayerState()
                    }
                }
            }
        }

        scope.launch(Dispatchers.Default) {
            kotlinx.coroutines.flow.combine(
                trendingChartsFlow,
                selectedChartIdFlow,
                trendingInIndiaFlow,
                featuredThisWeekFlow,
                onlineDailyMixFallbackFlow
            ) { charts, selectedId, indiaTop, featured, dailyFallback ->
                buildCachedOnlineChartTracks(charts, selectedId, indiaTop, featured, dailyFallback)
            }.collect { chartTracks ->
                val wasEmpty = cachedOnlineChartTracks.isEmpty()
                cachedOnlineChartTracks = chartTracks
                if (chartTracks.isNotEmpty() &&
                    !settingsFlow.value.offlineMode &&
                    PlaybackQueueResolutionHelper.isOnlineTrack(playerStateFlow.value.currentTrack)
                ) {
                    withContext(Dispatchers.Main) {
                        if (wasEmpty || playerStateFlow.value.nextTrack == null || playerStateFlow.value.upcomingEntries.isEmpty()) {
                            invalidateUpcomingCache()
                            syncPlayerState()
                        }
                    }
                }
            }
        }

        scope.launch(Dispatchers.Main.immediate) {
            var lastSettings: AppSettings? = null
            settingsFlow.collect { s ->
                val prev = lastSettings
                if (prev == null || prev.playbackEngineMode != s.playbackEngineMode) {
                    playerManager.setPlaybackEngineMode(s.playbackEngineMode)
                }
                if (prev == null ||
                    prev.dualDeckAutoMixEnabled != s.dualDeckAutoMixEnabled ||
                    prev.dualDeckAutoMixDurationSec != s.dualDeckAutoMixDurationSec ||
                    prev.dualDeckAAudioLowLatency != s.dualDeckAAudioLowLatency ||
                    prev.dualDeckReplayGainMode != s.dualDeckReplayGainMode
                ) {
                    playerManager.setDualDeckConfig(
                        autoMixEnabled = s.dualDeckAutoMixEnabled,
                        autoMixDurationSec = s.dualDeckAutoMixDurationSec,
                        aAudioLowLatency = s.dualDeckAAudioLowLatency,
                        replayGainModeName = s.dualDeckReplayGainMode
                    )
                }
                if (prev == null ||
                    prev.gaplessPlayback != s.gaplessPlayback ||
                    prev.crossfadeDurationSec != s.crossfadeDurationSec
                ) {
                    playerManager.setGaplessConfig(s.gaplessPlayback, s.crossfadeDurationSec)
                }
                if (prev == null || prev.volumeNormalizationEnabled != s.volumeNormalizationEnabled) {
                    playerManager.setVolumeNormalization(s.volumeNormalizationEnabled)
                }
                if (prev == null || prev.skipSilenceEnabled != s.skipSilenceEnabled) {
                    playerManager.setSkipSilenceEnabled(s.skipSilenceEnabled)
                }
                if (prev == null || prev.offlineMode != s.offlineMode) {
                    playerManager.setOfflineMode(s.offlineMode)
                    ObsidianHttpClient.isAppOfflineMode = s.offlineMode
                    FastAlbumArtHelper.isAppOfflineMode = s.offlineMode
                    if (s.offlineMode) {
                        cancelActiveDiscovery()
                    }
                }
                if (prev == null ||
                    prev.headsetAutoresume != s.headsetAutoresume ||
                    prev.headsetFadeOutOnDisconnect != s.headsetFadeOutOnDisconnect ||
                    prev.headsetFadeOutDurationSec != s.headsetFadeOutDurationSec
                ) {
                    playerManager.setHeadsetConfig(
                        autoresume = s.headsetAutoresume,
                        fadeOut = s.headsetFadeOutOnDisconnect,
                        fadeOutDur = s.headsetFadeOutDurationSec
                    )
                }
                lastSettings = s
            }
        }
    }

    private fun handleProgressTick(posSec: Float, durSec: Int, lastSavedTime: Long): Long {
        if (playerManager.getCurrentTrack() == null) return lastSavedTime
        if (!playerManager.isSettlingSeek()) {
            currentPositionSecondsFlow.value = posSec
            if (posSec.isFinite() && posSec > activeTrackMaxPosSec) {
                activeTrackMaxPosSec = posSec
            }
        }
        if (durSec > 0) {
            activeTrackDurationSec = durSec
            if (durSec != playerStateFlow.value.durationSeconds) {
                playerStateFlow.update { it.copy(durationSeconds = durSec) }
            }
        }
        val now = System.currentTimeMillis()
        if (now - lastSavedTime >= 60_000L && playerManager.isPlaying()) {
            val currentTrack = playerStateFlow.value.currentTrack
            if (currentTrack != null) {
                scope.launch(Dispatchers.IO) {
                    repository.saveLastPlaybackState(currentTrack, posSec)
                }
            }
            return now
        }
        return lastSavedTime
    }

    fun syncPlayerState(preFetchedAuth: AuthoritativePlaybackState? = null) {
        try {
            val auth = preFetchedAuth ?: playerManager.getAuthoritativeState()
            val pendingFavoriteLookup = snapshotPendingFavorites()
            val playingNow = playerManager.isPlaying()
            val prev = auth.previousTrack?.let { patchTrackFavorite(it, pendingFavoriteLookup) }
            val next = auth.nextTrack?.let { patchTrackFavorite(it, pendingFavoriteLookup) }
            val rawCurTrack = auth.currentTrack?.let { patchTrackFavorite(it, pendingFavoriteLookup) }
            if (rawCurTrack != null && !playerManager.isSettlingSeek() && !playingNow) {
                val posSec = (playerManager.getCurrentPositionMs().coerceAtLeast(0L)) / 1000f
                if (kotlin.math.abs(posSec - currentPositionSecondsFlow.value) > 0.25f) {
                    currentPositionSecondsFlow.value = posSec
                }
            }
            val currentSmartShuffle = playerManager.getSmartShuffleMode()
            val repeatModeVal = playerManager.getRepeatMode()
            val activeAutoplay = playerManager.getAutoplayMode()
            val livePlayerDurationSec = playerManager.getDurationSeconds()
            val liveLoadingType = playerManager.getCurrentLoadingType()
            val tracksCountNow = tracksFlow.value.size
            val dbMatchedTrack = if (rawCurTrack != null) {
                (if (rawCurTrack.id > 0L) tracksByIdMap[rawCurTrack.id] else null)
                    ?: (if (rawCurTrack.localFilePath.isNotBlank()) tracksByPathMap[rawCurTrack.localFilePath] else null)
            } else null
            val dbFavNow = dbMatchedTrack?.isFavorite
            val isFullPlayerNow = isFullPlayerVisibleFlow.value
            val isLyricsNow = isLyricsVisibleFlow.value
            val isTagInspectorNow = isTagInspectorVisibleFlow.value
            val tagTrackNow = tagInspectorTrackFlow.value?.let { patchTrackFavorite(it, pendingFavoriteLookup) }

            if (hasCompletedStateSync &&
                hasSyncedUpcomingCache &&
                auth.queueRevision == lastSyncQueueRevision &&
                playingNow == lastSyncPlayingNow &&
                rawCurTrack == lastSyncRawTrack &&
                prev == lastSyncPrevTrack &&
                next == lastSyncNextTrack &&
                livePlayerDurationSec == lastSyncDurationSec &&
                liveLoadingType == lastSyncLoadingType &&
                tracksCountNow == lastSyncTracksCount &&
                dbFavNow == lastSyncDbFavorite &&
                repeatModeVal == lastSyncRepeatMode &&
                currentSmartShuffle == lastSyncSmartShuffle &&
                activeAutoplay == lastSyncAutoplay &&
                isFullPlayerNow == lastSyncFullPlayer &&
                isLyricsNow == lastSyncLyrics &&
                isTagInspectorNow == lastSyncTagInspector &&
                tagTrackNow == lastSyncTagInspectorTrack
            ) {
                return
            }

            if (previousTrackFlow.value != prev) previousTrackFlow.value = prev
            if (nextTrackFlow.value != next) nextTrackFlow.value = next

            val explicitEntries = auth.explicitQueue
            var queueFingerprint = 17
            queueFingerprint = queueFingerprint * 31 + auth.queueRevision.hashCode()
            queueFingerprint = queueFingerprint * 31 + (auth.currentTrack?.id?.hashCode() ?: 0)
            queueFingerprint = queueFingerprint * 31 + auth.playbackContext.size
            queueFingerprint = queueFingerprint * 31 + auth.playbackContext.sourceType.hashCode()
            queueFingerprint = queueFingerprint * 31 + explicitEntries.size
            queueFingerprint = queueFingerprint * 31 + (next?.id?.hashCode() ?: 0)
            queueFingerprint = queueFingerprint * 31 + auth.shuffleTraversal.isEnabled.hashCode()
            queueFingerprint = queueFingerprint * 31 + auth.shuffleTraversal.mode.hashCode()
            queueFingerprint = queueFingerprint * 31 + auth.shuffleTraversal.traversalOrder.size
            queueFingerprint = queueFingerprint * 31 + (auth.shuffleTraversal.traversalOrder.firstOrNull()?.hashCode() ?: 0)
            queueFingerprint = queueFingerprint * 31 + (auth.shuffleTraversal.traversalOrder.lastOrNull()?.hashCode() ?: 0)
            queueFingerprint = queueFingerprint * 31 + currentSmartShuffle.hashCode()
            queueFingerprint = queueFingerprint * 31 + repeatModeVal
            queueFingerprint = queueFingerprint * 31 + activeAutoplay.hashCode()
            queueFingerprint = queueFingerprint * 31 + auth.playbackContext.contextPosition
            queueFingerprint = queueFingerprint * 31 + auth.shuffleTraversal.shufflePosition
            queueFingerprint = queueFingerprint * 31 + auth.isPlayingFromExplicitQueue.hashCode()
            queueFingerprint = queueFingerprint * 31 + tracksCountNow

            val stableExplicitEntries: List<QueueEntry>
            val upcomingEntries: List<QueueEntry>
            if (hasSyncedUpcomingCache && queueFingerprint == lastSyncedQueueFingerprint) {
                val patchedExplicit = patchQueueEntriesFavorites(cachedExplicitEntries, pendingFavoriteLookup)
                if (patchedExplicit !== cachedExplicitEntries) cachedExplicitEntries = patchedExplicit
                stableExplicitEntries = patchedExplicit
                val patchedUpcoming = patchQueueEntriesFavorites(cachedUpcomingEntries, pendingFavoriteLookup)
                if (patchedUpcoming !== cachedUpcomingEntries) cachedUpcomingEntries = patchedUpcoming
                upcomingEntries = patchedUpcoming
            } else {
                lastSyncedQueueFingerprint = queueFingerprint
                hasSyncedUpcomingCache = true
                cachedExplicitEntries = explicitEntries
                val patchedExplicit = patchQueueEntriesFavorites(explicitEntries, pendingFavoriteLookup)
                if (patchedExplicit !== explicitEntries) cachedExplicitEntries = patchedExplicit
                stableExplicitEntries = patchedExplicit
                val ctxTracks = patchTracksFavorites(auth.playbackContext.tracks, pendingFavoriteLookup)
                cachedContextTracks = ctxTracks
                // Unlimited UI-facing upcoming list: explicit queue/context entries are
                // shown in full. Autoplay fill stays bounded by the finite library and
                // dedup, so Int.MAX_VALUE cannot materialize an unbounded list; the
                // fingerprint cache above keeps this off the per-tick path.
                val rawUpcomingEntries = playerManager.getUpcomingQueueEntries()
                upcomingEntries = patchQueueEntriesFavorites(rawUpcomingEntries, pendingFavoriteLookup).also { entries ->
                    cachedUpcomingEntries = entries
                    cachedUpcomingTracks = if (ctxTracks.isEmpty()) {
                        entries.map { it.track }
                    } else {
                        emptyList()
                    }
                }
                val newSeq = if (ctxTracks.isNotEmpty()) ctxTracks else cachedUpcomingTracks
                if (playbackSequenceFlow.value !== newSeq && playbackSequenceFlow.value != newSeq) {
                    playbackSequenceFlow.value = newSeq
                }
            }

            val prevTrackId = playerStateFlow.value.currentTrack?.id
            val currentFavoritePending = auth.currentTrack?.let { pendingFavoriteFor(it) }
            val curTrack = if (rawCurTrack != null && dbMatchedTrack != null &&
                currentFavoritePending == null && dbMatchedTrack.isFavorite != rawCurTrack.isFavorite
            ) {
                rawCurTrack.copy(isFavorite = dbMatchedTrack.isFavorite).also { fixed ->
                    playerManager.updateTrackMetadataOnly(fixed)
                }
            } else {
                rawCurTrack
            }

            val currentSnapshot = playerStateFlow.value
            val trackDur = curTrack?.durationSeconds ?: 0
            val resolvedDuration = when {
                curTrack == null -> 0
                livePlayerDurationSec > 0 -> livePlayerDurationSec
                trackDur > 0 -> trackDur
                else -> 0
            }
            val nextState = currentSnapshot.copy(
                currentTrack = curTrack,
                previousTrack = prev,
                nextTrack = next,
                isPlaying = playingNow,
                durationSeconds = resolvedDuration,
                loadingType = liveLoadingType,
                isShuffle = auth.shuffleTraversal.isEnabled,
                shuffleMode = auth.shuffleTraversal.mode,
                smartShuffleMode = currentSmartShuffle,
                autoplayMode = activeAutoplay,
                queueEntries = stableExplicitEntries,
                upcomingEntries = upcomingEntries,
                isFullPlayerVisible = isFullPlayerVisibleFlow.value,
                isLyricsVisible = isLyricsVisibleFlow.value,
                isTagInspectorVisible = isTagInspectorVisibleFlow.value,
                tagInspectorTrack = tagInspectorTrackFlow.value?.let { patchTrackFavorite(it, pendingFavoriteLookup) } ?: curTrack
            )
            if (nextState != currentSnapshot) {
                playerStateFlow.value = nextState
            }

            val prevChanged = prev?.id != currentSnapshot.previousTrack?.id ||
                prev?.localFilePath != currentSnapshot.previousTrack?.localFilePath
            val nextChanged = next?.id != currentSnapshot.nextTrack?.id ||
                next?.localFilePath != currentSnapshot.nextTrack?.localFilePath
            val curChanged = curTrack?.id != prevTrackId ||
                curTrack?.localFilePath != currentSnapshot.currentTrack?.localFilePath

            val trackIdentityChanged = curTrack != null && (
                curTrack.id != prevTrackId ||
                    (curTrack.localFilePath != currentSnapshot.currentTrack?.localFilePath &&
                        curTrack.title != currentSnapshot.currentTrack?.title)
                )
            if (curTrack != null && trackIdentityChanged) {
                loadLyricsForTrack(curTrack)
            }
            val queueChanged = auth.queueRevision != lastSyncQueueRevision
            if ((curChanged || prevChanged || nextChanged || queueChanged) && (curTrack != null || prev != null || next != null)) {
                FastAlbumArtHelper.preloadPlaybackWindowArtwork(
                    context = application,
                    currentTrack = curTrack,
                    previousTrack = prev,
                    nextTrack = next,
                    // Warm the next few queued covers too, so rapid skips don't reload art.
                    surroundingTracks = upcomingEntries.take(3).map { it.track }
                )
            }

            hasCompletedStateSync = true
            lastSyncQueueRevision = auth.queueRevision
            lastSyncPlayingNow = playingNow
            lastSyncRawTrack = curTrack
            lastSyncPrevTrack = prev
            lastSyncNextTrack = next
            lastSyncDurationSec = livePlayerDurationSec
            lastSyncLoadingType = liveLoadingType
            lastSyncTracksCount = tracksCountNow
            lastSyncDbFavorite = dbFavNow
            lastSyncRepeatMode = repeatModeVal
            lastSyncSmartShuffle = currentSmartShuffle
            lastSyncAutoplay = activeAutoplay
            lastSyncFullPlayer = isFullPlayerNow
            lastSyncLyrics = isLyricsNow
            lastSyncTagInspector = isTagInspectorNow
            lastSyncTagInspectorTrack = tagTrackNow
        } catch (e: Throwable) {
            if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
            Log.d("ObsidianViewModel", "syncPlayerState notice: ${e.message}")
        }
    }

    fun loadLyricsForTrack(track: DownloadedTrack, forceRefresh: Boolean = false) {
        val lookupGen = lyricsLookupGeneration.incrementAndGet()
        lyricsFetchJob?.cancel()
        lyricsFetchJob = scope.launch {
            isFetchingLyricsFlow.value = true
            lyricsStatusHintFlow.value = null
            // Drop the previous track's override immediately so an open lyrics panel falls
            // back to the new track instead of showing the old song's lines while loading.
            currentTrackLyricsFlow.value = ""
            lyricsAlternativesFlow.value = emptyList()
            selectedLyricsAlternativeIndexFlow.value = 0
            try {
                if (!forceRefresh && track.lyrics.isNotBlank()) {
                    val cur = playerStateFlow.value.currentTrack
                    if (lyricsLookupGeneration.get() == lookupGen &&
                        cur?.id == track.id && cur.localFilePath == track.localFilePath
                    ) {
                        currentTrackLyricsFlow.value = track.lyrics
                        lyricsAlternativesFlow.value = listOf(savedLyricsOption(track.lyrics))
                        selectedLyricsAlternativeIndexFlow.value = 0
                    }
                    playerManager.updateTrackLyrics(track.id, track.lyrics, track.title, track.artist)
                } else {
                    val result = repository.fetchAndSaveLyricsDetailed(track, forceRefresh)
                    val fetched = result.lyrics
                    val isStillCurrentGen = lyricsLookupGeneration.get() == lookupGen
                    val curAfter = playerStateFlow.value.currentTrack
                    val sameTrackStillPlaying = curAfter?.id == track.id &&
                        curAfter.localFilePath == track.localFilePath
                    if (isStillCurrentGen && sameTrackStillPlaying) {
                        currentTrackLyricsFlow.value = fetched
                        lyricsAlternativesFlow.value = result.alternates.ifEmpty {
                            if (fetched.isNotBlank()) listOf(savedLyricsOption(fetched)) else emptyList()
                        }
                        selectedLyricsAlternativeIndexFlow.value = 0
                        if (fetched.isNotBlank()) {
                            lyricsStatusHintFlow.value = null
                            playerStateFlow.update { state ->
                                val cur = state.currentTrack
                                if (cur != null && cur.id == track.id && cur.localFilePath == track.localFilePath) {
                                    state.copy(currentTrack = cur.copy(lyrics = fetched))
                                } else state
                            }
                        } else {
                            lyricsStatusHintFlow.value = when (result.status) {
                                com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryStatus.OFFLINE ->
                                    "You are offline. Reconnect to search lyrics online."
                                else ->
                                    "No verified lyrics found for \"${track.title}\". Try Retry or edit title/artist in Custom Search."
                            }
                        }
                    }
                    if (fetched.isNotBlank()) {
                        playerManager.updateTrackLyrics(track.id, fetched, track.title, track.artist)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("ObsidianViewModel", "loadLyricsForTrack failed: ${e.message}")
                if (lyricsLookupGeneration.get() == lookupGen &&
                    playerStateFlow.value.currentTrack?.id == track.id
                ) {
                    lyricsStatusHintFlow.value = "Lyrics lookup interrupted. Tap Retry or try Custom Search."
                }
            } finally {
                if (lyricsLookupGeneration.get() == lookupGen) {
                    isFetchingLyricsFlow.value = false
                }
            }
        }
    }

    private fun savedLyricsOption(lyrics: String): LyricsLanguageOption {
        val (code, label) = LyricsMetadataNormalizer.detectLyricsLanguage(lyrics)
        return LyricsLanguageOption(
            providerId = "saved",
            languageCode = code,
            languageLabel = label,
            lyrics = lyrics,
            isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(lyrics) != null
        )
    }

    fun selectLyricsAlternative(index: Int) {
        val option = lyricsAlternativesFlow.value.getOrNull(index) ?: return
        selectedLyricsAlternativeIndexFlow.value = index
        currentTrackLyricsFlow.value = option.lyrics
    }

    /**
     * Selects an option fetched on demand by the source picker (Mornye-style):
     * reuses its index when the option already exists in the alternates flow,
     * otherwise appends it and selects it. Session-only, like index selection.
     */
    fun selectLyricsAlternativeOption(option: LyricsLanguageOption) {
        val list = lyricsAlternativesFlow.value
        val existingIndex = list.indexOfFirst {
            it.providerId == option.providerId && it.lyrics == option.lyrics
        }
        if (existingIndex >= 0) {
            selectedLyricsAlternativeIndexFlow.value = existingIndex
        } else {
            lyricsAlternativesFlow.value = list + option
            selectedLyricsAlternativeIndexFlow.value = list.size
        }
        currentTrackLyricsFlow.value = option.lyrics
    }

    fun persistPlaybackContext(immediate: Boolean = false) {
        persistPlaybackContextJob?.cancel()
        if (playerManager.getCurrentTrack() == null) return
        if (immediate) {
            val snapshot = playerManager.buildSessionSnapshot()
            if (snapshot != null) {
                if (playerManager.getCurrentTrack() == null) return
                scope.launch(Dispatchers.IO) {
                    if (playerManager.getCurrentTrack() == null) return@launch
                    repository.savePlaybackSessionSnapshot(snapshot)
                }
                return
            }
            val cur = playerStateFlow.value.currentTrack ?: return
            val posSec = currentPositionSecondsFlow.value
            scope.launch(Dispatchers.IO) {
                if (playerManager.getCurrentTrack() == null) return@launch
                repository.saveLastPlaybackState(cur, posSec)
            }
            return
        }
        persistPlaybackContextJob = scope.launch(Dispatchers.IO) {
            delay(600L)
            if (playerManager.getCurrentTrack() == null) return@launch
            val snapshot = playerManager.buildSessionSnapshot()
            if (snapshot != null) {
                if (playerManager.getCurrentTrack() == null) return@launch
                repository.savePlaybackSessionSnapshot(snapshot)
                return@launch
            }
            if (playerManager.getCurrentTrack() == null) return@launch
            val cur = playerStateFlow.value.currentTrack ?: return@launch
            repository.saveLastPlaybackState(cur, currentPositionSecondsFlow.value)
        }
    }

    private fun buildCachedOnlineChartTracks(
        charts: List<TrendingChart>,
        selectedChartId: String,
        indiaTop: List<SearchResultItem>,
        featured: List<SearchResultItem>,
        dailyFallback: List<DownloadedTrack>
    ): List<DownloadedTrack> {
        val result = ArrayList<DownloadedTrack>(64)
        val seenKeys = HashSet<String>(128)

        fun addSearchItem(item: SearchResultItem) {
            if (item.title.isBlank()) return
            val normKey = "${item.title.trim().lowercase(java.util.Locale.ROOT)}::${item.artist.trim().lowercase(java.util.Locale.ROOT)}"
            if (!seenKeys.add(normKey)) return
            val primaryUrl = item.streamUrl
                .split(",")
                .asSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                .orEmpty()
            val track = searchPlaybackCoordinator.convertSearchResultToTrack(item, primaryUrl)
            if (primaryUrl.isNotBlank()) {
                playerManager.registerDirectStreamUrl(track, primaryUrl)
            }
            result.add(track)
        }

        // Prioritize the user's selected chart first, then all remaining loaded charts.
        val selectedChart = charts.firstOrNull { it.id == selectedChartId }
        selectedChart?.tracks?.forEach(::addSearchItem)
        for (chart in charts) {
            if (chart.id != selectedChartId) {
                chart.tracks.forEach(::addSearchItem)
            }
        }
        indiaTop.forEach(::addSearchItem)
        featured.forEach(::addSearchItem)
        for (track in dailyFallback) {
            if (track.title.isBlank() || !PlaybackQueueResolutionHelper.isOnlineTrack(track)) continue
            val normKey = "${track.title.trim().lowercase(java.util.Locale.ROOT)}::${track.artist.trim().lowercase(java.util.Locale.ROOT)}"
            if (seenKeys.add(normKey)) {
                result.add(track)
            }
        }
        return result
    }

    /** Reset player state, caches, and lyrics/session sync for the full playback clear path. */
    fun clearPlayerState() {
        persistPlaybackContextJob?.cancel()
        lazyTagEnrichJob?.cancel()
        lyricsFetchJob?.cancel()
        lyricsLookupGeneration.incrementAndGet()

        activeTrackedTrack = null
        activeTrackMaxPosSec = 0f
        activeTrackDurationSec = 0
        activeTrackTerminalRecorded = false

        cachedExplicitEntries = emptyList()
        cachedUpcomingEntries = emptyList()
        cachedUpcomingTracks = emptyList()
        cachedContextTracks = emptyList()
        hasSyncedUpcomingCache = false
        lastSyncedQueueFingerprint = Int.MIN_VALUE
        hasCompletedStateSync = false

        lastSyncQueueRevision = Long.MIN_VALUE
        lastSyncPlayingNow = false
        lastSyncRawTrack = null
        lastSyncPrevTrack = null
        lastSyncNextTrack = null
        lastSyncDurationSec = Int.MIN_VALUE
        lastSyncLoadingType = PlaybackLoadingType.NONE
        lastSyncTracksCount = Int.MIN_VALUE
        lastSyncDbFavorite = null
        lastSyncRepeatMode = Int.MIN_VALUE
        lastSyncSmartShuffle = ShuffleMode.OFF
        lastSyncAutoplay = AutoplayMode.AUTOPLAY_LIBRARY
        lastSyncFullPlayer = false
        lastSyncLyrics = false
        lastSyncTagInspector = false
        lastSyncTagInspectorTrack = null

        currentPositionSecondsFlow.value = 0f
        previousTrackFlow.value = null
        nextTrackFlow.value = null
        playbackSequenceFlow.value = emptyList()
        isFetchingLyricsFlow.value = false
        currentTrackLyricsFlow.value = ""
        lyricsStatusHintFlow.value = null
        playbackErrorMessageFlow.value = null

        val previousState = playerStateFlow.value
        playerStateFlow.value = PlayerState(
            isFullPlayerVisible = false,
            isLyricsVisible = isLyricsVisibleFlow.value,
            isTagInspectorVisible = isTagInspectorVisibleFlow.value,
            tagInspectorTrack = tagInspectorTrackFlow.value,
            isImmersiveVisualizerVisible = previousState.isImmersiveVisualizerVisible,
            isVisualizerSelectorVisible = previousState.isVisualizerSelectorVisible
        )
        invalidateUpcomingCache()
    }
}
