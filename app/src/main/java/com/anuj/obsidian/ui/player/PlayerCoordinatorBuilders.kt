package com.anuj.obsidian.ui.player

import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.createNewPlaybackContext
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildErrorRecoveryHandler(): PlaybackErrorRecoveryHandler {
    return PlaybackErrorRecoveryHandler(
        context = context,
        scope = scope,
        playerLock = playerLock,
        activePlaybackRequestId = activePlaybackRequestId,
        resolvedStreamUrls = resolvedStreamUrls,
        getStreamCacheKey = ::getStreamCacheKey,
        queuePrefetchManager = queuePrefetchManager,
        isOfflineModeProvider = { isOfflineMode },
        currentPlayingTrackProvider = { currentPlayingTrack },
        setCurrentPlayingTrack = { updated -> currentPlayingTrack = updated },
        setCurrentLoadingType = { loading -> currentLoadingType = loading },
        isReleasedProvider = { isReleased },
        withPlayer = ::withPlayer,
        buildMediaItem = ::buildMediaItem,
        clampSeekTargetMs = ::clampSeekTargetMs,
        cancelBufferingWatchdog = { bufferingWatchdogJob?.cancel() },
        stopPlayingFlagsForUnrecoverableError = {
            isPlayingState = false
            playWhenReadyState = false
            currentLoadingType = PlaybackLoadingType.NONE
        },
        emitAuthoritativeState = ::emitAuthoritativeState,
        skipToNextInternal = ::skipToNextInternal,
        pausePlayer = ::pause,
        onLoadingStateChanged = { loading -> onLoadingStateCallback?.invoke(loading) },
        onErrorMessage = { msg -> onErrorMessageCallback?.invoke(msg) },
        onError = { onErrorCallback?.invoke() }
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildDualDeckAutoMixCoordinator(): DualDeckAutoMixCoordinator {
    return DualDeckAutoMixCoordinator(
        context = context,
        scope = scope,
        mainHandler = mainHandler,
        playerLock = playerLock,
        dualDeckEngine = dualDeckEngine,
        musicAudioAttributes = musicAudioAttributes,
        activePlaybackRequestId = activePlaybackRequestId,
        isReleasedProvider = { isReleased },
        isPlayingStateProvider = { isPlayingState },
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentQueueEntryProvider = { currentQueueEntry },
        currentRepeatModeProvider = { currentRepeatMode },
        currentPlaybackSpeedProvider = { currentPlaybackSpeed },
        currentPlaybackPitchProvider = { currentPlaybackPitch },
        sleepFadeMultiplierProvider = { sleepFadeMultiplier },
        isShuffleEnabledProvider = ::isShuffleEnabled,
        getExplicitQueueProvider = ::getExplicitQueue,
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        resolveExoPlayerRepeatMode = ::resolveExoPlayerRepeatMode,
        withPlayer = ::withPlayer,
        getPrimaryExoPlayer = { exoPlayerInstance },
        setPrimaryExoPlayer = { newPrimary -> exoPlayerInstance = newPrimary },
        updatePrimaryStateOnPromote = { baseVol, pbState ->
            basePlaybackVolume = baseVol
            currentPlaybackState = pbState
            isPlayingState = true
            playWhenReadyState = true
        },
        setBasePlaybackVolume = { newVol -> basePlaybackVolume = newVol },
        resolveTrackMediaUri = ::resolveTrackMediaUri,
        getNextUpcomingEntries = ::getNextUpcomingEntries,
        buildMediaItem = ::buildMediaItem,
        buildMediaSourceFactory = ::buildMediaSourceFactory,
        commitPlaybackTransition = ::commitPlaybackTransition,
        applyOffloadPreferences = { applyOffloadPreferences() },
        setupPrimaryEnhancer = ::setupPrimaryEnhancer,
        ensureServiceStarted = ::ensureServiceStarted,
        onCompletionCallbackProvider = { onCompletionCallback },
        playerListener = playerListener,
        analyticsListener = analyticsListener,
        trackEndAdvanceGate = trackEndAdvanceGate,
        onAutoTransitionTimestampUpdated = { ts -> lastAutoTransitionTimestamp = ts }
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildProgressTracker(): PlaybackProgressTracker {
    return PlaybackProgressTracker(
        context = context,
        scope = scope,
        dualDeckEngine = dualDeckEngine,
        activePlaybackRequestId = activePlaybackRequestId,
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentRepeatModeProvider = { currentRepeatMode },
        currentPlaybackSpeedProvider = { currentPlaybackSpeed },
        sleepFadeMultiplierProvider = { sleepFadeMultiplier },
        basePlaybackVolumeProvider = { basePlaybackVolume },
        crossfadeDurationSecProvider = { crossfadeDurationSec },
        scrobbleStartedEpochSecProvider = { progressTracker.scrobbleStartedEpochSec },
        abLoopStartProvider = { configHelper.abLoopStartMsFlow.value },
        abLoopEndProvider = { configHelper.abLoopEndMsFlow.value },
        isSettlingSeek = ::isSettlingSeek,
        withPlayer = ::withPlayer,
        seekToSec = ::seekTo,
        onObservedPositionSampled = { currentMs, bufferedAheadMs, playerDurMs, fallbackDurSec ->
            streamAndPositionHelper.lastObservedPlayerPosMs = currentMs
            streamAndPositionHelper.lastObservedBufferedAheadMs = bufferedAheadMs
            if (playerDurMs > 0L) {
                streamAndPositionHelper.lastKnownDurationSec = (playerDurMs / 1000L).toInt()
                playerDurMs
            } else {
                (streamAndPositionHelper.lastKnownDurationSec.takeIf { it > 0 } ?: fallbackDurSec) * 1000L
            }
        },
        onProgressCallbackProvider = { onProgressCallback },
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        cueNextTrackForDualDeckAutoMix = { trackId, reqId ->
            dualDeckAutoMixCoordinator.cueNextTrackForDualDeckAutoMix(trackId, reqId)
        },
        promoteDualDeckSecondaryDeck = {
            dualDeckAutoMixCoordinator.promoteDualDeckSecondaryDeck()
        },
        updateTrackLyrics = ::updateTrackLyrics
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildTransportCoordinator(): PlayerTransportCoordinator {
    return PlayerTransportCoordinator(
        context = context,
        scope = scope,
        mainHandler = mainHandler,
        playerLock = playerLock,
        shuffleManager = shuffleManager,
        dualDeckEngine = dualDeckEngine,
        queuePrefetchManager = queuePrefetchManager,
        activePlaybackRequestId = activePlaybackRequestId,
        activePrefetchRequestId = activePrefetchRequestId,
        resolvedStreamUrls = resolvedStreamUrls,
        recentAutoplayTrackIds = recentAutoplayTrackIds,
        getStreamCacheKey = ::getStreamCacheKey,
        recordAutoplayTrackLocked = ::recordAutoplayTrackLocked,
        isReleasedProvider = { isReleased },
        allLibraryTracksProvider = { allLibraryTracks },
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentQueueEntryProvider = { currentQueueEntry },
        currentRepeatModeProvider = { currentRepeatMode },
        autoplayModeProvider = { autoplayMode },
        isPlayingStateProvider = { isPlayingState },
        playWhenReadyStateProvider = { playWhenReadyState },
        currentPlaybackSpeedProvider = { currentPlaybackSpeed },
        currentPlaybackPitchProvider = { currentPlaybackPitch },
        getNextRecommendedTrackProvider = { nextRecommendedTrackProvider },
        isOfflineModeProvider = { isOfflineMode },
        getOnlineChartTracksProvider = { onlineChartTracksProvider },
        getOnEarlySkipCallback = { onEarlySkipCallback },
        getOnLoadingStateCallback = { onLoadingStateCallback },
        getOnProgressCallback = { onProgressCallback },
        getCurrentPositionMs = ::getCurrentPositionMs,
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        withPlayer = ::withPlayer,
        postMainOutsideLock = { block -> postMainOutsideLock(block) },
        internalPlayQueueEntry = ::internalPlayQueueEntry,
        internalPlayTrack = ::internalPlayTrack,
        playTrackSimple = { tr -> playTrack(tr) },
        registerDirectStreamUrl = ::registerDirectStreamUrl,
        cancelJobsOnPause = { bufferingWatchdogJob?.cancel() },
        cancelJobsOnStop = {
            pendingLazyRestoreEntry = null
            pendingLazyRestorePosSec = 0f
            prefetchNextJob?.cancel()
        },
        cancelDualDeckAutoMixIfActive = ::cancelDualDeckAutoMixIfActive,
        consumePendingLazyRestore = {
            val entry = pendingLazyRestoreEntry
            if (entry != null) {
                val pos = pendingLazyRestorePosSec
                pendingLazyRestoreEntry = null
                pendingLazyRestorePosSec = 0f
                entry to pos
            } else {
                null
            }
        },
        peekPendingLazyRestore = { pendingLazyRestoreEntry },
        setPendingLazyRestorePosSec = { pos -> pendingLazyRestorePosSec = pos },
        applyPauseStateLocked = {
            currentPlayJob?.cancel()
            currentPlayJob = null
            pendingTransitionRequestId.set(0L)
            isPlayingState = false
            playWhenReadyState = false
            currentLoadingType = PlaybackLoadingType.NONE
        },
        applyPlayingStateFlags = { playing, pwr ->
            isPlayingState = playing
            playWhenReadyState = pwr
        },
        setSleepFadeMultiplier = { mult -> sleepFadeMultiplier = mult },
        setSkipPlaybackParameters = { spd, pt ->
            currentPlaybackSpeed = spd
            currentPlaybackPitch = pt
        },
        setSeekTrackingValues = { target, obs, base, settled, commit, seeking ->
            if (target != null) lastSeekTargetPositionMs = target
            if (obs != null) streamAndPositionHelper.lastObservedPlayerPosMs = obs
            if (base != null) streamAndPositionHelper.seekBasePositionMs = base
            if (settled != null) streamAndPositionHelper.seekSettledByDiscontinuity = settled
            if (commit != null) lastSeekCommitTimeMs = commit
            if (seeking != null) isUserSeeking = seeking
        },
        startProgressTracker = ::startProgressTracker,
        cancelProgressTracker = { progressTracker.cancel() },
        applyOffloadPreferences = { applyOffloadPreferences() },
        emitAuthoritativeState = ::emitAuthoritativeState
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildQueueOperationsHelper(): PlayerQueueOperationsHelper {
    return PlayerQueueOperationsHelper(
        playerLock = playerLock,
        shuffleManager = shuffleManager,
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentQueueEntryProvider = { currentQueueEntry },
        currentRepeatModeProvider = { currentRepeatMode },
        isPlayingStateProvider = { isPlayingState },
        currentLoadingTypeProvider = { currentLoadingType },
        onQueueChangedCallbackProvider = { onQueueChangedCallback },
        onTrackTransitionedCallbackProvider = { onTrackTransitionedCallback },
        withPlayer = ::withPlayer,
        updateNextMediaItemInExoPlayer = { updateNextMediaItemInExoPlayer() },
        emitAuthoritativeState = ::emitAuthoritativeState,
        internalPlayQueueEntry = ::internalPlayQueueEntry,
        getCurrentPositionMs = ::getCurrentPositionMs,
        getPreviousTrackPreview = ::getPreviousTrackPreview,
        getNextTrackPreview = ::getNextTrackPreview,
        onShuffleOrRepeatChanged = ::notifyPlaybackPreferencesChanged
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildEntryTransitionCoordinator(): PlayerEntryTransitionCoordinator {
    return PlayerEntryTransitionCoordinator(
        tag = AudioPlayerManager.TAG,
        context = context,
        scope = scope,
        playerLock = playerLock,
        shuffleManager = shuffleManager,
        dualDeckEngine = dualDeckEngine,
        queuePrefetchManager = queuePrefetchManager,
        dualDeckAutoMixCoordinatorProvider = { dualDeckAutoMixCoordinator },
        errorRecoveryHandlerProvider = { errorRecoveryHandler },
        progressTrackerProvider = { progressTracker },
        activePlaybackRequestId = activePlaybackRequestId,
        activePrefetchRequestId = activePrefetchRequestId,
        pendingTransitionRequestId = pendingTransitionRequestId,
        trackEndAdvanceGate = trackEndAdvanceGate,
        resolvedStreamUrls = resolvedStreamUrls,
        getStreamCacheKey = ::getStreamCacheKey,
        exoPlayerProvider = { exoPlayerInstance },
        isReleasedProvider = { isReleased },
        setIsReleased = { isReleased = it },
        isOfflineModeProvider = { isOfflineMode },
        isGaplessEnabledProvider = { isGaplessEnabled },
        currentPlaybackStateProvider = { currentPlaybackState },
        currentRepeatModeProvider = { currentRepeatMode },
        currentPlaybackSpeedProvider = { currentPlaybackSpeed },
        currentPlaybackPitchProvider = { currentPlaybackPitch },
        currentPlayingTrackProvider = { currentPlayingTrack },
        setCurrentPlayingTrack = { currentPlayingTrack = it },
        currentQueueEntryProvider = { currentQueueEntry },
        setCurrentQueueEntry = { currentQueueEntry = it },
        clearPendingLazyRestore = {
            pendingLazyRestoreEntry = null
            pendingLazyRestorePosSec = 0f
        },
        isPendingLazyRestoreActive = { pendingLazyRestoreEntry != null },
        setTransitionFlagsLocked = { autoPlay, loading, initialPosMs, durationSec ->
            isPlayingState = autoPlay
            playWhenReadyState = autoPlay
            if (loading != null) currentLoadingType = loading
            streamAndPositionHelper.lastObservedPlayerPosMs = initialPosMs
            lastSeekTargetPositionMs = initialPosMs
            streamAndPositionHelper.seekBasePositionMs = initialPosMs
            lastSeekCommitTimeMs = 0L
            if (durationSec != null) streamAndPositionHelper.lastKnownDurationSec = durationSec
            isUserSeeking = false
            streamAndPositionHelper.seekSettledByDiscontinuity = true
        },
        setCurrentLoadingType = { currentLoadingType = it },
        setLastAutoTransitionTimestamp = { lastAutoTransitionTimestamp = it },
        setCurrentPlayJob = { currentPlayJob = it },
        isCurrentPlayJobActive = { currentPlayJob?.isActive == true },
        getCurrentPlayJob = { currentPlayJob },
        getPrefetchNextJob = { prefetchNextJob },
        setPrefetchNextJob = { prefetchNextJob = it },
        isLikelyLocalTrack = ::isLikelyLocalTrack,
        hasHealthyPlaybackBufferHeadroom = ::hasHealthyPlaybackBufferHeadroom,
        isSameTrack = ::isSameTrack,
        getExplicitQueue = ::getExplicitQueue,
        getDurationSeconds = ::getDurationSeconds,
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        resolveTrackMediaUri = ::resolveTrackMediaUri,
        getNextUpcomingEntries = ::getNextUpcomingEntries,
        buildMediaItem = ::buildMediaItem,
        withPlayer = ::withPlayer,
        withPlayerSuspend = ::withPlayerSuspend,
        clearAbLoop = ::clearAbLoop,
        cancelDualDeckAutoMixIfActive = ::cancelDualDeckAutoMixIfActive,
        ensureServiceStarted = ::ensureServiceStarted,
        startProgressTracker = ::startProgressTracker,
        setupPrimaryEnhancer = { sid -> setupPrimaryEnhancer(sid) },
        skipToNextInternal = ::skipToNextInternal,
        emitAuthoritativeState = ::emitAuthoritativeState,
        getOnProgressCallback = { onProgressCallback },
        getOnLoadingStateCallback = { onLoadingStateCallback },
        getOnQueueChangedCallback = { onQueueChangedCallback },
        getOnErrorCallback = { onErrorCallback },
        getOnErrorMessageCallback = { onErrorMessageCallback },
        getOnTrackTransitionedCallback = { onTrackTransitionedCallback },
        getOnTrackFormatUpdatedCallback = { onTrackFormatUpdatedCallback }
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildStreamAndPositionHelper(): PlayerStreamAndPositionHelper {
    return PlayerStreamAndPositionHelper(
        context = context,
        playerLock = playerLock,
        resolvedStreamUrls = resolvedStreamUrls,
        exoPlayerProvider = { exoPlayerInstance },
        queuePrefetchManager = queuePrefetchManager,
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentPlaybackStateProvider = { currentPlaybackState },
        isPlayingStateProvider = { isPlayingState },
        isUserSeekingProvider = { isUserSeeking },
        lastSeekCommitTimeMsProvider = { lastSeekCommitTimeMs },
        lastSeekTargetPositionMsProvider = { lastSeekTargetPositionMs }
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildConfigHelper(): PlayerAudioConfigHelper {
    return PlayerAudioConfigHelper(
        tag = AudioPlayerManager.TAG,
        scope = scope,
        mainHandler = mainHandler,
        playerLock = playerLock,
        dualDeckEngine = dualDeckEngine,
        dualDeckAutoMixCoordinatorProvider = { dualDeckAutoMixCoordinator },
        volumeNormalizationController = volumeNormalizationController,
        audioFocusCoordinatorProvider = { audioFocusCoordinator },
        exoPlayerProvider = { exoPlayerInstance },
        isReleasedProvider = { isReleased },
        currentPlayingTrackProvider = { currentPlayingTrack },
        currentQueueEntryProvider = { currentQueueEntry },
        getExplicitQueue = ::getExplicitQueue,
        isShuffleEnabled = ::isShuffleEnabled,
        currentPlaybackSpeedProvider = { currentPlaybackSpeed },
        currentPlaybackPitchProvider = { currentPlaybackPitch },
        isGaplessEnabledProvider = { isGaplessEnabled },
        setGaplessState = { enabled, crossfadeSec ->
            isGaplessEnabled = enabled
            crossfadeDurationSec = crossfadeSec
        },
        setHeadsetState = { autoresume, fadeOut, fadeOutDur ->
            headsetAutoresume = autoresume
            headsetFadeOutOnDisconnect = fadeOut
            headsetFadeOutDurationSec = fadeOutDur
        },
        setBasePlaybackVolume = { newBaseVol -> basePlaybackVolume = newBaseVol },
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        withPlayer = ::withPlayer,
        updateNextMediaItemInExoPlayer = { updateNextMediaItemInExoPlayer() },
        cancelDualDeckAutoMixIfActive = ::cancelDualDeckAutoMixIfActive
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.buildPlayerListener(): Player.Listener {
    return PlayerListenerBridge.createPlayerListener(
        tag = AudioPlayerManager.TAG,
        context = context,
        scope = scope,
        playerLock = playerLock,
        exoPlayerProvider = { exoPlayerInstance },
        dualDeckEngine = dualDeckEngine,
        dualDeckAutoMixCoordinatorProvider = { dualDeckAutoMixCoordinator },
        errorRecoveryHandlerProvider = { errorRecoveryHandler },
        audioFocusCoordinatorProvider = { audioFocusCoordinator },
        progressTrackerProvider = { progressTracker },
        activePlaybackRequestId = activePlaybackRequestId,
        trackEndAdvanceGate = trackEndAdvanceGate,
        isGaplessEnabledProvider = { isGaplessEnabled },
        isPlayingStateProvider = { isPlayingState },
        setIsPlayingState = { isPlayingState = it },
        playWhenReadyStateProvider = { playWhenReadyState },
        setPlayWhenReadyState = { playWhenReadyState = it },
        currentPlaybackStateProvider = { currentPlaybackState },
        setCurrentPlaybackState = { currentPlaybackState = it },
        setCurrentRepeatMode = { currentRepeatMode = it },
        setCurrentLoadingType = { currentLoadingType = it },
        currentPlayingTrackProvider = { currentPlayingTrack },
        isLikelyLocalTrack = ::isLikelyLocalTrack,
        isUserSeekingProvider = { isUserSeeking },
        setIsUserSeeking = { isUserSeeking = it },
        setSeekSettledByDiscontinuity = { streamAndPositionHelper.seekSettledByDiscontinuity = it },
        setLastObservedPlayerPosMs = { streamAndPositionHelper.lastObservedPlayerPosMs = it },
        setLastSeekStateOnAutoTransition = {
            lastSeekCommitTimeMs = 0L
            lastSeekTargetPositionMs = 0L
            streamAndPositionHelper.seekBasePositionMs = 0L
            streamAndPositionHelper.lastObservedPlayerPosMs = 0L
        },
        setLastKnownDurationSec = { streamAndPositionHelper.lastKnownDurationSec = it },
        isTransitionInFlightProvider = { reqId ->
            currentPlayJob?.isActive == true || (pendingTransitionRequestId.get() == reqId && reqId > 0L)
        },
        isCurrentPlayJobActive = { currentPlayJob?.isActive == true },
        getBufferingWatchdogJob = { bufferingWatchdogJob },
        setBufferingWatchdogJob = { bufferingWatchdogJob = it },
        computeTargetDeckVolume = ::computeTargetDeckVolume,
        withPlayer = ::withPlayer,
        flushPendingOffloadPreferences = ::flushPendingOffloadPreferences,
        handleAutoTransition = ::handleAutoTransition,
        setupPrimaryEnhancer = { sid -> setupPrimaryEnhancer(sid) },
        startProgressTracker = ::startProgressTracker,
        updateCurrentTrackRealFormat = ::updateCurrentTrackRealFormat,
        advanceAfterTrackEnd = ::advanceAfterTrackEnd,
        emitAuthoritativeState = ::emitAuthoritativeState,
        getOnProgressCallback = { onProgressCallback },
        getOnLoadingStateCallback = { onLoadingStateCallback },
        getOnCompletionCallback = { onCompletionCallback }
    )
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.performPlayContext(
    context: PlaybackContext,
    startIndex: Int,
    startPositionSec: Float,
    isShuffle: Boolean,
    repeatMode: Int,
    autoPlay: Boolean,
    forceReshuffle: Boolean
) {
    if (context.isEmpty) return
    val safeIndex = if (startIndex in context.tracks.indices) startIndex else 0
    val track = context.tracks.getOrNull(safeIndex) ?: return
    synchronized(playerLock) {
        val activeSmart = shuffleManager.getSmartShuffleMode()
        val preservedMode = if (isShuffle) {
            shuffleManager.getShuffleTraversal().mode.takeIf { it != AdvancedShuffleMode.SHUFFLE_OFF }
                ?: AdvancedShuffleMode.SHUFFLE_ALL
        } else {
            AdvancedShuffleMode.SHUFFLE_OFF
        }
        val reshuffleSeqBefore = shuffleManager.getReshuffleSequence()
        shuffleManager.setPlaybackContext(
            context = context,
            startIndex = safeIndex,
            shuffle = isShuffle,
            shuffleMode = preservedMode,
            forceReshuffle = forceReshuffle
        )
        // setPlaybackContext already rebuilt with activeSmart (bumping the sequence)
        // unless it reused the existing order for the same context; only then rebuild.
        if (isShuffle && activeSmart != ShuffleMode.OFF && activeSmart != ShuffleMode.ALL &&
            shuffleManager.getReshuffleSequence() == reshuffleSeqBefore
        ) {
            shuffleManager.setShuffleMode(activeSmart, track)
        }
        currentRepeatMode = repeatMode
        autoplayMode = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> AutoplayMode.REPEAT_ONE
            Player.REPEAT_MODE_ALL -> AutoplayMode.REPEAT_ALL
            else -> if (autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY) {
                AutoplayMode.AUTOPLAY_LIBRARY
            } else {
                AutoplayMode.STOP_AFTER_TRACK
            }
        }
    }
    val exoRepeat = resolveExoPlayerRepeatMode(repeatMode)
    withPlayer {
        this.repeatMode = exoRepeat
        this.shuffleModeEnabled = false
    }
    internalPlayTrack(track, startPositionSec, autoPlay = autoPlay, skipHistoryPush = true)
    emitAuthoritativeState()
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.performPlayTrack(
    track: DownloadedTrack,
    directStreamUrl: String,
    contextTracks: List<DownloadedTrack>?,
    sourceType: PlaybackSourceType,
    sourceId: String
) {
    if (directStreamUrl.isNotBlank()) registerDirectStreamUrl(track, directStreamUrl)
    val preparedContext = if (contextTracks != null) {
        val (orderedTracks, idx) = PlaybackQueueResolutionHelper.ensureTrackInList(track, contextTracks)
        idx to createNewPlaybackContext(
            sourceType = sourceType,
            sourceId = sourceId,
            tracks = orderedTracks,
            contextPosition = idx
        )
    } else null

    val selectedEntry: QueueEntry = synchronized(playerLock) {
        if (preparedContext != null) {
            val (idx, context) = preparedContext
            val activeSmart = shuffleManager.getSmartShuffleMode()
            val shuffleOn = shuffleManager.isShuffleEnabled()
            val reshuffleSeqBefore = shuffleManager.getReshuffleSequence()
            shuffleManager.setPlaybackContext(context, idx, shuffleOn, shuffleManager.getShuffleTraversal().mode, forceReshuffle = true)
            if (shuffleOn && activeSmart != ShuffleMode.OFF && activeSmart != ShuffleMode.ALL &&
                shuffleManager.getReshuffleSequence() == reshuffleSeqBefore
            ) {
                shuffleManager.setShuffleMode(activeSmart, track)
            }
            context.entries.getOrNull(idx) ?: track.toQueueEntry()
        } else {
            shuffleManager.getPlaybackContext().entries.find { isSameTrack(it.track, track) } ?: track.toQueueEntry()
        }
    }
    internalPlayQueueEntry(selectedEntry, 0f, autoPlay = true)
}

@OptIn(UnstableApi::class)
internal fun AudioPlayerManager.performRelease() {
    var jobsToCancel: List<Job?> = emptyList()
    var resolutionsToCancel: List<Deferred<String>> = emptyList()
    val primaryToRelease: ExoPlayer? = synchronized(playerLock) {
        if (isReleased) return
        isReleased = true

        val primary = exoPlayerInstance
        exoPlayerInstance = null

        jobsToCancel = listOf(
            currentPlayJob,
            prefetchNextJob,
            bufferingWatchdogJob,
            offloadObserverJob,
            usbDeviceObserverJob
        )
        currentPlayJob = null
        prefetchNextJob = null
        bufferingWatchdogJob = null
        offloadObserverJob = null
        usbDeviceObserverJob = null

        resolvedStreamUrls.clear()
        resolutionsToCancel = activeResolutions.values.toList()
        activeResolutions.clear()
        pendingTransitionRequestId.set(0L)
        trackEndAdvanceGate.reset()
        primary
    }

    // Cancel background jobs and tear down auxiliary audio subsystems outside playerLock.
    jobsToCancel.forEach { it?.cancel() }
    resolutionsToCancel.forEach { it.cancel() }
    runCatching { volumeNormalizationController.release() }
        .onFailure { Log.w("AudioPlayerManager", "volumeNormalizationController.release failed: ${it.message}") }
    runCatching { dualDeckEngine.unregisterDeckProcessor(primaryToRelease) }
        .onFailure { Log.w("AudioPlayerManager", "dualDeckEngine.unregisterDeckProcessor failed: ${it.message}") }
    progressTracker.cancel()
    dualDeckAutoMixCoordinator.cancelJobs()
    transportCoordinator.cancelSleepFade()
    dualDeckEngine.releaseSecondaryDeck()
    queuePrefetchManager.release()

    mainHandler.removeCallbacksAndMessages(null)
    if (primaryToRelease != null) {
        val releasePrimary = Runnable {
            try {
                primaryToRelease.removeAnalyticsListener(analyticsListener)
                primaryToRelease.release()
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                ObsidianCrashLogger.logException(e, "AudioPlayerManager.release")
                Log.e("AudioPlayerManager", "Error releasing player: ${e.message}")
            } finally {
                ObsidianCacheDataSourceFactory.unregisterActivePlayer(primaryToRelease)
                ObsidianCacheDataSourceFactory.releaseSharedCacheIfIdle()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releasePrimary.run()
        } else {
            mainHandler.post(releasePrimary)
        }
    } else {
        ObsidianCacheDataSourceFactory.releaseSharedCacheIfIdle()
    }
    clearCallbacks()
    runCatching { audioFocusCoordinator.release() }

    ObsidianDspEngine.releaseAudioEffects()
    HardwareVisualizerBuffer.releaseHardwareVisualizer()
    AudioAnalysisEngine.detachAudioSession()
    AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
}
