package com.anuj.obsidian.ui.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong

/**
 * Modular ExoPlayer [AnalyticsListener] and [Player.Listener] builder extracted from [AudioPlayerManager].
 * Preserves buffering watchdog, seek-settle tracking, Dual-Deck promotion, format inspection,
 * and offload deferred updates cleanly outside the main manager class.
 */
@OptIn(UnstableApi::class)
internal object PlayerListenerBridge {

    fun createAnalyticsListener(
        updateCurrentTrackRealFormat: (Format) -> Unit
    ): AnalyticsListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            updateCurrentTrackRealFormat(format)
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig
        ) {
            UsbDacOutputManager.recordAudioSinkStats(
                sampleRateHz = audioTrackConfig.sampleRate,
                encoding = audioTrackConfig.encoding,
                channelCount = Integer.bitCount(audioTrackConfig.channelConfig).coerceAtLeast(1),
                isOffload = audioTrackConfig.offload,
                isTunneling = audioTrackConfig.tunneling
            )
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long
        ) {
            UsbDacOutputManager.recordAudioUnderrun()
            AudioLatencyDiagnosticEngine.recordRuntimeUnderrun(
                bufferSize = bufferSize,
                bufferSizeMs = bufferSizeMs,
                elapsedSinceLastFeedMs = elapsedSinceLastFeedMs
            )
        }
    }

    fun createPlayerListener(
        tag: String,
        context: Context,
        scope: CoroutineScope,
        playerLock: Any,
        exoPlayerProvider: () -> ExoPlayer?,
        dualDeckEngine: ObsidianDualDeckEngine,
        dualDeckAutoMixCoordinatorProvider: () -> DualDeckAutoMixCoordinator,
        errorRecoveryHandlerProvider: () -> PlaybackErrorRecoveryHandler,
        audioFocusCoordinatorProvider: () -> AudioFocusCoordinator,
        progressTrackerProvider: () -> PlaybackProgressTracker,
        activePlaybackRequestId: AtomicLong,
        trackEndAdvanceGate: com.anuj.obsidian.audio.gapless.GaplessPlaybackCoordinator.TrackEndAdvanceGate,
        isGaplessEnabledProvider: () -> Boolean,
        isPlayingStateProvider: () -> Boolean,
        setIsPlayingState: (Boolean) -> Unit,
        playWhenReadyStateProvider: () -> Boolean,
        setPlayWhenReadyState: (Boolean) -> Unit,
        currentPlaybackStateProvider: () -> Int,
        setCurrentPlaybackState: (Int) -> Unit,
        setCurrentRepeatMode: (Int) -> Unit,
        setCurrentLoadingType: (PlaybackLoadingType) -> Unit,
        currentPlayingTrackProvider: () -> DownloadedTrack?,
        isLikelyLocalTrack: (DownloadedTrack?) -> Boolean,
        isUserSeekingProvider: () -> Boolean,
        setIsUserSeeking: (Boolean) -> Unit,
        setSeekSettledByDiscontinuity: (Boolean) -> Unit,
        setLastObservedPlayerPosMs: (Long) -> Unit,
        setLastSeekStateOnAutoTransition: () -> Unit,
        setLastKnownDurationSec: (Int) -> Unit,
        isTransitionInFlightProvider: (Long) -> Boolean,
        isCurrentPlayJobActive: () -> Boolean,
        getBufferingWatchdogJob: () -> Job?,
        setBufferingWatchdogJob: (Job?) -> Unit,
        computeTargetDeckVolume: () -> Float,
        withPlayer: (ExoPlayer.() -> Unit) -> Unit,
        flushPendingOffloadPreferences: () -> Unit,
        handleAutoTransition: () -> Unit,
        setupPrimaryEnhancer: (Int) -> Unit,
        startProgressTracker: (Long, Long, Int) -> Unit,
        updateCurrentTrackRealFormat: (Format) -> Unit,
        advanceAfterTrackEnd: () -> Unit,
        emitAuthoritativeState: () -> Unit,
        getOnProgressCallback: () -> ((Float, Int) -> Unit)?,
        getOnLoadingStateCallback: () -> ((PlaybackLoadingType) -> Unit)?,
        getOnCompletionCallback: () -> (() -> Unit)?
    ): Player.Listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.TRACK_CHANGED)
            flushPendingOffloadPreferences()
            if (!dualDeckEngine.isAutoMixInProgress) {
                val steadyTarget = computeTargetDeckVolume()
                withPlayer {
                    if (kotlin.math.abs(this.volume - steadyTarget) > 0.005f) {
                        this.volume = steadyTarget
                    }
                }
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                errorRecoveryHandlerProvider().networkRetryCount = 0
                setLastSeekStateOnAutoTransition()
                setIsUserSeeking(false)
                setSeekSettledByDiscontinuity(true)
                handleAutoTransition()
            }
            ObsidianPlaybackService.updateNotification()
            emitAuthoritativeState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                setSeekSettledByDiscontinuity(true)
                val newPosMs = newPosition.positionMs.coerceAtLeast(0L)
                setLastObservedPlayerPosMs(newPosMs)
                if (!isUserSeekingProvider()) {
                    val activeTrack = currentPlayingTrackProvider()
                    val durMs = exoPlayerProvider()?.duration?.takeIf { it > 0L }
                        ?: ((activeTrack?.durationSeconds ?: 0) * 1000L)
                    getOnProgressCallback()?.invoke(newPosMs / 1000f, (durMs / 1000L).toInt())
                    if (activeTrack != null) {
                        ObsidianWidgetProvider.updateProgressTickIfNeeded(
                            context = context,
                            track = activeTrack,
                            positionMs = newPosMs,
                            durationMs = durMs.coerceAtLeast(1000L),
                            isPlaying = isPlayingStateProvider() || playWhenReadyStateProvider(),
                            force = true
                        )
                    }
                }
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId > 0) {
                if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "Audio session ID changed to $audioSessionId; re-attaching DSP and visualizer")
                setupPrimaryEnhancer(audioSessionId)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            setIsPlayingState(isPlaying)
            setPlayWhenReadyState(exoPlayerProvider()?.playWhenReady ?: isPlaying)
            HardwareVisualizerBuffer.onPlaybackStateChanged(
                if (isPlaying) AudioPlaybackState.PLAYING else AudioPlaybackState.PAUSED
            )
            ObsidianPlaybackService.updateNotification()
            ObsidianPlaybackTileService.requestTileUpdate(context)
            currentPlayingTrackProvider()?.let { track ->
                val curPosMs = exoPlayerProvider()?.currentPosition?.coerceAtLeast(0L) ?: 0L
                val curDurMs = exoPlayerProvider()?.duration?.takeIf { it > 0L }
                    ?: (track.durationSeconds.coerceAtLeast(1) * 1000L)
                ObsidianWidgetProvider.updateProgressTickIfNeeded(
                    context = context,
                    track = track,
                    positionMs = curPosMs,
                    durationMs = curDurMs,
                    isPlaying = isPlaying,
                    force = true
                )
            }
            if (isPlaying) {
                errorRecoveryHandlerProvider().networkRetryCount = 0
                currentPlayingTrackProvider()?.let { track ->
                    startProgressTracker(track.id, activePlaybackRequestId.get(), track.durationSeconds)
                }
            } else {
                progressTrackerProvider().cancel()
                flushPendingOffloadPreferences()
            }
            emitAuthoritativeState()
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (exoPlayerProvider()?.playbackState != Player.STATE_READY) return
            for (group in tracks.groups) {
                if (group.type == C.TRACK_TYPE_AUDIO && group.isSelected) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            updateCurrentTrackRealFormat(group.getTrackFormat(i))
                        }
                    }
                }
            }
            emitAuthoritativeState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                setCurrentRepeatMode(Player.REPEAT_MODE_ONE)
            }
            emitAuthoritativeState()
        }

        override fun onPlaybackStateChanged(state: Int) {
            setCurrentPlaybackState(state)
            if (state == Player.STATE_ENDED) {
                errorRecoveryHandlerProvider().networkRetryCount = 0
                getBufferingWatchdogJob()?.cancel()
                flushPendingOffloadPreferences()
                setCurrentLoadingType(PlaybackLoadingType.NONE)
                getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                val completedReqId = activePlaybackRequestId.get()
                if (!isTransitionInFlightProvider(completedReqId)) {
                    val canPromoteAutoMix = dualDeckEngine.isActive &&
                        dualDeckEngine.isAutoMixInProgress &&
                        dualDeckEngine.cuedDeckState?.isReady == true &&
                        // Only hand off to a deck that is actually rendering; otherwise the
                        // regular gapless advance below takes the transition instead.
                        dualDeckEngine.secondaryDeckPlayer?.isPlaying == true
                    if (canPromoteAutoMix) {
                        dualDeckAutoMixCoordinatorProvider().promoteDualDeckSecondaryDeck()
                        return
                    }
                    if (trackEndAdvanceGate.tryClaimTrackEndAdvance(completedReqId)) {
                        // Fire completion first: advanceAfterTrackEnd() synchronously swaps
                        // currentPlayingTrack to the incoming track, and the completion
                        // consumer reads it asynchronously.
                        getOnCompletionCallback()?.invoke()
                        advanceAfterTrackEnd()
                    }
                }
                HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
                AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
                if (!isPlayingStateProvider() && !playWhenReadyStateProvider()) {
                    currentPlayingTrackProvider()?.let { endedTrack ->
                        val endedDurMs = exoPlayerProvider()?.duration?.takeIf { it > 0L }
                            ?: (endedTrack.durationSeconds.coerceAtLeast(1) * 1000L)
                        ObsidianWidgetProvider.updateProgressTickIfNeeded(
                            context = context,
                            track = endedTrack,
                            positionMs = 0L,
                            durationMs = endedDurMs,
                            isPlaying = false,
                            force = true
                        )
                    }
                }
            } else if (state == Player.STATE_BUFFERING) {
                val loading = if (isLikelyLocalTrack(currentPlayingTrackProvider())) {
                    PlaybackLoadingType.LOCAL_STORAGE_IO
                } else {
                    PlaybackLoadingType.NETWORK_BUFFERING
                }
                setCurrentLoadingType(loading)
                getOnLoadingStateCallback()?.invoke(loading)
                HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.BUFFERING)
                AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.BUFFERING)
                getBufferingWatchdogJob()?.cancel()
                val job = scope.safeLaunch("BufferingWatchdog", Dispatchers.Main) {
                    delay(6500L)
                    if (currentPlaybackStateProvider() == Player.STATE_BUFFERING &&
                        (isPlayingStateProvider() || playWhenReadyStateProvider())
                    ) {
                        Log.w(tag, "STATE_BUFFERING watchdog elapsed (6.5s). Resuming without pipeline flush if suppressed.")
                        withPlayer {
                            if (playbackState == Player.STATE_BUFFERING && playWhenReady &&
                                playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                                !isPlaying
                            ) {
                                play()
                            }
                        }
                        delay(2500L)
                        if (currentPlaybackStateProvider() == Player.STATE_BUFFERING) {
                            Log.w(tag, "Still buffering after timeout. Clearing stuck loading state.")
                            synchronized(playerLock) {
                                setCurrentLoadingType(PlaybackLoadingType.NONE)
                            }
                            emitAuthoritativeState()
                            getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                        }
                    } else if (currentPlaybackStateProvider() == Player.STATE_BUFFERING) {
                        synchronized(playerLock) {
                            setCurrentLoadingType(PlaybackLoadingType.NONE)
                        }
                        emitAuthoritativeState()
                        getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                    }
                }
                setBufferingWatchdogJob(job)
            } else if (state == Player.STATE_READY) {
                getBufferingWatchdogJob()?.cancel()
                setCurrentLoadingType(PlaybackLoadingType.NONE)
                getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                val readyTrackSnapshot = currentPlayingTrackProvider()
                if (readyTrackSnapshot != null) {
                    errorRecoveryHandlerProvider().resetForTrackSuccess(readyTrackSnapshot.id)
                    val providerSourceHint = readyTrackSnapshot.providerSource.ifBlank { readyTrackSnapshot.localFilePath }
                    if (providerSourceHint.isNotBlank()) {
                        com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.recordPlaybackStartSuccess(
                            com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.inferProviderId(providerSourceHint)
                        )
                    }
                }
                val playerDurMs = exoPlayerProvider()?.duration ?: 0L
                if (playerDurMs > 0L) {
                    setLastKnownDurationSec((playerDurMs / 1000L).toInt())
                    readyTrackSnapshot?.let { readyTrack ->
                        val curPosMs = exoPlayerProvider()?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        ObsidianWidgetProvider.updateProgressTickIfNeeded(
                            context = context,
                            track = readyTrack,
                            positionMs = curPosMs,
                            durationMs = playerDurMs,
                            isPlaying = isPlayingStateProvider() || playWhenReadyStateProvider(),
                            force = true
                        )
                    }
                }
                val analysisState = if (isPlayingStateProvider()) AudioPlaybackState.PLAYING else AudioPlaybackState.PAUSED
                HardwareVisualizerBuffer.onPlaybackStateChanged(analysisState)
                AudioAnalysisEngine.onPlaybackStateChanged(analysisState)
                ObsidianPlaybackService.updateNotification()
                val currentGroups = exoPlayerProvider()?.currentTracks?.groups ?: emptyList()
                for (group in currentGroups) {
                    if (group.type == C.TRACK_TYPE_AUDIO && group.isSelected) {
                        for (i in 0 until group.length) {
                            if (group.isTrackSelected(i)) {
                                updateCurrentTrackRealFormat(group.getTrackFormat(i))
                            }
                        }
                    }
                }
            } else if (state == Player.STATE_IDLE) {
                getBufferingWatchdogJob()?.cancel()
                flushPendingOffloadPreferences()
                if (!isCurrentPlayJobActive()) {
                    setCurrentLoadingType(PlaybackLoadingType.NONE)
                    getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                }
                HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
                AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.STOPPED)
            }
            emitAuthoritativeState()
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            val pwr = exoPlayerProvider()?.playWhenReady ?: playWhenReadyStateProvider()
            audioFocusCoordinatorProvider().onPlaybackSuppressionReasonChanged(playbackSuppressionReason, pwr)
            emitAuthoritativeState()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            setPlayWhenReadyState(playWhenReady)
            if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d("AudioPlayerManager", "onPlayWhenReadyChanged: playWhenReady=$playWhenReady, reason=$reason")
            audioFocusCoordinatorProvider().onPlayWhenReadyChanged(playWhenReady, reason)
            emitAuthoritativeState()
        }

        override fun onPlayerError(error: PlaybackException) {
            errorRecoveryHandlerProvider().handlePlayerError(error)
        }
    }
}
