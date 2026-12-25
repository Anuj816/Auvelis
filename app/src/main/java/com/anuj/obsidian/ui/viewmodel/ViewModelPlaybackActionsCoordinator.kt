package com.anuj.obsidian.ui.viewmodel

import android.util.Log
import android.widget.Toast
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.FileNodeItem
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.controller.QueueController
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.ShuffleMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates track/list/folder/radio playback launches, shuffle/autoplay transitions,
 * speed/pitch parameters, and queue-index playback for [com.anuj.obsidian.ui.ObsidianViewModel].
 */
internal class ViewModelPlaybackActionsCoordinator(
    private val scope: CoroutineScope,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val queueController: QueueController,
    private val tracksFlow: StateFlow<List<DownloadedTrack>>,
    private val dailyMixFlow: StateFlow<List<DownloadedTrack>>,
    private val recommendedForYouFlow: StateFlow<List<DownloadedTrack>>,
    private val recentlyPlayedPersistentFlow: StateFlow<List<DownloadedTrack>>,
    private val discoveryCandidatePoolFlow: StateFlow<List<DownloadedTrack>>,
    private val allExtensionsFlow: StateFlow<List<ExtensionItem>>,
    private val settingsFlow: StateFlow<AppSettings>,
    private val playerStateFlow: MutableStateFlow<PlayerState>,
    private val currentPositionSecondsFlow: MutableStateFlow<Float>,
    private val currentTrackLyricsFlow: MutableStateFlow<String>,
    private val isFetchingLyricsFlow: MutableStateFlow<Boolean>,
    private val playbackErrorMessageFlow: MutableStateFlow<String?>,
    private val queueShuffleScrollRevisionFlow: MutableStateFlow<Int>,
    private val latestUiPlaybackEpoch: AtomicLong,
    private val getDirectoryContents: suspend (String, Boolean) -> Pair<List<FileNodeItem>, List<DownloadedTrack>>,
    private val invalidateUpcomingCache: () -> Unit,
    private val loadLyricsForTrack: (DownloadedTrack) -> Unit,
    private val syncPlayerState: () -> Unit,
    private val showToast: (String, Int) -> Unit
) {

    // Serializes UI-driven track starts so rapid taps play the last one selected,
    // never two contexts racing over the shuffle state.
    private val playStartMutex = Mutex()
    private var playStartJob: Job? = null

    fun playRecommendedMix(startTrack: DownloadedTrack? = null) {
        val rawList = recommendedForYouFlow.value.ifEmpty { dailyMixFlow.value.ifEmpty { tracksFlow.value } }
        val restrictToOffline = settingsFlow.value.offlineMode ||
            (startTrack != null && !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(startTrack))
        val list = if (restrictToOffline) {
            rawList.filterNot { com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it) }
                .ifEmpty { tracksFlow.value }
        } else {
            rawList
        }
        val target = startTrack ?: list.firstOrNull() ?: return
        playTrackFromList(
            track = target,
            list = list,
            forceShuffle = startTrack == null,
            sourceType = PlaybackSourceType.PLAYLIST,
            sourceId = "recommended_for_you",
            sourceTitle = "Recommended For You"
        )
    }

    private val radioGeneration = AtomicLong(0L)

    fun playDailyMix(
        mix: com.anuj.obsidian.data.repository.discovery.DailyMixCollection,
        startIndex: Int = 0
    ) {
        if (mix.tracks.isEmpty()) return
        val offline = settingsFlow.value.offlineMode
        val list = if (offline) {
            mix.tracks.filterNot { com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it) }
                .ifEmpty { tracksFlow.value }
        } else {
            mix.tracks
        }
        val target = list.getOrNull(startIndex) ?: list.firstOrNull() ?: return
        playTrackFromList(
            track = target,
            list = list,
            forceShuffle = false,
            sourceType = PlaybackSourceType.PLAYLIST,
            sourceId = mix.id,
            sourceTitle = mix.title
        )
    }

    fun playBecauseShelf(
        shelf: com.anuj.obsidian.data.repository.discovery.BecauseYouListenShelf,
        startTrack: DownloadedTrack? = null
    ) {
        if (shelf.tracks.isEmpty()) return
        val offline = settingsFlow.value.offlineMode
        val list = if (offline) {
            shelf.tracks.filterNot { com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it) }
                .ifEmpty { tracksFlow.value }
        } else {
            shelf.tracks
        }
        val target = startTrack ?: list.firstOrNull() ?: return
        playTrackFromList(
            track = target,
            list = list,
            forceShuffle = false,
            sourceType = PlaybackSourceType.PLAYLIST,
            sourceId = shelf.id,
            sourceTitle = shelf.title
        )
    }

    fun playTrackRadio(seedTrack: DownloadedTrack) {
        val gen = radioGeneration.incrementAndGet()
        scope.launch(Dispatchers.Default) {
            val offline = settingsFlow.value.offlineMode
            val history = runCatching { repository.getPlayedHistorySnapshot(150) }.getOrDefault(emptyList())
            val radioPlaylist = com.anuj.obsidian.data.repository.discovery.PersonalizedDiscoveryGenerator.buildSongRadio(
                seedTrack = seedTrack,
                history = history,
                libraryTracks = tracksFlow.value,
                onlineCandidates = if (offline) emptyList() else discoveryCandidatePoolFlow.value,
                feedback = repository.personalizationFeedbackStore.getSnapshot(),
                offlineMode = offline
            )
            if (radioGeneration.get() != gen) return@launch
            val radioList = radioPlaylist.tracks.ifEmpty { listOf(seedTrack) }
            playTrackFromList(
                track = seedTrack,
                list = radioList,
                forceShuffle = false,
                sourceType = PlaybackSourceType.PLAYLIST,
                sourceId = "radio_${seedTrack.id}",
                sourceTitle = radioPlaylist.title
            )
        }
    }

    fun playTrack(track: DownloadedTrack, queue: List<DownloadedTrack>? = null) {
        val extSnapshot = allExtensionsFlow.value
        val enabledIds = if (extSnapshot.isEmpty()) setOf("jiosaavn", "soundcloud") else extSnapshot.filter { it.isEnabled }.map { it.id.lowercase() }.toSet()
        val canResolveOnline = !settingsFlow.value.offlineMode &&
            track.title.isNotBlank() &&
            ("jiosaavn" in enabledIds || "soundcloud" in enabledIds)
        if (!track.hasPlayableSource() && track.localFilePath.isBlank() && !canResolveOnline) {
            Log.w("ObsidianApi", "playTrack('${track.title}'): blocked — no localFilePath or streamUrl")
            playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
            playbackErrorMessageFlow.value = "No playable stream from this source"
            showToast("No playable stream from this source", Toast.LENGTH_SHORT)
            return
        }
        latestUiPlaybackEpoch.incrementAndGet()
        val initialLoading = if (playerManager.isLikelyLocalTrack(track)) PlaybackLoadingType.NONE else PlaybackLoadingType.NETWORK_BUFFERING
        currentPositionSecondsFlow.value = 0f
        currentTrackLyricsFlow.value = track.lyrics
        isFetchingLyricsFlow.value = false
        playerStateFlow.update {
            it.copy(
                currentTrack = track,
                durationSeconds = track.durationSeconds,
                isPlaying = true,
                loadingType = initialLoading
            )
        }
        playStartJob?.cancel()
        playStartJob = scope.launch(Dispatchers.Default) {
            playStartMutex.withLock {
                ensureActive()
                val list = queue ?: tracksFlow.value.ifEmpty { listOf(track) }
                playerManager.playTrack(
                    track = track,
                    contextTracks = list,
                    sourceType = PlaybackSourceType.ALL_SONGS,
                    sourceId = "library"
                )
            }
            withContext(Dispatchers.Main) {
                loadLyricsForTrack(track)
                syncPlayerState()
            }
        }
    }

    fun playTrackFromList(
        track: DownloadedTrack?,
        list: List<DownloadedTrack>,
        forceShuffle: Boolean = false,
        sourceType: PlaybackSourceType = PlaybackSourceType.ALL_SONGS,
        sourceId: String = "",
        sourceTitle: String = ""
    ) {
        if (list.isEmpty() && track == null) return
        latestUiPlaybackEpoch.incrementAndGet()
        // Queue entries may be online rows whose stream URL is resolved lazily at playback time.
        fun queueable(t: DownloadedTrack): Boolean =
            t.hasPlayableSource() || t.localFilePath.isNotBlank() ||
                com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(t)
        val isShuffleActive = forceShuffle || playerStateFlow.value.isShuffle
        val quickTarget = track?.takeIf { queueable(it) }
            ?: (if (isShuffleActive) com.anuj.obsidian.ui.player.SmartShuffleAlgorithms.pickRandomUniform(list) else list.firstOrNull())
            ?: return
        val initialLoading = if (playerManager.isLikelyLocalTrack(quickTarget)) PlaybackLoadingType.NONE else PlaybackLoadingType.NETWORK_BUFFERING
        currentPositionSecondsFlow.value = 0f
        currentTrackLyricsFlow.value = quickTarget.lyrics
        isFetchingLyricsFlow.value = false
        playerStateFlow.update {
            it.copy(
                currentTrack = quickTarget,
                durationSeconds = quickTarget.durationSeconds,
                isPlaying = true,
                isShuffle = isShuffleActive,
                loadingType = initialLoading
            )
        }
        playStartJob?.cancel()
        playStartJob = scope.launch(Dispatchers.Default) {
            val playableList = list.filter { queueable(it) }
            if (playableList.isEmpty()) {
                withContext(Dispatchers.Main) {
                    playerStateFlow.update { it.copy(isPlaying = false, loadingType = PlaybackLoadingType.NONE) }
                    playbackErrorMessageFlow.value = "No playable stream from this source"
                    showToast("No playable stream from this source", Toast.LENGTH_SHORT)
                }
                return@launch
            }
            playStartMutex.withLock {
                ensureActive()
                val (orderedList, startIndex) =
                    com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.ensureTrackInList(quickTarget, playableList)
                playerManager.playPlaylist(
                    tracks = orderedList,
                    startIndex = startIndex,
                    isShuffle = isShuffleActive,
                    sourceType = sourceType,
                    sourceId = sourceId,
                    sourceTitle = sourceTitle,
                    forceReshuffle = true
                )
            }
            withContext(Dispatchers.Main) {
                loadLyricsForTrack(quickTarget)
                syncPlayerState()
            }
        }
    }

    fun playFolder(folderPath: String, shuffle: Boolean = false) {
        scope.launch(Dispatchers.Default) {
            val (_, files) = getDirectoryContents(folderPath, false)
            val targetList = files.ifEmpty {
                tracksFlow.value.filter { it.localFilePath.startsWith(folderPath) }
            }
            if (targetList.isNotEmpty()) {
                val sourceName = folderPath.trimEnd('/').substringAfterLast('/').ifBlank { "Folder" }
                playTrackFromList(
                    track = if (shuffle) null else targetList.firstOrNull(),
                    list = targetList,
                    forceShuffle = shuffle,
                    sourceType = PlaybackSourceType.FOLDER,
                    sourceId = folderPath,
                    sourceTitle = sourceName
                )
            }
        }
    }

    fun toggleShuffle() {
        playerManager.toggleShuffle()
        val advMode = playerManager.getAdvancedShuffleMode()
        val smartMode = playerManager.getSmartShuffleMode()
        repository.persistAdvancedShuffleMode(advMode.name)
        repository.persistSmartShuffleMode(smartMode.name)
        invalidateUpcomingCache()
        syncPlayerState()
        if (playerManager.isShuffleEnabled()) {
            queueShuffleScrollRevisionFlow.value = queueShuffleScrollRevisionFlow.value + 1
        }
    }

    fun cycleAdvancedShuffleMode() {
        val modes = AdvancedShuffleMode.entries
        val current = playerStateFlow.value.shuffleMode
        val next = modes[(modes.indexOf(current) + 1) % modes.size]
        setAdvancedShuffleMode(next)
    }

    fun cycleAutoplayMode() {
        val modes = AutoplayMode.entries
        val current = playerStateFlow.value.autoplayMode
        val next = modes[(modes.indexOf(current) + 1) % modes.size]
        setAutoplayMode(next)
    }

    fun setAutoplayMode(mode: AutoplayMode) {
        playerManager.setAutoplayMode(mode)
        repository.persistAutoplayMode(mode.name)
        invalidateUpcomingCache()
        playerStateFlow.update { it.copy(autoplayMode = mode) }
        syncPlayerState()
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        if (clamped == playerStateFlow.value.speed) return
        playerManager.setPlaybackSpeed(clamped)
        playerStateFlow.update { it.copy(speed = clamped) }
    }

    fun setPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 2.0f)
        if (clamped == playerStateFlow.value.pitch) return
        playerManager.setPlaybackParameters(speed = playerStateFlow.value.speed, pitch = clamped)
        playerStateFlow.update { it.copy(pitch = clamped) }
    }

    fun setSpeedAndPitch(speed: Float, pitch: Float) {
        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
        if (clampedSpeed == playerStateFlow.value.speed && clampedPitch == playerStateFlow.value.pitch) return
        playerManager.setPlaybackParameters(speed = clampedSpeed, pitch = clampedPitch)
        playerStateFlow.update { it.copy(speed = clampedSpeed, pitch = clampedPitch) }
    }

    fun playQueueIndex(index: Int) {
        val played = playerManager.playQueueIndex(index) ?: return
        invalidateUpcomingCache()
        loadLyricsForTrack(played)
        syncPlayerState()
    }

    fun setAdvancedShuffleMode(mode: AdvancedShuffleMode) {
        playerManager.setAdvancedShuffleMode(mode)
        val smart = playerManager.getSmartShuffleMode()
        repository.persistAdvancedShuffleMode(mode.name)
        repository.persistSmartShuffleMode(smart.name)
        invalidateUpcomingCache()
        playerStateFlow.update {
            it.copy(
                shuffleMode = mode,
                smartShuffleMode = smart,
                isShuffle = mode != AdvancedShuffleMode.SHUFFLE_OFF
            )
        }
        syncPlayerState()
        if (mode != AdvancedShuffleMode.SHUFFLE_OFF) {
            queueShuffleScrollRevisionFlow.value = queueShuffleScrollRevisionFlow.value + 1
        }
    }

    fun setSmartShuffleMode(mode: ShuffleMode) {
        playerManager.setShuffleMode(mode)
        val adv = playerManager.getAdvancedShuffleMode()
        repository.persistSmartShuffleMode(mode.name)
        repository.persistAdvancedShuffleMode(adv.name)
        invalidateUpcomingCache()
        playerStateFlow.update {
            it.copy(
                smartShuffleMode = mode,
                shuffleMode = adv,
                isShuffle = mode != ShuffleMode.OFF
            )
        }
        syncPlayerState()
        if (mode != ShuffleMode.OFF) {
            queueShuffleScrollRevisionFlow.value = queueShuffleScrollRevisionFlow.value + 1
        }
    }
}
