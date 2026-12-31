package com.anuj.obsidian.ui.player

import android.content.Context
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.audio.dualdeck.AutoMixFadePlanner
import com.anuj.obsidian.audio.dualdeck.AutoMixTickPhase
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.scrobble.ScrobbleManager
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

internal class PlaybackProgressTracker(
    private val context: Context,
    private val scope: CoroutineScope,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val activePlaybackRequestId: AtomicLong,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentRepeatModeProvider: () -> Int,
    private val currentPlaybackSpeedProvider: () -> Float,
    private val sleepFadeMultiplierProvider: () -> Float,
    private val basePlaybackVolumeProvider: () -> Float,
    private val crossfadeDurationSecProvider: () -> Float,
    private val scrobbleStartedEpochSecProvider: () -> Long,
    private val abLoopStartProvider: () -> Long?,
    private val abLoopEndProvider: () -> Long?,
    private val isSettlingSeek: () -> Boolean,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val seekToSec: (Float, Boolean) -> Unit,
    private val onObservedPositionSampled: (posMs: Long, bufferedAheadMs: Long, durationMs: Long, fallbackDurationSec: Int) -> Long,
    private val onProgressCallbackProvider: () -> ((Float, Int) -> Unit)?,
    private val computeTargetDeckVolume: () -> Float,
    private val cueNextTrackForDualDeckAutoMix: (Long, Long) -> Unit,
    private val promoteDualDeckSecondaryDeck: () -> Unit,
    private val updateTrackLyrics: (Long, String, String, String) -> Unit
) {
    private var progressJob: Job? = null
    // Media position the incoming AutoMix deck started from, so fade progress can be
    // measured against what it has actually rendered instead of the outgoing clock alone.
    private var autoMixIncomingAnchorMs: Long = 0L

    @Volatile var scrobbleStartedEpochSec: Long = 0L
    @Volatile var scrobbleSubmittedForRequestId: Long = -1L
    // Actually-heard milliseconds this play instance (wall-clock while playing), so a
    // seek past halfway cannot scrobble a track that was never listened to.
    @Volatile var scrobblePlayedMs: Long = 0L
    @Volatile var scrobbleLastTickMs: Long = 0L
    @Volatile var lyricsAutoLoadedForRequestId: Long = -1L

    // One play instance counts exactly once, at completion or >= 90% heard. Survives
    // pause/resume and progress-job restarts because it is owned by the tracker, not the job.
    private val playCountGate = PlayCountGate()

    // Last track id fed to Room history from the tracker tick (safety net for
    // transitions that bypass the judicious callback path, e.g. dual-deck).
    @Volatile private var lastGateStartedTrackId: Long = Long.MIN_VALUE
    @Volatile private var lastGatePosMs: Long = 0L

    private val powerManager: android.os.PowerManager? by lazy {
        runCatching {
            context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        }.getOrNull()
    }
    @Volatile private var lastPowerInteractiveProbeMs: Long = 0L
    private var cachedLyricsTrackRef: DownloadedTrack? = null
    private var cachedLyricsTextRef: String? = null
    private var cachedHasActiveLyrics: Boolean = false

    private fun resolveHasActiveLyricsFast(): Boolean {
        val track = currentPlayingTrackProvider() ?: return false
        val lyrics = track.lyrics
        if (track === cachedLyricsTrackRef && lyrics === cachedLyricsTextRef) {
            return cachedHasActiveLyrics
        }
        val active = lyrics.isNotBlank()
        cachedLyricsTrackRef = track
        cachedLyricsTextRef = lyrics
        cachedHasActiveLyrics = active
        return active
    }

    private fun resolveScreenInteractive(): Boolean {
        if (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isScreenInteractive) {
            return true
        }
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed - lastPowerInteractiveProbeMs >= 2_000L) {
            lastPowerInteractiveProbeMs = nowElapsed
            val pmInteractive = runCatching { powerManager?.isInteractive }.getOrNull()
            if (pmInteractive == true) {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onScreenInteractiveChanged(true)
                return true
            }
        }
        return false
    }

    fun cancel() {
        progressJob?.cancel()
    }

    fun resetTransitionTracking() {
        scrobbleStartedEpochSec = System.currentTimeMillis() / 1000L
        scrobbleSubmittedForRequestId = -1L
        scrobblePlayedMs = 0L
        scrobbleLastTickMs = 0L
        lyricsAutoLoadedForRequestId = -1L
        // Force the tracker start-feed on the next tick of the new instance
        // (covers same-track manual replays the id-change check would miss).
        lastGateStartedTrackId = Long.MIN_VALUE
        lastGatePosMs = 0L
    }

    fun start(trackId: Long, requestId: Long, fallbackDurationSec: Int) {
        progressJob?.cancel()
        val initialTrack = currentPlayingTrackProvider()
        if (initialTrack != null && initialTrack.id == trackId) {
            if (lyricsAutoLoadedForRequestId != requestId && initialTrack.lyrics.isBlank()) {
                lyricsAutoLoadedForRequestId = requestId
                scope.safeLaunch("AutoLoadTrackLyrics", Dispatchers.IO) {
                    // Brief settle delay so song-start playback & transitions start cleanly before IO lookup
                    delay(450L)
                    if (activePlaybackRequestId.get() != requestId || currentPlayingTrackProvider()?.id != trackId) {
                        return@safeLaunch
                    }
                    runCatching {
                        val fetched = ObsidianApplication.repository
                            .fetchAndSaveLyricsForTrack(initialTrack, forceRefresh = false)
                        if (fetched.isNotBlank()) {
                            updateTrackLyrics(initialTrack.id, fetched, initialTrack.title, initialTrack.artist)
                        }
                    }
                }
            }
        }
        progressJob = scope.safeLaunch("AudioPlayerManagerProgress", Dispatchers.Main) {
            while (isActive) {
                if (activePlaybackRequestId.get() != requestId || currentPlayingTrackProvider()?.id != trackId) {
                    return@safeLaunch
                }
                var promotedThisTick = false
                var wasPlayingThisTick = false
                var inLegacyCrossfadeWindow = false
                withPlayer {
                    if (isPlaying) {
                        wasPlayingThisTick = true
                        val currentMs = currentPosition.coerceAtLeast(0L)
                        val bufferedAheadMs = (bufferedPosition - currentMs).coerceAtLeast(0L)
                        val durMs = onObservedPositionSampled(currentMs, bufferedAheadMs, duration, fallbackDurationSec)
                        if (!isSettlingSeek()) {
                            val loopA = abLoopStartProvider()
                            val loopB = abLoopEndProvider()
                            if (shouldLoopBackToStart(currentMs, loopA, loopB) && loopA != null) {
                                seekToSec(loopA / 1000f, false)
                                return@withPlayer
                            }
                            runCatching {
                                onProgressCallbackProvider()?.invoke(currentMs / 1000f, (durMs / 1000L).toInt())
                                val activeService = ObsidianPlaybackService.instance
                                if (activeService != null) {
                                    activeService.handleProgressTick(currentMs)
                                } else if (resolveScreenInteractive()) {
                                    currentPlayingTrackProvider()?.let { liveTrack ->
                                        ObsidianWidgetProvider.updateProgressTickIfNeeded(
                                            context = context,
                                            track = liveTrack,
                                            positionMs = currentMs,
                                            durationMs = durMs,
                                            isPlaying = true,
                                            force = false
                                        )
                                    }
                                }
                            }.onFailure {
                                Log.w(TAG, "Progress tick dispatch warning: ${it.message}")
                            }

                            // Accumulate actually-played time (only while playing, sane deltas),
                            // then apply the Last.fm threshold to heard time, not position.
                            val nowTickMs = System.currentTimeMillis()
                            if (isPlaying && scrobbleLastTickMs > 0L) {
                                val deltaMs = nowTickMs - scrobbleLastTickMs
                                if (deltaMs in 0L..2_000L) scrobblePlayedMs += deltaMs
                            }
                            scrobbleLastTickMs = nowTickMs

                            // Last.fm / ListenBrainz Scrobble Threshold: track >= 30s and heard >= 50% or >= 240s
                            if (scrobbleSubmittedForRequestId != requestId && durMs >= 30_000L) {
                                val thresholdMs = minOf(durMs / 2L, 240_000L)
                                if (scrobblePlayedMs >= thresholdMs) {
                                    scrobbleSubmittedForRequestId = requestId
                                    val scrobbleTrack = currentPlayingTrackProvider()
                                    val startedSec = scrobbleStartedEpochSecProvider().takeIf { it > 0L }
                                        ?: (System.currentTimeMillis() / 1000L)
                                    if (scrobbleTrack != null) {
                                        scope.safeLaunch("ScrobbleSubmit", Dispatchers.IO) {
                                            runCatching {
                                                val appSettings = ObsidianApplication.repository.settings.value
                                                val dao = ObsidianApplication.database.pendingScrobbleDao()
                                                ScrobbleManager.submitOrQueueScrobble(
                                                    context = context,
                                                    pendingDao = dao,
                                                    track = scrobbleTrack,
                                                    startedAtEpochSec = startedSec,
                                                    settings = appSettings
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (dualDeckEngine.isActive) {
                            val remMs = (durMs - currentMs).coerceAtLeast(0L)
                            val canAutoMix = dualDeckEngine.autoMixEnabled &&
                                currentRepeatModeProvider() != Player.REPEAT_MODE_ONE &&
                                durMs > 12_000L

                            val maxPossibleMixMs = ((dualDeckEngine.autoMixDurationSec * 1000f).toLong() + 15_000L).coerceAtLeast(25_000L)
                            if (canAutoMix && (remMs <= maxPossibleMixMs || dualDeckEngine.isAutoMixInProgress)) {
                                val outBpm = dualDeckEngine.currentTrackAnalysis?.estimatedBpm ?: 0f
                                val inBpm = dualDeckEngine.cuedDeckState?.analysis?.estimatedBpm ?: 0f
                                val alignedWindowMs = ObsidianDualDeckEngine
                                    .computeBeatAlignedCrossfadeWindowMs(
                                        outgoingBpm = outBpm,
                                        incomingBpm = inBpm,
                                        configuredSec = dualDeckEngine.autoMixDurationSec,
                                        trackDurationMs = durMs
                                    )

                                // Pre-cue incoming track onto secondary deck 8 seconds prior to AutoMix trigger
                                if (remMs <= alignedWindowMs + 8000L && dualDeckEngine.cuedDeckState == null) {
                                    cueNextTrackForDualDeckAutoMix(trackId, requestId)
                                }

                                val cued = dualDeckEngine.cuedDeckState
                                val secondary = dualDeckEngine.secondaryDeckPlayer
                                if (cued != null && cued.isReady && secondary != null && remMs <= alignedWindowMs) {
                                    if (!dualDeckEngine.isAutoMixInProgress) {
                                        val overlapWindowMs = AutoMixFadePlanner
                                            .resolveOverlapWindowMs(alignedWindowMs, remMs)
                                        if (overlapWindowMs > 0L) {
                                            if (!secondary.playWhenReady) {
                                                secondary.playWhenReady = true
                                                secondary.play()
                                            }
                                            // Only start the overlap once the incoming deck actually
                                            // renders; otherwise the mix runs on the outgoing clock
                                            // alone and fades into silence while the next track buffers.
                                            if (secondary.isPlaying) {
                                                autoMixIncomingAnchorMs = secondary.currentPosition.coerceAtLeast(0L)
                                                dualDeckEngine.beginAutoMixTransition(currentMs, overlapWindowMs)
                                            }
                                        }
                                    }
                                    if (dualDeckEngine.isAutoMixInProgress) {
                                        val elapsedMixMs = (currentMs - dualDeckEngine.autoMixStartedAtPosMs).coerceAtLeast(0L)
                                        val safeMixWindowMs = dualDeckEngine.autoMixWindowDurationMs.coerceAtLeast(1L)
                                        val incomingRenderedMs =
                                            (secondary.currentPosition - autoMixIncomingAnchorMs).coerceAtLeast(0L)
                                        val fadeMult = sleepFadeMultiplierProvider()
                                        val plan = AutoMixFadePlanner.planTick(
                                            outgoingElapsedMs = elapsedMixMs,
                                            incomingRenderedMs = incomingRenderedMs,
                                            windowMs = safeMixWindowMs,
                                            remainingMs = remMs,
                                            incomingPlaying = secondary.isPlaying,
                                            outgoingBaseGain = dualDeckEngine.currentReplayGainMultiplier * fadeMult,
                                            incomingBaseGain = cued.replayGainMultiplier * fadeMult
                                        )
                                        val outTargetVol = plan.outgoingGain
                                            .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                                        val inTargetVol = plan.incomingGain
                                            .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }
                                        if (abs(this.volume - outTargetVol) > 0.002f) {
                                            this.volume = outTargetVol
                                        }
                                        if (abs(secondary.volume - inTargetVol) > 0.002f) {
                                            secondary.volume = inTargetVol
                                        }
                                        val safeTempo = currentPlaybackSpeedProvider()
                                            .let { if (it.isFinite()) it.coerceIn(0.25f, 3.0f) else 1.0f }
                                        val remainingMixSec = ((safeMixWindowMs - elapsedMixMs).coerceAtLeast(0L)) / 1000f
                                        dualDeckEngine.updateAutoMixProgress(plan.progress, remainingMixSec, safeTempo)

                                        // FALLBACK deliberately does nothing: the outgoing deck keeps
                                        // playing to its natural end and the ended handler hands the
                                        // transition to the regular gapless advance instead of
                                        // parking on a silent pause.
                                        if (plan.phase == AutoMixTickPhase.PROMOTE) {
                                            promotedThisTick = true
                                        }
                                    } else {
                                        val steadyVol = computeTargetDeckVolume()
                                        if (abs(this.volume - steadyVol) > 0.005f) {
                                            this.volume = steadyVol
                                        }
                                    }
                                } else {
                                    val steadyVol = computeTargetDeckVolume()
                                    if (!dualDeckEngine.isAutoMixInProgress && abs(this.volume - steadyVol) > 0.005f) {
                                        this.volume = steadyVol
                                    }
                                }
                            } else {
                                val steadyVol = computeTargetDeckVolume()
                                if (abs(this.volume - steadyVol) > 0.005f) {
                                    this.volume = steadyVol
                                }
                            }
                        } else {
                            // Legacy single-player fade. One player cannot overlap two tracks, so honoring
                            // a long window would fade to near-silence and then start the next track quiet:
                            // a perceived stop. Keep the ramps short and never go fully silent.
                            val crossfadeDurationSec = crossfadeDurationSecProvider()
                            val basePlaybackVolume = basePlaybackVolumeProvider()
                            if (crossfadeDurationSec > 0f && duration > 15000L) {
                                val configuredMs = (crossfadeDurationSec * 1000L).toLong().coerceAtLeast(1L)
                                val fadeOutMs = configuredMs.coerceAtMost(1200L)
                                val fadeInMs = configuredMs.coerceAtMost(600L)
                                val minFactor = 0.35f
                                val remMs = duration - currentMs
                                val targetVol = when {
                                    remMs in 0..fadeOutMs -> {
                                        inLegacyCrossfadeWindow = true
                                        val ratio = (remMs.toFloat() / fadeOutMs.toFloat()).let { if (it.isFinite()) it else 1f }
                                        basePlaybackVolume * (minFactor + (1f - minFactor) * ratio.coerceIn(0f, 1f))
                                    }
                                    currentMs in 0..fadeInMs -> {
                                        inLegacyCrossfadeWindow = true
                                        val ratio = (currentMs.toFloat() / fadeInMs.toFloat()).let { if (it.isFinite()) it else 1f }
                                        basePlaybackVolume * (minFactor + (1f - minFactor) * ratio.coerceIn(0f, 1f))
                                    }
                                    else -> basePlaybackVolume
                                }.coerceIn(0f, 1f)
                                if (abs(this.volume - targetVol) > 0.002f) {
                                    this.volume = targetVol
                                }
                            } else {
                                if (abs(this.volume - basePlaybackVolume) > 0.002f) {
                                    this.volume = basePlaybackVolume
                                }
                            }
                        }
                    }
                    // Play accounting from the canonical gate, feeding BOTH stores:
                    // starts (Room history + Rewind event) register every play instance
                    // immediately; the exactly-once completion (>=90% heard) feeds Room
                    // completion counters. Transition callbacks also record, but their
                    // dedup windows make tracker-feed duplicates harmless.
                    val gateTrack = currentPlayingTrackProvider()
                    if (gateTrack != null) {
                        val ended = playbackState == Player.STATE_ENDED
                        val gatePosMs = currentPosition.coerceAtLeast(0L)
                            .let { if (ended) maxOf(it, duration.coerceAtLeast(0L)) else it }
                        val gateDurMs = duration.takeIf { it > 0L } ?: (fallbackDurationSec * 1000L)
                        val prevGatePosMs = lastGatePosMs
                        lastGatePosMs = gatePosMs
                        val wrapRestart = gateTrack.id == lastGateStartedTrackId && gateDurMs > 0L &&
                            prevGatePosMs * 4L >= gateDurMs * 3L && gatePosMs * 8L <= gateDurMs
                        if (gateTrack.id != lastGateStartedTrackId || wrapRestart) {
                            lastGateStartedTrackId = gateTrack.id
                            scope.safeLaunch("RecordPlayStart", Dispatchers.IO) {
                                runCatching {
                                    ObsidianApplication.repository.recordSongStarted(gateTrack)
                                }.onFailure { Log.w(TAG, "Room song-start record failed: ${it.message}") }
                                runCatching {
                                    val persisted = ListeningAnalyticsAndFolderManager
                                        .recordTrackPlay(context, gateTrack)
                                    if (!persisted) {
                                        Log.w(TAG, "Rewind play-event persist failed: ${gateTrack.title}")
                                    }
                                }.onFailure { Log.w(TAG, "Rewind play-event record failed: ${it.message}") }
                            }
                        }
                        val counted = playCountGate.onSample(
                            trackId = gateTrack.id,
                            positionMs = gatePosMs,
                            durationMs = gateDurMs,
                            isPlaying = isPlaying,
                            isSettlingSeek = isSettlingSeek(),
                            playbackEnded = ended,
                            nowMs = System.currentTimeMillis()
                        )
                        if (counted != null) {
                            scope.safeLaunch("RecordRoomSongCompleted", Dispatchers.IO) {
                                // Canonical completion feed for Room analytics (15s
                                // per-song dedup prevents doubles with the transition
                                // finalizer recording the same play).
                                runCatching {
                                    ObsidianApplication.repository.recordSongCompleted(gateTrack)
                                }.onFailure { Log.w(TAG, "Room completion record failed: ${it.message}") }
                            }
                        }
                    }
                }
                if (promotedThisTick) {
                    promoteDualDeckSecondaryDeck()
                    return@safeLaunch
                }
                val hasActiveLyrics = resolveHasActiveLyricsFast()
                val isAppForeground = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isAppForeground
                val isScreenInteractive = resolveScreenInteractive()
                val tickDelay = when {
                    !wasPlayingThisTick -> 500L
                    dualDeckEngine.isActive && dualDeckEngine.isAutoMixInProgress -> 40L
                    inLegacyCrossfadeWindow -> 80L
                    !isScreenInteractive -> 1000L
                    !isAppForeground -> when {
                        hasActiveLyrics && ObsidianWidgetProvider.hasActiveWidgetsCachedOrUnknown() -> 300L
                        hasActiveLyrics -> 400L
                        else -> 650L
                    }
                    else -> 250L
                }
                delay(tickDelay)
            }
        }
    }

    companion object {
        private const val TAG = "AudioPlayerManager"

        fun shouldLoopBackToStart(
            currentPosMs: Long,
            loopStartMs: Long?,
            loopEndMs: Long?
        ): Boolean {
            val a = loopStartMs ?: return false
            val b = loopEndMs ?: return false
            return b > a + 400L && currentPosMs >= b
        }
    }
}
