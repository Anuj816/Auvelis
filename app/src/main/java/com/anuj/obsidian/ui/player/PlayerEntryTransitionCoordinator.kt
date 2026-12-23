package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.data.remote.scrobble.ScrobbleManager
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Modular playback commit, URI resolution, gapless next-item prefetching,
 * format inspection, and auto-transition coordinator extracted from [AudioPlayerManager].
 */
@OptIn(UnstableApi::class)
internal class PlayerEntryTransitionCoordinator(
    private val tag: String,
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerLock: Any,
    private val shuffleManager: ShuffleManager,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val queuePrefetchManager: QueuePrefetchCacheManager,
    private val dualDeckAutoMixCoordinatorProvider: () -> DualDeckAutoMixCoordinator,
    private val errorRecoveryHandlerProvider: () -> PlaybackErrorRecoveryHandler,
    private val progressTrackerProvider: () -> PlaybackProgressTracker,
    private val activePlaybackRequestId: AtomicLong,
    private val activePrefetchRequestId: AtomicLong,
    private val pendingTransitionRequestId: AtomicLong,
    private val trackEndAdvanceGate: com.anuj.obsidian.audio.gapless.GaplessPlaybackCoordinator.TrackEndAdvanceGate,
    private val resolvedStreamUrls: ConcurrentHashMap<String, String>,
    private val getStreamCacheKey: (DownloadedTrack) -> String,
    private val exoPlayerProvider: () -> ExoPlayer?,
    private val isReleasedProvider: () -> Boolean,
    private val setIsReleased: (Boolean) -> Unit,
    private val isOfflineModeProvider: () -> Boolean,
    private val isGaplessEnabledProvider: () -> Boolean,
    private val currentPlaybackStateProvider: () -> Int,
    private val currentRepeatModeProvider: () -> Int,
    private val currentPlaybackSpeedProvider: () -> Float,
    private val currentPlaybackPitchProvider: () -> Float,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val setCurrentPlayingTrack: (DownloadedTrack?) -> Unit,
    private val currentQueueEntryProvider: () -> QueueEntry?,
    private val setCurrentQueueEntry: (QueueEntry?) -> Unit,
    private val clearPendingLazyRestore: () -> Unit,
    private val isPendingLazyRestoreActive: () -> Boolean,
    private val setTransitionFlagsLocked: (
        autoPlay: Boolean,
        loading: PlaybackLoadingType?,
        initialPosMs: Long,
        durationSec: Int?
    ) -> Unit,
    private val setCurrentLoadingType: (PlaybackLoadingType) -> Unit,
    private val setLastAutoTransitionTimestamp: (Long) -> Unit,
    private val setCurrentPlayJob: (Job?) -> Unit,
    private val isCurrentPlayJobActive: () -> Boolean,
    private val getCurrentPlayJob: () -> Job?,
    private val getPrefetchNextJob: () -> Job?,
    private val setPrefetchNextJob: (Job?) -> Unit,
    private val isLikelyLocalTrack: (DownloadedTrack?) -> Boolean,
    private val hasHealthyPlaybackBufferHeadroom: () -> Boolean,
    private val isSameTrack: (DownloadedTrack?, DownloadedTrack?) -> Boolean,
    private val getExplicitQueue: () -> List<DownloadedTrack>,
    private val getDurationSeconds: () -> Int,
    private val computeTargetDeckVolume: () -> Float,
    private val resolveTrackMediaUri: suspend (DownloadedTrack) -> Uri?,
    private val getNextUpcomingEntries: (Int) -> List<QueueEntry>,
    private val buildMediaItem: (QueueEntry, Uri) -> MediaItem,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val withPlayerSuspend: suspend (ExoPlayer.() -> Unit) -> Unit,
    private val clearAbLoop: () -> Unit,
    private val cancelDualDeckAutoMixIfActive: () -> Unit,
    private val ensureServiceStarted: () -> Unit,
    private val startProgressTracker: (Long, Long, Int) -> Unit,
    private val setupPrimaryEnhancer: (Int) -> Unit,
    private val skipToNextInternal: () -> Unit,
    private val emitAuthoritativeState: () -> Unit,
    private val getOnProgressCallback: () -> ((Float, Int) -> Unit)?,
    private val getOnLoadingStateCallback: () -> ((PlaybackLoadingType) -> Unit)?,
    private val getOnQueueChangedCallback: () -> ((List<DownloadedTrack>) -> Unit)?,
    private val getOnErrorCallback: () -> (() -> Unit)?,
    private val getOnErrorMessageCallback: () -> ((String) -> Unit)?,
    private val getOnTrackTransitionedCallback: () -> ((DownloadedTrack?) -> Unit)?,
    private val getOnTrackFormatUpdatedCallback: () -> ((DownloadedTrack) -> Unit)?
) {

    fun commitPlaybackTransition(
        requestId: Long,
        entry: QueueEntry,
        autoPlay: Boolean = true,
        startPos: Float = 0f
    ) {
        val track = entry.track
        var explicitQueueSnapshot: List<DownloadedTrack> = emptyList()
        var loadingCb: ((PlaybackLoadingType) -> Unit)? = null
        var transitionCb: ((DownloadedTrack?) -> Unit)? = null
        var queueCb: ((List<DownloadedTrack>) -> Unit)? = null
        var progressCb: ((Float, Int) -> Unit)? = null
        val errHandler = errorRecoveryHandlerProvider()

        synchronized(playerLock) {
            if (activePlaybackRequestId.get() != requestId) {
                pendingTransitionRequestId.compareAndSet(requestId, 0L)
                if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "commitPlaybackTransition: Stale request $requestId (current is ${activePlaybackRequestId.get()}), ignoring")
                return
            }
            pendingTransitionRequestId.compareAndSet(requestId, 0L)

            setCurrentQueueEntry(entry)
            setCurrentPlayingTrack(track)
            val initialPosMs = (startPos * 1000f).toLong().coerceAtLeast(0L)
            val isExoReady = currentPlaybackStateProvider() == Player.STATE_READY
            setTransitionFlagsLocked(
                autoPlay,
                if (isExoReady) PlaybackLoadingType.NONE else null,
                initialPosMs,
                track.durationSeconds.takeIf { it > 0 }
            )

            // Commit transition in shuffle manager (records history exactly once)
            shuffleManager.commitEntryTransition(entry)
            setLastAutoTransitionTimestamp(System.currentTimeMillis())

            if (isExoReady) {
                loadingCb = getOnLoadingStateCallback()
            }
            transitionCb = getOnTrackTransitionedCallback()
            queueCb = getOnQueueChangedCallback()
            explicitQueueSnapshot = getExplicitQueue()
            progressCb = getOnProgressCallback()
            errHandler.consecutiveFailures = 0
        }

        clearAbLoop()
        com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.setActivePlaybackUri(track.localFilePath)
        progressTrackerProvider().resetTransitionTracking()
        scope.safeLaunch("ScrobbleNowPlaying", Dispatchers.IO) {
            runCatching {
                val appSettings = ObsidianApplication.repository.settings.value
                ScrobbleManager.submitNowPlaying(track, appSettings)
            }
        }
        updateNextMediaItemInExoPlayer(requestId)
        if (dualDeckEngine.isActive) {
            dualDeckAutoMixCoordinatorProvider().launchPrimaryDualDeckAnalysis(entry)
        }
        ObsidianPlaybackService.updateNotification()
        ObsidianPlaybackTileService.requestTileUpdate(context)
        loadingCb?.invoke(PlaybackLoadingType.NONE)
        transitionCb?.invoke(track)
        queueCb?.invoke(explicitQueueSnapshot)
        progressCb?.invoke(startPos.coerceAtLeast(0f), getDurationSeconds())
        if (autoPlay) {
            startProgressTracker(track.id, requestId, getDurationSeconds())
        } else {
            progressTrackerProvider().cancel()
        }
        emitAuthoritativeState()
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "commitPlaybackTransition SUCCESS: '${track.title}' (entryId=${entry.entryId}), reqId=$requestId, autoPlay=$autoPlay, startPos=$startPos")
    }

    fun internalPlayQueueEntry(entry: QueueEntry, startPos: Float, autoPlay: Boolean = true) {
        cancelDualDeckAutoMixIfActive()
        val prevReqId = activePlaybackRequestId.get()
        trackEndAdvanceGate.markTransitioned(prevReqId)
        val requestId = activePlaybackRequestId.incrementAndGet()
        pendingTransitionRequestId.set(requestId)
        val track = entry.track
        // Immediately abort stale pre-caching when switching songs mid-way (keep active download only if it matches the clicked song)
        activePrefetchRequestId.incrementAndGet()
        getPrefetchNextJob()?.cancel()
        queuePrefetchManager.cancelPendingPrefetches(keepTrackId = track.id)

        val isLikelyLocal = isLikelyLocalTrack(track)
        val initialLoading = if (isLikelyLocal) PlaybackLoadingType.NONE else PlaybackLoadingType.NETWORK_BUFFERING
        val initialPosMs = (startPos * 1000f).toLong().coerceAtLeast(0L)

        synchronized(playerLock) {
            if (isReleasedProvider()) {
                setIsReleased(false)
            }
            clearPendingLazyRestore()
            getCurrentPlayJob()?.cancel()
            setTransitionFlagsLocked(
                autoPlay,
                initialLoading,
                initialPosMs,
                track.durationSeconds.coerceAtLeast(0)
            )

            // ONE-TAP: Update track state immediately for UI responsiveness
            setCurrentQueueEntry(entry)
            setCurrentPlayingTrack(entry.track)
        }

        emitAuthoritativeState()
        if (autoPlay) {
            ensureServiceStarted()
        } else {
            ObsidianPlaybackService.updateNotification()
        }
        getOnLoadingStateCallback()?.invoke(initialLoading)
        getOnProgressCallback()?.invoke(startPos.coerceAtLeast(0f), track.durationSeconds)

        // Keep the outgoing track audible while a remote source resolves: setMediaItem replaces it
        // atomically, so there is no dead air. A non-autoplay load still silences it first.
        if (!isLikelyLocal && !autoPlay) {
            withPlayer {
                pause()
            }
        }

        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry ENTRY: track='${track.title}' (entryId=${entry.entryId}), reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")

        val job = scope.safeLaunch("AudioPlayerManagerPlay") {
            try {
                val loading = if (isLikelyLocal) PlaybackLoadingType.NONE else PlaybackLoadingType.NETWORK_BUFFERING
                withContext(Dispatchers.Main) {
                    if (activePlaybackRequestId.get() != requestId) return@withContext
                    synchronized(playerLock) {
                        setCurrentLoadingType(loading)
                    }
                    getOnLoadingStateCallback()?.invoke(loading)
                }

                val uri = withContext(Dispatchers.IO) { resolveTrackMediaUri(track) }
                ensureActive()
                if (activePlaybackRequestId.get() != requestId) {
                    if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry STALE (after URI resolve): track='${track.title}', reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")
                    return@safeLaunch
                }
                if (uri == null) {
                    val alacDiagnostic = com.anuj.obsidian.util.AlacAudioDecoder.getLastFailureDiagnostic(track.localFilePath)
                    Log.e(tag, "Failed to resolve Media URI for track: ${track.title} (alacDiag=$alacDiagnostic)")
                    withContext(Dispatchers.Main) {
                        if (activePlaybackRequestId.get() == requestId) {
                            if (alacDiagnostic != null) {
                                synchronized(playerLock) {
                                    setTransitionFlagsLocked(false, PlaybackLoadingType.NONE, initialPosMs, null)
                                }
                                emitAuthoritativeState()
                                getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                                getOnErrorMessageCallback()?.invoke("ALAC playback failed: $alacDiagnostic")
                                getOnErrorCallback()?.invoke()
                                withPlayer {
                                    stop()
                                    clearMediaItems()
                                }
                                return@withContext
                            }
                            val errHandler = errorRecoveryHandlerProvider()
                            val shouldAutoSkip = synchronized(playerLock) {
                                errHandler.consecutiveFailures++
                                val canSkip = autoPlay &&
                                    errHandler.consecutiveFailures <= PlayerErrorRecoveryCoordinator.MAX_CONSECUTIVE_TRACK_FAILURES &&
                                    (shuffleManager.getExplicitQueueEntries().isNotEmpty() ||
                                        shuffleManager.getPlaybackContext().entries.size > 1)
                                if (!canSkip) {
                                    setTransitionFlagsLocked(false, PlaybackLoadingType.NONE, initialPosMs, null)
                                }
                                canSkip
                            }
                            if (shouldAutoSkip) {
                                Log.w(tag, "Auto-skipping unresolvable track '${track.title}' (${errHandler.consecutiveFailures}/${PlayerErrorRecoveryCoordinator.MAX_CONSECUTIVE_TRACK_FAILURES})")
                                getOnErrorMessageCallback()?.invoke("Skipped unavailable track: ${track.title}")
                                skipToNextInternal()
                            } else {
                                emitAuthoritativeState()
                                getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                                getOnErrorMessageCallback()?.invoke("No playable stream from this source")
                                getOnErrorCallback()?.invoke()
                                withPlayer {
                                    stop()
                                    clearMediaItems()
                                }
                            }
                        }
                    }
                    return@safeLaunch
                }

                val item = buildMediaItem(entry, uri)

                withContext(Dispatchers.Main) {
                    ensureActive()
                    if (isReleasedProvider()) return@withContext
                    if (activePlaybackRequestId.get() != requestId) {
                        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry STALE (before main sync): track='${track.title}', reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")
                        return@withContext
                    }

                    var sessionId = 0
                    withPlayerSuspend {
                        if (activePlaybackRequestId.get() != requestId) {
                            if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry STALE (inside withPlayerSuspend): track='${track.title}', reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")
                            return@withPlayerSuspend
                        }
                        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry setMediaItem: track='${track.title}', reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")
                        val steadyTarget = computeTargetDeckVolume()
                        if (kotlin.math.abs(volume - steadyTarget) > 0.005f) {
                            volume = steadyTarget
                        }
                        playbackParameters = PlaybackParameters(currentPlaybackSpeedProvider(), currentPlaybackPitchProvider())
                        setMediaItem(item)
                        prepare()
                        if (startPos > 0) seekTo((startPos * 1000).toLong())
                        if (autoPlay) {
                            playWhenReady = true
                            play()
                            ensureServiceStarted()
                        } else {
                            playWhenReady = false
                            pause()
                        }
                        sessionId = audioSessionId
                    }

                    if (activePlaybackRequestId.get() != requestId) {
                        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry STALE (after setMediaItem): track='${track.title}', reqId=$requestId, activeReqId=${activePlaybackRequestId.get()}")
                        return@withContext
                    }

                    // Strict Transactional Commit: Only after Media3 setMediaItem and prepare succeeded
                    commitPlaybackTransition(requestId, entry, autoPlay, startPos)
                    setupPrimaryEnhancer(sessionId)
                }
            } catch (e: CancellationException) {
                if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "internalPlayQueueEntry CANCELLED: track='${track.title}', reqId=$requestId")
                throw e
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "AudioPlayerManager.internalPlayQueueEntry - attempt")
                Log.e(tag, "Playback Error: ${e.message}")
                withContext(Dispatchers.Main) {
                    if (activePlaybackRequestId.get() == requestId) {
                        val errHandler = errorRecoveryHandlerProvider()
                        synchronized(playerLock) {
                            setCurrentLoadingType(PlaybackLoadingType.NONE)
                        }
                        emitAuthoritativeState()
                        getOnLoadingStateCallback()?.invoke(PlaybackLoadingType.NONE)
                        getOnErrorMessageCallback()?.invoke("Playback error: ${e.message?.take(80) ?: "Unable to play track"}")
                        withPlayer {
                            pause()
                        }
                        errHandler.consecutiveFailures++
                        if (autoPlay) {
                            if (errHandler.consecutiveFailures <= 2) {
                                delay(500)
                                if (activePlaybackRequestId.get() == requestId) {
                                    skipToNextInternal()
                                }
                            } else {
                                Log.e(tag, "Consecutive playback failures reached limit, stopping auto-skip.")
                                errHandler.consecutiveFailures = 0
                                withPlayer { pause() }
                            }
                        }
                    }
                }
            } finally {
                pendingTransitionRequestId.compareAndSet(requestId, 0L)
            }
        }
        synchronized(playerLock) {
            setCurrentPlayJob(job)
        }
    }

    fun updateNextMediaItemInExoPlayer(expectedRequestId: Long? = null) {
        val currentTrack = currentPlayingTrackProvider()
        if (isReleasedProvider() || isPendingLazyRestoreActive() || currentTrack == null) {
            return
        }
        val currentPlayId = expectedRequestId ?: activePlaybackRequestId.get()
        if (activePlaybackRequestId.get() != currentPlayId) {
            return
        }
        val nextEntries = getNextUpcomingEntries(QueuePrefetchCacheManager.PREFETCH_LOOKAHEAD_COUNT)
        val nextEntry = nextEntries.firstOrNull()
        val nextTrack = nextEntry?.track
        val requestId = activePrefetchRequestId.incrementAndGet()
        getPrefetchNextJob()?.cancel()

        val dualDeckOwnsTransition = dualDeckEngine.isActive &&
            dualDeckEngine.autoMixEnabled &&
            currentRepeatModeProvider() != Player.REPEAT_MODE_ONE

        val activeCurrentEntry = currentQueueEntryProvider() ?: currentTrack.toQueueEntry()
        queuePrefetchManager.scheduleCurrentAndNextThreePrefetch(
            currentEntry = activeCurrentEntry,
            upcomingEntries = nextEntries,
            isOfflineMode = isOfflineModeProvider(),
            getRegisteredStreamUrl = { track ->
                val cacheKey = getStreamCacheKey(track)
                resolvedStreamUrls[cacheKey] ?: if (track.id != 0L) resolvedStreamUrls["id_${track.id}"] else null
            },
            onTrackPrefetched = { readyEntry, cachedFile ->
                if (isReleasedProvider() || activePlaybackRequestId.get() != currentPlayId) {
                    return@scheduleCurrentAndNextThreePrefetch
                }
                val readyTrack = readyEntry.track
                val cacheKey = getStreamCacheKey(readyTrack)
                resolvedStreamUrls[cacheKey] = cachedFile.absolutePath
                if (readyTrack.id != 0L) {
                    resolvedStreamUrls["id_${readyTrack.id}"] = cachedFile.absolutePath
                }

                val isCurrentlyPlayingSlot = readyEntry.entryId == activeCurrentEntry.entryId ||
                    isSameTrack(readyTrack, activeCurrentEntry.track)
                val dualDeckActiveNow = dualDeckEngine.isActive &&
                    dualDeckEngine.autoMixEnabled &&
                    currentRepeatModeProvider() != Player.REPEAT_MODE_ONE
                if (!isCurrentlyPlayingSlot && !dualDeckActiveNow && isGaplessEnabledProvider() && !isReleasedProvider() &&
                    activePlaybackRequestId.get() == currentPlayId
                ) {
                    scope.safeLaunch("UpgradePrefetchedMediaItem", Dispatchers.Main) {
                        if (isReleasedProvider() || activePlaybackRequestId.get() != currentPlayId) return@safeLaunch
                        val localUri = Uri.fromFile(cachedFile)
                        val upgradedItem = buildMediaItem(readyEntry, localUri)
                        withPlayerSuspend {
                            if (activePlaybackRequestId.get() != currentPlayId) return@withPlayerSuspend
                            val count = mediaItemCount
                            val currentIndex = currentMediaItemIndex
                            if (count > 0 && currentIndex in 0 until count && currentIndex + 1 < count) {
                                for (idx in (currentIndex + 1) until count) {
                                    if (idx !in 0 until mediaItemCount) break
                                    val existing = getMediaItemAt(idx)
                                    val existingEntry = existing.localConfiguration?.tag as? QueueEntry
                                    val existingTrack = existingEntry?.track ?: (existing.localConfiguration?.tag as? DownloadedTrack)
                                    val matches = (existingEntry != null && existingEntry.entryId == readyEntry.entryId) ||
                                        (existingTrack != null && isSameTrack(existingTrack, readyTrack))
                                    if (matches && existing.localConfiguration?.uri != localUri) {
                                        replaceMediaItem(idx, upgradedItem)
                                        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(tag, "Upgraded ExoPlayer queued item #$idx ('${readyTrack.title}') to pre-cached disk file")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            shouldContinue = {
                !isReleasedProvider() &&
                    !isPendingLazyRestoreActive() &&
                    activePlaybackRequestId.get() == currentPlayId &&
                    activePrefetchRequestId.get() == requestId
            },
            shouldPauseForPlaybackOrUi = {
                currentPlaybackStateProvider() == Player.STATE_BUFFERING ||
                    DevicePerformanceManager.isListScrollingActive ||
                    DevicePerformanceManager.isSheetAnimatingActive ||
                    !hasHealthyPlaybackBufferHeadroom()
            }
        )

        if (dualDeckOwnsTransition) {
            val cued = dualDeckEngine.cuedDeckState
            if (!dualDeckEngine.isAutoMixInProgress && cued != null && cued.entry.entryId != nextEntry?.entryId) {
                cancelDualDeckAutoMixIfActive()
            } else if (!dualDeckEngine.isAutoMixInProgress && dualDeckEngine.cuedRequestTrackId > 0L && nextEntry == null) {
                cancelDualDeckAutoMixIfActive()
            }
        }

        val gaplessEnabled = isGaplessEnabledProvider()
        withPlayer {
            val count = mediaItemCount
            val currentIndex = currentMediaItemIndex
            if (count > 0 && currentIndex in 0 until count && currentIndex + 1 < count) {
                val existingNextItem = getMediaItemAt(currentIndex + 1)
                val existingNextEntry = existingNextItem.localConfiguration?.tag as? QueueEntry
                val existingNextTrack = existingNextEntry?.track ?: (existingNextItem.localConfiguration?.tag as? DownloadedTrack)
                if (dualDeckOwnsTransition || !gaplessEnabled || existingNextTrack == null || existingNextTrack.id != nextTrack?.id ||
                    (nextEntry != null && existingNextEntry?.entryId != nextEntry.entryId)
                ) {
                    for (i in count - 1 downTo currentIndex + 1) {
                        if (i in 0 until mediaItemCount) {
                            removeMediaItem(i)
                        }
                    }
                }
            }
        }

        if (dualDeckOwnsTransition || nextEntries.isEmpty() || !gaplessEnabled) {
            return
        }

        val prefetchJob = scope.safeLaunch("AudioPlayerManagerPrefetch") {
            try {
                delay(650L)
                ensureActive()
                if (activePrefetchRequestId.get() != requestId || activePlaybackRequestId.get() != currentPlayId) return@safeLaunch

                val immediateNext = nextEntries.firstOrNull() ?: return@safeLaunch
                val uri = withContext(Dispatchers.IO) { resolveTrackMediaUri(immediateNext.track) }
                    ?: return@safeLaunch
                ensureActive()
                if (activePrefetchRequestId.get() != requestId || activePlaybackRequestId.get() != currentPlayId) return@safeLaunch

                val nextItem = buildMediaItem(immediateNext, uri)
                withContext(Dispatchers.Main) {
                    ensureActive()
                    if (activePrefetchRequestId.get() != requestId || activePlaybackRequestId.get() != currentPlayId) return@withContext
                    withPlayerSuspend {
                        this.shuffleModeEnabled = false
                        val count = mediaItemCount
                        val currentIndex = currentMediaItemIndex
                        if (count > 0 && currentIndex in 0 until count) {
                            for (i in count - 1 downTo currentIndex + 1) {
                                if (i in 0 until mediaItemCount) {
                                    removeMediaItem(i)
                                }
                            }
                            addMediaItem(nextItem)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "AudioPlayerManager.updateNextMediaItemInExoPlayer - attempt")
            }
        }
        setPrefetchNextJob(prefetchJob)
    }

    fun updateCurrentTrackRealFormat(format: Format) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val player = synchronized(playerLock) { exoPlayerProvider() } ?: return
        if (player.playbackState != Player.STATE_READY) return
        val sampleMime = format.sampleMimeType ?: ""
        if (sampleMime.isBlank() || sampleMime.equals("audio/none", ignoreCase = true)) return

        val track = currentPlayingTrackProvider() ?: return
        val tagObj = player.currentMediaItem?.localConfiguration?.tag
        val currentTag = (tagObj as? QueueEntry)?.track ?: (tagObj as? DownloadedTrack)
        if (currentTag != null && currentTag.id != track.id) return

        val sampleRateHz = format.sampleRate
        val rawBitrate = format.bitrate
        val pcmEncoding = format.pcmEncoding
        val formatChannelCount = format.channelCount
        if (sampleRateHz <= 0 && rawBitrate <= 0 && pcmEncoding == Format.NO_VALUE) {
            return
        }
        val playerDurationMs = player.duration

        scope.safeLaunch("UpdateTrackFormat", Dispatchers.IO) {
            val updatedTrack = AudioPlayerFormatInspector.inspectAndNotifyDac(
                context = context,
                track = track,
                sampleMime = sampleMime,
                sampleRateHz = sampleRateHz,
                rawBitrate = rawBitrate,
                pcmEncoding = pcmEncoding,
                formatChannelCount = formatChannelCount,
                playerDurationMs = playerDurationMs
            ) ?: return@safeLaunch

            var appliedCb: ((DownloadedTrack) -> Unit)? = null
            synchronized(playerLock) {
                if (currentPlayingTrackProvider()?.id == track.id) {
                    setCurrentPlayingTrack(updatedTrack)
                    appliedCb = getOnTrackFormatUpdatedCallback()
                }
            }
            if (appliedCb != null) {
                withContext(Dispatchers.Main) {
                    appliedCb?.invoke(updatedTrack)
                }
            }
        }
    }

    fun handleAutoTransition() {
        if (isCurrentPlayJobActive() ||
            pendingTransitionRequestId.get() != 0L ||
            dualDeckEngine.isAutoMixInProgress
        ) {
            return
        }
        val mediaItem = exoPlayerProvider()?.currentMediaItem ?: return
        val mediaId = mediaItem.mediaId
        val entryTag = mediaItem.localConfiguration?.tag as? QueueEntry
        val curEntry = currentQueueEntryProvider()

        val targetEntry = synchronized(playerLock) {
            entryTag
                ?: shuffleManager.findQueueEntryByEntryId(mediaId)
                ?: (mediaItem.localConfiguration?.tag as? DownloadedTrack)?.let {
                    shuffleManager.findQueueEntryByEntryId(curEntry?.entryId ?: "")
                }
                ?: shuffleManager.peekNextEntry(currentRepeatModeProvider(), curEntry)
        }

        if (targetEntry != null) {
            val isSameEntry = targetEntry.entryId == curEntry?.entryId
            if (isSameEntry && currentRepeatModeProvider() != Player.REPEAT_MODE_ONE) {
                return
            }
            val requestId = if (!isSameEntry) {
                val outgoingReqId = activePlaybackRequestId.get()
                if (!trackEndAdvanceGate.tryClaimTrackEndAdvance(outgoingReqId)) {
                    return
                }
                activePlaybackRequestId.incrementAndGet()
            } else {
                // REPEAT_MODE_ONE loop: keep requestId and leave TrackEndAdvanceGate unclaimed
                // so disabling Repeat One later still allows natural STATE_ENDED advancement.
                activePlaybackRequestId.get()
            }
            setLastAutoTransitionTimestamp(System.currentTimeMillis())
            commitPlaybackTransition(requestId, targetEntry)
        }
    }
}
