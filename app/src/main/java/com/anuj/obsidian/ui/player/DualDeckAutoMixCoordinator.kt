package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.anuj.obsidian.audio.dualdeck.ObsidianAudioAnalyzer
import com.anuj.obsidian.audio.dualdeck.ObsidianCuedDeckState
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.audio.replaygain.ReplayGainEngine
import com.anuj.obsidian.audio.replaygain.ReplayGainMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.abs

@OptIn(UnstableApi::class)
internal class DualDeckAutoMixCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val playerLock: Any,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val musicAudioAttributes: AudioAttributes,
    private val activePlaybackRequestId: AtomicLong,
    private val isReleasedProvider: () -> Boolean,
    private val isPlayingStateProvider: () -> Boolean,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentQueueEntryProvider: () -> QueueEntry?,
    private val currentRepeatModeProvider: () -> Int,
    private val currentPlaybackSpeedProvider: () -> Float,
    private val currentPlaybackPitchProvider: () -> Float,
    private val sleepFadeMultiplierProvider: () -> Float,
    private val isShuffleEnabledProvider: () -> Boolean,
    private val getExplicitQueueProvider: () -> List<DownloadedTrack>,
    private val computeTargetDeckVolume: () -> Float,
    private val resolveExoPlayerRepeatMode: (Int) -> Int,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val getPrimaryExoPlayer: () -> ExoPlayer?,
    private val setPrimaryExoPlayer: (ExoPlayer) -> Unit,
    private val updatePrimaryStateOnPromote: (baseVolume: Float, playbackState: Int) -> Unit,
    private val setBasePlaybackVolume: (Float) -> Unit,
    private val resolveTrackMediaUri: suspend (DownloadedTrack) -> Uri?,
    private val getNextUpcomingEntries: (Int) -> List<QueueEntry>,
    private val buildMediaItem: (QueueEntry, Uri) -> MediaItem,
    private val buildMediaSourceFactory: () -> DefaultMediaSourceFactory,
    private val commitPlaybackTransition: (Long, QueueEntry, Boolean, Float) -> Unit,
    private val applyOffloadPreferences: () -> Unit,
    private val setupPrimaryEnhancer: (Int, Boolean) -> Unit,
    private val ensureServiceStarted: () -> Unit,
    private val onCompletionCallbackProvider: () -> (() -> Unit)?,
    private val playerListener: Player.Listener,
    private val analyticsListener: AnalyticsListener,
    private val trackEndAdvanceGate: com.anuj.obsidian.audio.gapless.GaplessPlaybackCoordinator.TrackEndAdvanceGate,
    private val onAutoTransitionTimestampUpdated: (Long) -> Unit
) {
    private var dualDeckCueJob: Job? = null
    private var dualDeckAnalysisJob: Job? = null

    fun cancelJobs() {
        dualDeckCueJob?.cancel()
        dualDeckCueJob = null
        dualDeckAnalysisJob?.cancel()
        dualDeckAnalysisJob = null
    }

    fun cancelCueJobOnly() {
        dualDeckCueJob?.cancel()
        dualDeckCueJob = null
    }

    fun cancelDualDeckAutoMixIfActive() {
        dualDeckCueJob?.cancel()
        dualDeckCueJob = null
        dualDeckEngine.cancelAndResetAutoMix()
        if (dualDeckEngine.isActive) {
            val targetVol = computeTargetDeckVolume()
            withPlayer {
                if (abs(this.volume - targetVol) > 0.005f) {
                    this.volume = targetVol
                }
            }
        }
    }

    private suspend fun applySmoothPrimaryReplayGainOnMain(
        track: DownloadedTrack,
        analysis: com.anuj.obsidian.audio.dualdeck.ObsidianTrackAnalysis,
        gainMult: Float,
        gainDb: Float
    ) {
        if (currentPlayingTrackProvider()?.id != track.id || !dualDeckEngine.isActive) return
        val currentMult = dualDeckEngine.currentReplayGainMultiplier
        if (isPlayingStateProvider() &&
            dualDeckEngine.replayGainMode != ReplayGainMode.OFF &&
            abs(gainMult - currentMult) > 0.015f
        ) {
            val steps = 12
            for (s in 1..steps) {
                if (currentPlayingTrackProvider()?.id != track.id ||
                    !dualDeckEngine.isActive ||
                    dualDeckEngine.isAutoMixInProgress
                ) {
                    break
                }
                val blended = currentMult + (gainMult - currentMult) * (s.toFloat() / steps.toFloat())
                dualDeckEngine.updatePrimaryAnalysis(track, analysis, blended, gainDb)
                setBasePlaybackVolume(blended)
                val targetVol = computeTargetDeckVolume()
                withPlayer {
                    if (abs(volume - targetVol) > 0.002f) {
                        volume = targetVol
                    }
                }
                if (s < steps) {
                    delay(20L)
                }
            }
        } else {
            dualDeckEngine.updatePrimaryAnalysis(track, analysis, gainMult, gainDb)
            setBasePlaybackVolume(gainMult)
            if (!dualDeckEngine.isAutoMixInProgress) {
                val targetVol = computeTargetDeckVolume()
                withPlayer {
                    if (abs(volume - targetVol) > 0.005f) {
                        volume = targetVol
                    }
                }
            }
        }
    }

    fun launchPrimaryDualDeckAnalysis(entry: QueueEntry) {
        if (!dualDeckEngine.isActive || isReleasedProvider()) return
        val track = entry.track
        dualDeckAnalysisJob?.cancel()
        dualDeckAnalysisJob = scope.safeLaunch("DualDeckPrimaryAnalysis", Dispatchers.IO) {
            val cached = dualDeckEngine.currentTrackAnalysis?.takeIf { it.trackId == track.id }
            if (cached != null) {
                val isAlbumCtx = synchronized(playerLock) {
                    ReplayGainEngine.isAlbumContext(
                        track = track,
                        queue = getExplicitQueueProvider(),
                        isShuffleEnabled = isShuffleEnabledProvider()
                    )
                }
                val (gainMult, gainDb) = ObsidianDualDeckEngine.computeEffectiveReplayGain(
                    context = context,
                    track = track,
                    analysis = cached,
                    isAlbumContext = isAlbumCtx,
                    mode = dualDeckEngine.replayGainMode
                )
                withContext(Dispatchers.Main) {
                    applySmoothPrimaryReplayGainOnMain(track, cached, gainMult, gainDb)
                }
                return@safeLaunch
            }

            val resolvedUri = resolveTrackMediaUri(track) ?: return@safeLaunch
            val analysis = ObsidianAudioAnalyzer.analyzeTrackAsync(
                context = context,
                track = track,
                uri = resolvedUri,
                allowConcurrentCodecDecode = false
            )
            val isAlbumCtx = synchronized(playerLock) {
                ReplayGainEngine.isAlbumContext(
                    track = track,
                    queue = getExplicitQueueProvider(),
                    isShuffleEnabled = isShuffleEnabledProvider()
                )
            }
            val (gainMult, gainDb) = ObsidianDualDeckEngine.computeEffectiveReplayGain(
                context = context,
                track = track,
                analysis = analysis,
                isAlbumContext = isAlbumCtx,
                mode = dualDeckEngine.replayGainMode
            )
            withContext(Dispatchers.Main) {
                applySmoothPrimaryReplayGainOnMain(track, analysis, gainMult, gainDb)
            }
        }
    }

    fun cueNextTrackForDualDeckAutoMix(currentTrackId: Long, expectedRequestId: Long) {
        if (!dualDeckEngine.isActive ||
            !dualDeckEngine.autoMixEnabled ||
            currentRepeatModeProvider() == Player.REPEAT_MODE_ONE
        ) {
            return
        }
        val nextEntry = getNextUpcomingEntries(1).firstOrNull() ?: return
        val nextTrack = nextEntry.track
        if (nextEntry.entryId == currentQueueEntryProvider()?.entryId &&
            currentRepeatModeProvider() != Player.REPEAT_MODE_ALL
        ) {
            return
        }
        if (dualDeckEngine.cuedDeckState?.entry?.entryId == nextEntry.entryId &&
            dualDeckEngine.cuedDeckState?.isReady == true
        ) {
            return
        }
        if (dualDeckEngine.cuedRequestTrackId == nextTrack.id && dualDeckCueJob?.isActive == true) return
        if (dualDeckCueJob?.isActive == true) return

        dualDeckEngine.markCueStarted(nextTrack.id)
        dualDeckCueJob = scope.safeLaunch("DualDeckCueNext", Dispatchers.IO) {
            try {
                val uri = resolveTrackMediaUri(nextTrack)
                if (uri == null || activePlaybackRequestId.get() != expectedRequestId || !dualDeckEngine.isActive) {
                    dualDeckEngine.clearCueRequestIfUnready(nextTrack.id)
                    return@safeLaunch
                }
                val analysis = ObsidianAudioAnalyzer.analyzeTrackAsync(
                    context = context,
                    track = nextTrack,
                    uri = uri,
                    allowConcurrentCodecDecode = false
                )
                val isAlbumCtx = synchronized(playerLock) {
                    ReplayGainEngine.isAlbumContext(
                        track = nextTrack,
                        queue = getExplicitQueueProvider(),
                        isShuffleEnabled = isShuffleEnabledProvider()
                    )
                }
                val (gainMult, gainDb) = ObsidianDualDeckEngine.computeEffectiveReplayGain(
                    context = context,
                    track = nextTrack,
                    analysis = analysis,
                    isAlbumContext = isAlbumCtx,
                    mode = dualDeckEngine.replayGainMode
                )
                val item = buildMediaItem(nextEntry, uri)
                val speed = currentPlaybackSpeedProvider()
                val pitch = currentPlaybackPitchProvider()
                val secondary = withContext(Dispatchers.Main) {
                    if (isReleasedProvider() ||
                        activePlaybackRequestId.get() != expectedRequestId ||
                        !dualDeckEngine.isActive
                    ) {
                        dualDeckEngine.clearCueRequestIfUnready(nextTrack.id)
                        return@withContext null
                    }
                    val setupLease = ObsidianCacheDataSourceFactory.acquireConsumerLease(
                        ObsidianCacheDataSourceFactory.CacheConsumerKind.PLAYER
                    )
                    try {
                        dualDeckEngine.getOrCreateSecondaryDeck(buildMediaSourceFactory()).apply {
                            setAudioAttributes(musicAudioAttributes, false)
                            volume = 0f
                            repeatMode = Player.REPEAT_MODE_OFF
                            playbackParameters = PlaybackParameters(speed, pitch)
                            playWhenReady = false
                            // Seek as part of preparation so STATE_READY means the intro cue
                            // position is actually buffered; seeking after READY would flush
                            // the renderers again and the deck could start the mix buffering.
                            setMediaItem(item, analysis.introCueMs.takeIf { it in 150L..4000L } ?: 0L)
                            prepare()
                        }
                    } finally {
                        setupLease.close()
                    }
                } ?: return@safeLaunch

                val preparedReady = withTimeoutOrNull(5000L) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        mainHandler.post {
                            if (secondary.playbackState == Player.STATE_READY) {
                                if (cont.isActive) cont.resume(true)
                                return@post
                            }
                            if (secondary.playbackState == Player.STATE_IDLE && secondary.playerError != null) {
                                if (cont.isActive) cont.resume(false)
                                return@post
                            }
                            val readyListener = object : Player.Listener {
                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (playbackState == Player.STATE_READY) {
                                        secondary.removeListener(this)
                                        if (cont.isActive) cont.resume(true)
                                    } else if (playbackState == Player.STATE_IDLE) {
                                        secondary.removeListener(this)
                                        if (cont.isActive) cont.resume(false)
                                    }
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    secondary.removeListener(this)
                                    if (cont.isActive) cont.resume(false)
                                }
                            }
                            secondary.addListener(readyListener)
                            cont.invokeOnCancellation {
                                mainHandler.post { secondary.removeListener(readyListener) }
                            }
                        }
                    }
                } ?: false

                withContext(Dispatchers.Main) {
                    if (!preparedReady ||
                        isReleasedProvider() ||
                        activePlaybackRequestId.get() != expectedRequestId ||
                        !dualDeckEngine.isActive
                    ) {
                        dualDeckEngine.clearCueRequestIfUnready(nextTrack.id)
                        return@withContext
                    }
                    secondary.pause()
                    dualDeckEngine.markCueReady(
                        ObsidianCuedDeckState(
                            entry = nextEntry,
                            uri = uri,
                            analysis = analysis,
                            replayGainMultiplier = gainMult,
                            replayGainDb = gainDb,
                            isReady = true
                        )
                    )
                    Log.d(
                        TAG,
                        "Dual-Deck cued '${nextTrack.title}' READY (BPM=${analysis.estimatedBpm}, RG=${
                            com.anuj.obsidian.util.formatFixed(gainDb, 1)
                        }dB)"
                    )
                }
            } catch (e: CancellationException) {
                dualDeckEngine.clearCueRequestIfUnready(nextTrack.id)
                throw e
            } catch (e: Throwable) {
                dualDeckEngine.clearCueRequestIfUnready(nextTrack.id)
                Log.w(TAG, "Secondary deck cue warning for '${nextTrack.title}': ${e.message}")
            }
        }
    }

    fun promoteDualDeckSecondaryDeck() {
        val cued = dualDeckEngine.cuedDeckState ?: return
        val secondary = dualDeckEngine.secondaryDeckPlayer ?: return
        // The handoff is only safe once the incoming deck actually renders: stopping the
        // outgoing deck earlier would be a silent pause, not an overlap.
        if (!secondary.isPlaying) {
            secondary.playWhenReady = true
            secondary.play()
            if (!secondary.isPlaying) {
                Log.w(TAG, "AutoMix promotion skipped: incoming deck is not rendering yet")
                return
            }
        }
        val outgoingReqId = activePlaybackRequestId.get()
        if (!trackEndAdvanceGate.tryClaimTrackEndAdvance(outgoingReqId)) {
            return
        }
        val outgoing = synchronized(playerLock) { getPrimaryExoPlayer() }
        val nextReqId = activePlaybackRequestId.incrementAndGet()
        onAutoTransitionTimestampUpdated(System.currentTimeMillis())

        // Record play completion for the outgoing finished track before mutating currentPlayingTrack
        onCompletionCallbackProvider()?.invoke()

        // Release focus management from outgoing deck BEFORE stopping it so outgoing.pause()
        // never triggers an asynchronous abandonAudioFocus() after secondary claims focus.
        outgoing?.let { out ->
            runCatching {
                out.removeListener(playerListener)
                out.removeAnalyticsListener(analyticsListener)
                out.setAudioAttributes(musicAudioAttributes, false)
            }
        }

        val repeatModeSnapshot = currentRepeatModeProvider()
        val speed = currentPlaybackSpeedProvider()
        val pitch = currentPlaybackPitchProvider()
        val fadeMult = sleepFadeMultiplierProvider()

        // Promote incoming secondary deck to become the primary audio-focus owner
        secondary.setAudioAttributes(musicAudioAttributes, true)
        secondary.repeatMode = resolveExoPlayerRepeatMode(repeatModeSnapshot)
        if (abs(secondary.playbackParameters.speed - speed) > 0.004f ||
            abs(secondary.playbackParameters.pitch - pitch) > 0.004f
        ) {
            secondary.playbackParameters = PlaybackParameters(speed, pitch)
        }
        secondary.volume = (cued.replayGainMultiplier.coerceIn(0.15f, 1.0f) * fadeMult).coerceIn(0f, 1f)
        secondary.addListener(playerListener)
        secondary.addAnalyticsListener(analyticsListener)
        secondary.playWhenReady = true
        if (!secondary.isPlaying) {
            secondary.play()
        }

        outgoing?.let { out ->
            runCatching {
                // Zero the gain before stopping so the old deck never cuts a half-faded
                // signal; the incoming deck is already rendering at this point.
                out.volume = 0f
                out.pause()
                out.stop()
                out.clearMediaItems()
            }
        }

        synchronized(playerLock) {
            setPrimaryExoPlayer(secondary)
            updatePrimaryStateOnPromote(cued.replayGainMultiplier.coerceIn(0.15f, 1.0f), secondary.playbackState)
        }

        dualDeckEngine.swapDecks(outgoing)
        dualDeckEngine.updatePrimaryAnalysis(
            track = cued.entry.track,
            analysis = cued.analysis,
            gainMultiplier = cued.replayGainMultiplier,
            gainDb = cued.replayGainDb
        )

        val incomingPosSec = (secondary.currentPosition.coerceAtLeast(0L)) / 1000f
        val newSessionId = secondary.audioSessionId
        commitPlaybackTransition(nextReqId, cued.entry, true, incomingPosSec)
        if (!dualDeckEngine.isActive) {
            applyOffloadPreferences()
        }
        if (newSessionId > 0) {
            setupPrimaryEnhancer(newSessionId, true)
        }
        ensureServiceStarted()
        ObsidianPlaybackService.syncActivePlayer()
        ObsidianPlaybackService.updateNotification()
        Log.i(TAG, "Dual-Deck AutoMix promoted '${cued.entry.track.title}' to ${dualDeckEngine.activeDeck.label}")
    }

    private companion object {
        const val TAG = "DualDeckAutoMixCoord"
    }
}
