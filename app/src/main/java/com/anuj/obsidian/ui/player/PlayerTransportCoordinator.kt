package com.anuj.obsidian.ui.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Modular playback transport coordinator extracted from [AudioPlayerManager].
 * Owns play/pause/stop/fade, skip next/previous/category, seek, playback speed/pitch,
 * and foreground service startup while delegating state back to [AudioPlayerManager].
 */
@OptIn(UnstableApi::class)
internal class PlayerTransportCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val playerLock: Any,
    private val shuffleManager: ShuffleManager,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val queuePrefetchManager: QueuePrefetchCacheManager,
    private val activePlaybackRequestId: AtomicLong,
    private val activePrefetchRequestId: AtomicLong,
    private val resolvedStreamUrls: ConcurrentHashMap<String, String>,
    private val recentAutoplayTrackIds: ArrayDeque<Long>,
    private val getStreamCacheKey: (DownloadedTrack) -> String,
    private val recordAutoplayTrackLocked: (DownloadedTrack?) -> Unit,
    private val isReleasedProvider: () -> Boolean,
    private val allLibraryTracksProvider: () -> List<DownloadedTrack>,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentQueueEntryProvider: () -> QueueEntry?,
    private val currentRepeatModeProvider: () -> Int,
    private val autoplayModeProvider: () -> AutoplayMode,
    private val isPlayingStateProvider: () -> Boolean,
    private val playWhenReadyStateProvider: () -> Boolean,
    private val currentPlaybackSpeedProvider: () -> Float,
    private val currentPlaybackPitchProvider: () -> Float,
    private val getNextRecommendedTrackProvider: () -> ((DownloadedTrack?) -> DownloadedTrack?)?,
    private val isOfflineModeProvider: () -> Boolean = { false },
    private val getOnlineChartTracksProvider: () -> (() -> List<DownloadedTrack>)? = { null },
    private val getOnEarlySkipCallback: () -> ((DownloadedTrack) -> Unit)?,
    private val getOnLoadingStateCallback: () -> ((PlaybackLoadingType) -> Unit)?,
    private val getOnProgressCallback: () -> ((Float, Int) -> Unit)?,
    private val getCurrentPositionMs: () -> Long,
    private val computeTargetDeckVolume: () -> Float,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val postMainOutsideLock: (() -> Unit) -> Unit,
    private val internalPlayQueueEntry: (QueueEntry, Float, Boolean) -> Unit,
    private val internalPlayTrack: (DownloadedTrack, Float, Boolean, Boolean) -> Unit,
    private val playTrackSimple: (DownloadedTrack) -> Unit,
    private val registerDirectStreamUrl: (DownloadedTrack, String) -> Unit,
    private val cancelJobsOnPause: () -> Unit,
    private val cancelJobsOnStop: () -> Unit,
    private val cancelDualDeckAutoMixIfActive: () -> Unit,
    private val consumePendingLazyRestore: () -> Pair<QueueEntry, Float>?,
    private val peekPendingLazyRestore: () -> QueueEntry?,
    private val setPendingLazyRestorePosSec: (Float) -> Unit,
    private val applyPauseStateLocked: () -> Unit,
    private val applyPlayingStateFlags: (Boolean, Boolean) -> Unit,
    private val setSleepFadeMultiplier: (Float) -> Unit,
    private val setSkipPlaybackParameters: (Float, Float) -> Unit,
    private val setSeekTrackingValues: (
        lastTargetMs: Long?,
        lastObservedMs: Long?,
        seekBaseMs: Long?,
        seekSettled: Boolean?,
        lastCommitMs: Long?,
        userSeeking: Boolean?
    ) -> Unit,
    private val startProgressTracker: (Long, Long, Int) -> Unit,
    private val cancelProgressTracker: () -> Unit,
    private val applyOffloadPreferences: () -> Unit,
    private val emitAuthoritativeState: () -> Unit
) {
    private var sleepFadeJob: Job? = null
    @Volatile private var lastSkipNextTime: Long = 0L
    @Volatile private var lastSkipPrevTime: Long = 0L
    @Volatile private var lastRestartToStartTime: Long = 0L

    fun isSleepFadeActive(): Boolean = sleepFadeJob?.isActive == true

    fun cancelSleepFade() {
        sleepFadeJob?.cancel()
        sleepFadeJob = null
        setSleepFadeMultiplier(1.0f)
    }

    fun getNextTrackPreview(): DownloadedTrack? {
        var checkAutoplayRec = false
        var currentTrackSnapshot: DownloadedTrack? = null
        var recProvider: ((DownloadedTrack?) -> DownloadedTrack?)? = null
        var isShuffledSnapshot = false
        var shuffleSeed = 1L
        var recentSet: Set<Long> = emptySet()
        val autoplayMode = autoplayModeProvider()
        val currentRepeatMode = currentRepeatModeProvider()
        synchronized(playerLock) {
            val currentTrack = currentPlayingTrackProvider()
            if (currentTrack == null) return null
            val effectiveRepeat = if (currentRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else currentRepeatMode
            val entry = shuffleManager.peekNextEntry(effectiveRepeat, currentQueueEntryProvider())
            if (entry != null) return entry.track
            if (effectiveRepeat == Player.REPEAT_MODE_ALL) {
                return shuffleManager.getPlaybackContext().tracks.firstOrNull()
            }
            if (autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY) {
                checkAutoplayRec = true
                currentTrackSnapshot = currentTrack
                recProvider = getNextRecommendedTrackProvider()
                isShuffledSnapshot = shuffleManager.isShuffleEnabled()
                shuffleSeed = shuffleManager.getAutoplayShuffleSeed()
                recentSet = recentAutoplayTrackIds.toSet()
            } else {
                return null
            }
        }
        if (checkAutoplayRec) {
            val lib = synchronized(playerLock) {
                val allLib = allLibraryTracksProvider()
                if (allLib.size > shuffleManager.getLibraryContext().size) {
                    allLib
                } else {
                    shuffleManager.getLibraryContext().ifEmpty { allLib }
                }
            }
            val allowOnlineCharts = PlaybackQueueResolutionHelper.isOnlineTrack(currentTrackSnapshot) && !isOfflineModeProvider()
            val chartCandidates = if (allowOnlineCharts) {
                runCatching { getOnlineChartTracksProvider()?.invoke() }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            val recommended = runCatching { recProvider?.invoke(currentTrackSnapshot) }.getOrNull()
                ?.takeIf { allowOnlineCharts || !PlaybackQueueResolutionHelper.isOnlineTrack(it) }
            return PlaybackQueueResolutionHelper.buildAutoplayCandidates(
                library = lib,
                currentTrack = currentTrackSnapshot,
                isShuffled = isShuffledSnapshot,
                shuffleSeed = shuffleSeed,
                recentTrackIds = recentSet,
                recommendedTrack = recommended,
                onlineChartTracks = chartCandidates,
                allowOnlineCharts = allowOnlineCharts,
                firstOnly = true
            ).firstOrNull()
        }
        return null
    }

    fun getPreviousTrackPreview(): DownloadedTrack? {
        val currentRepeatMode = currentRepeatModeProvider()
        val autoplayMode = autoplayModeProvider()
        synchronized(playerLock) {
            if (currentPlayingTrackProvider() == null) return null
            val effectiveRepeat = if (currentRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else currentRepeatMode
            val entry = shuffleManager.peekPreviousEntry(effectiveRepeat, currentQueueEntryProvider())
            if (entry == null && (autoplayMode == AutoplayMode.REPEAT_ALL || autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY)) {
                return shuffleManager.getLibraryContext().lastOrNull()
            }
            return entry?.track
        }
    }

    fun skipToNext() {
        if (isReleasedProvider()) return
        val now = System.currentTimeMillis()
        // Keep only a minimal 80ms hardware bounce guard so rapid intentional Next taps
        // from notifications, lockscreen, or headsets execute immediately.
        if (now - lastSkipNextTime < 80L) return
        lastSkipNextTime = now
        val transitionStartNs = System.nanoTime()
        val currentTrack = currentPlayingTrackProvider()
        val posMs = getCurrentPositionMs()
        if (currentTrack != null && isPlayingStateProvider() && posMs in 1500L..12000L) {
            getOnEarlySkipCallback()?.invoke(currentTrack)
        }
        skipToNextInternal()
        AudioLatencyDiagnosticEngine.recordTrackTransitionLatency(
            (System.nanoTime() - transitionStartNs) / 1_000_000L
        )
    }

    fun skipToNextInternal() {
        if (isReleasedProvider()) return
        val currentRepeatMode = currentRepeatModeProvider()
        val autoplayMode = autoplayModeProvider()
        val effectiveRepeat = if (currentRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else currentRepeatMode
        val (wasStoppedAfterExplicitQueue, nextEntry) = synchronized(playerLock) {
            val wasPlayingExplicit = shuffleManager.isPlayingFromExplicitQueue()
            val hasExplicit = shuffleManager.getExplicitQueueEntries().isNotEmpty()
            val advanced = shuffleManager.advanceToNextEntry(effectiveRepeat, currentQueueEntryProvider())
            val stoppedExplicit = wasPlayingExplicit && !hasExplicit && advanced == null &&
                shuffleManager.getQueueReturnMode() == com.anuj.obsidian.data.model.QueueReturnMode.STOP_PLAYBACK
            stoppedExplicit to advanced
        }
        if (nextEntry != null) {
            internalPlayQueueEntry(nextEntry, 0f, true)
        } else if (wasStoppedAfterExplicitQueue) {
            pause()
        } else if (effectiveRepeat == Player.REPEAT_MODE_ALL) {
            val wrapEntry = synchronized(playerLock) {
                if (shuffleManager.isShuffleEnabled()) {
                    shuffleManager.getShuffledEntries().firstOrNull()
                } else {
                    shuffleManager.getPlaybackContext().entries.firstOrNull()
                }
            }
            if (wrapEntry != null) {
                internalPlayQueueEntry(wrapEntry, 0f, true)
            } else {
                pause()
            }
        } else if (autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY) {
            val (curSnapshot, isShuffledSnapshot, shuffleSeed, recentSet) = synchronized(playerLock) {
                val cur = currentPlayingTrackProvider()
                recordAutoplayTrackLocked(cur)
                val seed = shuffleManager.getAutoplayShuffleSeed()
                val rec = recentAutoplayTrackIds.toSet()
                Quad(cur, shuffleManager.isShuffleEnabled(), seed, rec)
            }
            val libSnapshot = synchronized(playerLock) {
                val allLib = allLibraryTracksProvider()
                if (allLib.size > shuffleManager.getLibraryContext().size) {
                    allLib
                } else {
                    shuffleManager.getLibraryContext().ifEmpty { allLib }
                }
            }
            val allowOnlineCharts = PlaybackQueueResolutionHelper.isOnlineTrack(curSnapshot) && !isOfflineModeProvider()
            val chartCandidates = if (allowOnlineCharts) {
                runCatching { getOnlineChartTracksProvider()?.invoke() }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            val recommended = runCatching { getNextRecommendedTrackProvider()?.invoke(curSnapshot) }.getOrNull()
                ?.takeIf { allowOnlineCharts || !PlaybackQueueResolutionHelper.isOnlineTrack(it) }
            val nextLibTrack = synchronized(playerLock) {
                val picked = PlaybackQueueResolutionHelper.buildAutoplayCandidates(
                    library = libSnapshot,
                    currentTrack = curSnapshot,
                    isShuffled = isShuffledSnapshot,
                    shuffleSeed = shuffleSeed,
                    recentTrackIds = recentSet,
                    recommendedTrack = recommended,
                    onlineChartTracks = chartCandidates,
                    allowOnlineCharts = allowOnlineCharts
                ).firstOrNull { !shuffleManager.isTrackExcludedFromAutoplay(it) }
                if (picked != null) {
                    recordAutoplayTrackLocked(picked)
                    if (isShuffledSnapshot) {
                        shuffleManager.rotateAutoplayShuffleSeed()
                    }
                }
                picked
            }
            if (nextLibTrack != null) {
                if (nextLibTrack.localFilePath.startsWith("http", ignoreCase = true)) {
                    registerDirectStreamUrl(nextLibTrack, nextLibTrack.localFilePath)
                }
                internalPlayQueueEntry(nextLibTrack.toQueueEntry(), 0f, true)
            } else {
                pause()
            }
        } else {
            pause()
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    fun skipToPrevious(forceSkip: Boolean = false) {
        if (isReleasedProvider()) return
        val currentPosMs = getCurrentPositionMs()
        val now = System.currentTimeMillis()
        // A second Previous tap within 2s goes to the previous track instead of restarting again
        val restartIsSkip = forceSkip || now - lastRestartToStartTime < 2000L
        if (!restartIsSkip && currentPosMs > 3000L) {
            lastRestartToStartTime = now
            withPlayer {
                seekTo(0L)
                play()
            }
            return
        }
        // Keep only a minimal 80ms hardware bounce guard so rapid intentional Previous taps execute immediately.
        if (now - lastSkipPrevTime < 80L) return
        lastSkipPrevTime = now
        val transitionStartNs = System.nanoTime()

        skipToPreviousInternal()
        AudioLatencyDiagnosticEngine.recordTrackTransitionLatency(
            (System.nanoTime() - transitionStartNs) / 1_000_000L
        )
    }

    fun skipToPreviousInternal() {
        if (isReleasedProvider()) return
        val currentRepeatMode = currentRepeatModeProvider()
        val autoplayMode = autoplayModeProvider()
        val effectiveRepeat = if (currentRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else currentRepeatMode
        val prevEntry = synchronized(playerLock) {
            shuffleManager.retreatToPreviousEntry(effectiveRepeat, currentQueueEntryProvider())
        }
        if (prevEntry != null) {
            internalPlayQueueEntry(prevEntry, 0f, true)
        } else if (effectiveRepeat == Player.REPEAT_MODE_ALL) {
            val wrapEntry = synchronized(playerLock) {
                if (shuffleManager.isShuffleEnabled()) {
                    shuffleManager.getShuffledEntries().lastOrNull()
                } else {
                    shuffleManager.getPlaybackContext().entries.lastOrNull()
                }
            }
            if (wrapEntry != null) {
                internalPlayQueueEntry(wrapEntry, 0f, true)
            } else {
                withPlayer {
                    seekTo(0L)
                    play()
                }
            }
        } else if (autoplayMode == AutoplayMode.REPEAT_ALL || autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY) {
            val lib = synchronized(playerLock) { shuffleManager.getLibraryContext() }
            val curTrack = currentPlayingTrackProvider()
            val curId = curTrack?.id
            val curIsOnline = PlaybackQueueResolutionHelper.isOnlineTrack(curTrack)
            val prevLibTrack = lib.lastOrNull { it.id != curId && (curIsOnline || !PlaybackQueueResolutionHelper.isOnlineTrack(it)) }
                ?: allLibraryTracksProvider().lastOrNull { it.id != curId && (curIsOnline || !PlaybackQueueResolutionHelper.isOnlineTrack(it)) }
            if (prevLibTrack != null) {
                playTrackSimple(prevLibTrack)
            } else {
                withPlayer {
                    seekTo(0L)
                    play()
                }
            }
        } else {
            withPlayer {
                seekTo(0L)
                play()
            }
        }
    }

    fun skipToNextCategory(): DownloadedTrack? {
        if (isReleasedProvider()) return null
        val targetEntry = synchronized(playerLock) {
            shuffleManager.planNextCategoryEntry(currentQueueEntryProvider())
        }
        if (targetEntry != null) {
            internalPlayQueueEntry(targetEntry, 0f, true)
        }
        return targetEntry?.track
    }

    fun skipToPreviousCategory(): DownloadedTrack? {
        if (isReleasedProvider()) return null
        val targetEntry = synchronized(playerLock) {
            shuffleManager.planPreviousCategoryEntry(currentQueueEntryProvider())
        }
        if (targetEntry != null) {
            internalPlayQueueEntry(targetEntry, 0f, true)
        }
        return targetEntry?.track
    }

    fun pause() {
        cancelSleepFade()
        cancelJobsOnPause()
        cancelDualDeckAutoMixIfActive()
        // Invalidate any in-flight URI resolution / auto-skip coroutine so it cannot resume playback
        // or re-acquire the WakeLock after the user explicitly paused.
        activePlaybackRequestId.incrementAndGet()
        synchronized(playerLock) {
            applyPauseStateLocked()
        }
        postMainOutsideLock {
            withPlayer {
                playWhenReady = false
                pause()
                applyPauseStateLocked()
                cancelProgressTracker()
            }
            getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
            ObsidianPlaybackService.updateNotification()
            ObsidianPlaybackTileService.requestTileUpdate(context)
            emitAuthoritativeState()
        }
    }

    fun fadeOutAndPause(durationMs: Long = 5000L, onFinished: () -> Unit = {}) {
        sleepFadeJob?.cancel()
        if (!isPlayingStateProvider() || durationMs <= 0L) {
            pause()
            onFinished()
            return
        }
        sleepFadeJob = scope.safeLaunch("SleepTimerFadeOut", Dispatchers.Main) {
            val steps = (durationMs / 60L).coerceIn(10L, 120L).toInt()
            val stepDelay = (durationMs / steps).coerceAtLeast(30L)
            for (step in 1..steps) {
                if (!isPlayingStateProvider() || isReleasedProvider()) break
                val fraction = step.toFloat() / steps.toFloat()
                val eased = (0.5f * (1f + kotlin.math.cos(Math.PI.toFloat() * fraction))).coerceIn(0f, 1f)
                setSleepFadeMultiplier(eased)
                withPlayer { volume = computeTargetDeckVolume() }
                runCatching {
                    dualDeckEngine.secondaryDeckPlayer?.takeIf { dualDeckEngine.isAutoMixInProgress }?.let { sec ->
                        val inGain = (dualDeckEngine.cuedDeckState?.replayGainMultiplier ?: 1.0f) * eased
                        sec.volume = inGain.coerceIn(0f, 1f)
                    }
                }
                delay(stepDelay)
            }
            setSleepFadeMultiplier(1.0f)
            pause()
            withPlayer { volume = computeTargetDeckVolume() }
            onFinished()
        }
    }

    fun togglePlayPause() {
        if (peekPendingLazyRestore() != null) {
            play()
            return
        }
        postMainOutsideLock {
            var shouldPause = false
            withPlayer {
                shouldPause = isPlaying || playWhenReady || playWhenReadyStateProvider()
            }
            if (shouldPause) {
                pause()
            } else {
                play()
            }
        }
    }

    fun stopPlayback() {
        cancelSleepFade()
        activePrefetchRequestId.incrementAndGet()
        cancelJobsOnStop()
        queuePrefetchManager.cancelPendingPrefetches(null)
        cancelDualDeckAutoMixIfActive()
        withPlayer {
            stop()
            clearMediaItems()
        }
    }

    /**
     * Transport cleanup for the full playback reset path.
     * Cancels in-flight work, clears media items, resets pause/seek state.
     * Queue/shuffle reset and state emission are owned by AudioPlayerManager.
     */
    fun resetPlayback() {
        cancelSleepFade()
        activePlaybackRequestId.incrementAndGet()
        activePrefetchRequestId.incrementAndGet()
        cancelJobsOnPause()
        cancelJobsOnStop()
        queuePrefetchManager.cancelPendingPrefetches(null)
        cancelDualDeckAutoMixIfActive()
        withPlayer {
            stop()
            clearMediaItems()
        }
        synchronized(playerLock) {
            applyPauseStateLocked()
        }
        cancelProgressTracker()
        setSeekTrackingValues(0L, 0L, 0L, true, 0L, false)
    }

    fun play() {
        cancelSleepFade()
        val lazyToPlay = synchronized(playerLock) {
            consumePendingLazyRestore()
        }
        if (lazyToPlay != null) {
            internalPlayQueueEntry(lazyToPlay.first, lazyToPlay.second, true)
            return
        }
        ensureServiceStarted()
        postMainOutsideLock {
            var trackToRestart: DownloadedTrack? = null
            var restartPosSec = 0f
            var activeTrackForTracker: DownloadedTrack? = null
            var activeReqId = 0L

            withPlayer {
                volume = computeTargetDeckVolume()
                val track = currentPlayingTrackProvider()
                if (playerError != null && track != null) {
                    resolvedStreamUrls.remove(getStreamCacheKey(track))
                    if (track.id > 0L) resolvedStreamUrls.remove("id_${track.id}")
                    trackToRestart = track
                    restartPosSec = (currentPosition.coerceAtLeast(0L)) / 1000f
                    return@withPlayer
                }

                if (playbackState == Player.STATE_IDLE || mediaItemCount == 0) {
                    if (track != null) {
                        trackToRestart = track
                        restartPosSec = if (currentPosition > 0L) currentPosition / 1000f else 0f
                        return@withPlayer
                    } else {
                        prepare()
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    seekTo(0)
                }
                playWhenReady = true
                play()
                applyPlayingStateFlags(true, true)
                activeTrackForTracker = track
                activeReqId = activePlaybackRequestId.get()
            }

            val restartTrack = trackToRestart
            if (restartTrack != null) {
                internalPlayTrack(restartTrack, restartPosSec, true, true)
                return@postMainOutsideLock
            }
            activeTrackForTracker?.let { t ->
                startProgressTracker(t.id, activeReqId, t.durationSeconds)
            }
            ObsidianPlaybackService.updateNotification()
            ObsidianPlaybackTileService.requestTileUpdate(context)
            emitAuthoritativeState()
        }
    }

    fun ensureServiceStarted() {
        if (ObsidianPlaybackService.isServiceNotificationActive()) {
            ObsidianPlaybackService.updateNotification()
            return
        }
        val intent = android.content.Intent(context, ObsidianPlaybackService::class.java)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            // Android 12+ ForegroundServiceStartNotAllowedException when starting from background
            Log.w("AudioPlayerManager", "Foreground service start restricted in background, falling back safely: ${e.message}")
            runCatching { context.startService(intent) }
                .onFailure { fallbackErr ->
                    Log.w("AudioPlayerManager", "Background service fallback skipped: ${fallbackErr.message}")
                }
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            ObsidianCrashLogger.logException(t, "AudioPlayerManager.ensureServiceStarted - attempt")
            Log.e("AudioPlayerManager", "Failed to start ObsidianPlaybackService: ${t.message}")
        }
        if (ObsidianPlaybackService.instance != null) {
            ObsidianPlaybackService.updateNotification()
        }
    }

    fun seekTo(positionSeconds: Float, isScrubbing: Boolean = false) {
        val safeSec = if (positionSeconds.isFinite() && positionSeconds >= 0f) positionSeconds else 0f
        val targetMs = (safeSec * 1000f).toLong().coerceAtLeast(0L)
        if (isScrubbing) {
            setSeekTrackingValues(targetMs, targetMs, null, null, null, true)
            if (peekPendingLazyRestore() != null) {
                setPendingLazyRestorePosSec(safeSec)
            }
            // Only update visual scrubber position during active drag; commit actual ExoPlayer seek on finger release to avoid seek/audio thrashing
            return
        }
        val lazyEntry = peekPendingLazyRestore()
        if (lazyEntry != null) {
            val durSec = lazyEntry.track.durationSeconds.coerceAtLeast(0)
            val clampedSec = if (durSec > 0) safeSec.coerceIn(0f, durSec.toFloat()) else safeSec
            val clampedMs = (clampedSec * 1000f).toLong().coerceAtLeast(0L)
            setPendingLazyRestorePosSec(clampedSec)
            setSeekTrackingValues(clampedMs, clampedMs, clampedMs, null, null, false)
            getOnProgressCallback()?.invoke(clampedSec, durSec)
            ObsidianWidgetProvider.updateProgressTickIfNeeded(
                context = context,
                track = lazyEntry.track,
                positionMs = clampedMs,
                durationMs = durSec.coerceAtLeast(1) * 1000L,
                isPlaying = false,
                force = true
            )
            return
        }
        cancelDualDeckAutoMixIfActive()
        setSeekTrackingValues(targetMs, targetMs, getCurrentPositionMs(), false, System.currentTimeMillis(), false)
        withPlayer {
            val activeTrack = currentPlayingTrackProvider()
            val durMs = if (duration > 0) duration else (activeTrack?.durationSeconds ?: 0) * 1000L
            val clampedTargetMs = if (durMs > 0L) targetMs.coerceIn(0L, durMs) else targetMs
            setSeekTrackingValues(clampedTargetMs, clampedTargetMs, null, null, null, null)
            try {
                if (isCurrentMediaItemSeekable) {
                    setSeekParameters(SeekParameters.EXACT)
                }
                seekTo(clampedTargetMs)
            } catch (e: Exception) {
                Log.w("AudioPlayerManager", "seekTo($clampedTargetMs, isScrubbing=false) error: ${e.message}", e)
            }
            getOnProgressCallback()?.invoke(clampedTargetMs / 1000f, (durMs / 1000L).toInt())
            if (activeTrack != null) {
                ObsidianWidgetProvider.updateProgressTickIfNeeded(
                    context = context,
                    track = activeTrack,
                    positionMs = clampedTargetMs,
                    durationMs = durMs.coerceAtLeast(1000L),
                    isPlaying = isPlaying || playWhenReady,
                    force = true
                )
            }
        }
    }

    fun setPlaybackParameters(speed: Float, pitch: Float) {
        val clampedSpeed = speed.coerceIn(0.25f, 3.0f)
        val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
        if (kotlin.math.abs(clampedSpeed - currentPlaybackSpeedProvider()) < 0.004f &&
            kotlin.math.abs(clampedPitch - currentPlaybackPitchProvider()) < 0.004f
        ) {
            return
        }
        setSkipPlaybackParameters(clampedSpeed, clampedPitch)
        applyOffloadPreferences()
        val params = PlaybackParameters(clampedSpeed, clampedPitch)
        withPlayer { playbackParameters = params }
        if (!dualDeckEngine.isAutoMixInProgress) {
            val sec = dualDeckEngine.secondaryDeckPlayer
            if (sec != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    runCatching { sec.playbackParameters = params }
                } else {
                    mainHandler.post { runCatching { sec.playbackParameters = params } }
                }
            }
        }
    }
}
