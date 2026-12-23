package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.createNewPlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.ui.viewmodel.FavoriteTrackLookup
import com.anuj.obsidian.ui.viewmodel.patchTracksFavorites
import com.anuj.obsidian.data.model.ShuffleTraversal
import com.anuj.obsidian.data.model.AuthoritativePlaybackState
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.resume
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
class AudioPlayerManager(
    internal val context: Context,
    internal val scope: CoroutineScope
) {
    internal val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    internal var exoPlayerInstance: ExoPlayer? = null
    internal val playerLock = Any()

    private fun getOrCreateExoPlayer(): ExoPlayer? {
        val existing = synchronized(playerLock) {
            if (isReleased) return null
            exoPlayerInstance
        }
        if (existing != null) return existing
        val created = buildGlitchFreePlayer()
        var staleCreated: ExoPlayer? = null
        val winner = synchronized(playerLock) {
            when {
                isReleased -> {
                    staleCreated = created
                    null
                }
                exoPlayerInstance != null -> {
                    staleCreated = created
                    exoPlayerInstance
                }
                else -> {
                    exoPlayerInstance = created
                    created
                }
            }
        }
        staleCreated?.let { stale ->
            try {
                runCatching {
                    stale.removeAnalyticsListener(analyticsListener)
                    stale.release()
                }.onFailure { err -> Log.w(TAG, "Failed releasing superseded ExoPlayer: ${err.message}") }
            } finally {
                ObsidianCacheDataSourceFactory.unregisterActivePlayer(stale)
            }
        }
        return winner
    }

    fun getExoPlayerOrNull(): ExoPlayer? = getOrCreateExoPlayer()

    val exoPlayer: ExoPlayer
        get() {
            val existing = synchronized(playerLock) {
                if (isReleased) {
                    isReleased = false
                }
                exoPlayerInstance
            }
            if (existing != null) return existing
            val created = buildGlitchFreePlayer()
            var staleCreated: ExoPlayer? = null
            val winner = synchronized(playerLock) {
                val current = exoPlayerInstance
                if (current != null) {
                    staleCreated = created
                    current
                } else {
                    exoPlayerInstance = created
                    created
                }
            }
            staleCreated?.let { stale ->
                try {
                    runCatching {
                        stale.removeAnalyticsListener(analyticsListener)
                        stale.release()
                    }.onFailure { err -> Log.w(TAG, "Failed releasing superseded ExoPlayer: ${err.message}") }
                } finally {
                    ObsidianCacheDataSourceFactory.unregisterActivePlayer(stale)
                }
            }
            return winner
        }

    internal var onProgressCallback: ((Float, Int) -> Unit)? = null
    internal var onCompletionCallback: (() -> Unit)? = null
    internal var onLoadingStateCallback: ((PlaybackLoadingType) -> Unit)? = null
    internal var onQueueChangedCallback: ((List<DownloadedTrack>) -> Unit)? = null
    internal var onErrorCallback: (() -> Unit)? = null
    internal var onErrorMessageCallback: ((String) -> Unit)? = null
    internal var onTrackTransitionedCallback: ((DownloadedTrack?) -> Unit)? = null
    internal var onTrackFormatUpdatedCallback: ((DownloadedTrack) -> Unit)? = null
    internal var nextRecommendedTrackProvider: ((DownloadedTrack?) -> DownloadedTrack?)? = null
    internal var onlineChartTracksProvider: (() -> List<DownloadedTrack>)? = null
    internal var onEarlySkipCallback: ((DownloadedTrack) -> Unit)? = null
    internal var onPlaybackPreferencesChangedCallback: (() -> Unit)? = null

    internal fun notifyPlaybackPreferencesChanged() {
        val cb = onPlaybackPreferencesChangedCallback
        if (cb != null) {
            cb.invoke()
        } else if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
            val repo = com.anuj.obsidian.ObsidianApplication.getRepositoryOrNull()
            if (repo != null) {
                repo.persistAdvancedShuffleMode(getAdvancedShuffleMode().name)
                repo.persistSmartShuffleMode(getSmartShuffleMode().name)
                repo.persistAutoplayMode(getAutoplayMode().name)
            }
        }
    }

    fun setNextRecommendedTrackProvider(provider: ((DownloadedTrack?) -> DownloadedTrack?)?) {
        nextRecommendedTrackProvider = provider
    }

    fun setOnlineChartTracksProvider(provider: (() -> List<DownloadedTrack>)?) {
        onlineChartTracksProvider = provider
    }

    fun setOnEarlySkipCallback(callback: ((DownloadedTrack) -> Unit)?) {
        onEarlySkipCallback = callback
    }

    internal val volumeNormalizationController = VolumeNormalizationController(context, scope)

    internal val errorRecoveryHandler by lazy { buildErrorRecoveryHandler() }
    internal val dualDeckAutoMixCoordinator: DualDeckAutoMixCoordinator by lazy { buildDualDeckAutoMixCoordinator() }
    internal val progressTracker: PlaybackProgressTracker by lazy { buildProgressTracker() }

    @Volatile internal var isPlayingState: Boolean = false
    @Volatile internal var playWhenReadyState: Boolean = false
    @Volatile internal var currentPlaybackState: Int = Player.STATE_IDLE
    @Volatile internal var currentRepeatMode: Int = Player.REPEAT_MODE_OFF
    @Volatile internal var currentPlaybackSpeed: Float = 1.0f
    @Volatile internal var currentPlaybackPitch: Float = 1.0f
    @Volatile internal var sleepFadeMultiplier: Float = 1.0f
    @Volatile internal var pendingLazyRestoreEntry: QueueEntry? = null
    @Volatile internal var pendingLazyRestorePosSec: Float = 0f

    internal fun computeTargetDeckVolume(): Float {
        val base = if (dualDeckEngine.isActive) {
            dualDeckEngine.currentReplayGainMultiplier.coerceIn(0.15f, 1.0f)
        } else {
            basePlaybackVolume.coerceIn(0.05f, 1.0f)
        }
        return (base * sleepFadeMultiplier).coerceIn(0f, 1f)
    }

    internal val transportCoordinator: PlayerTransportCoordinator by lazy { buildTransportCoordinator() }
    internal val queueOperationsHelper: PlayerQueueOperationsHelper by lazy { buildQueueOperationsHelper() }
    internal val entryTransitionCoordinator: PlayerEntryTransitionCoordinator by lazy { buildEntryTransitionCoordinator() }
    internal val streamAndPositionHelper: PlayerStreamAndPositionHelper by lazy { buildStreamAndPositionHelper() }
    internal val configHelper: PlayerAudioConfigHelper by lazy { buildConfigHelper() }

    fun setVisualizerFadeOpacity(opacity: Float) = configHelper.setVisualizerFadeOpacity(opacity)
    fun getVisualizerFadeOpacity(): Float = configHelper.getVisualizerFadeOpacity()
    fun setVisualizerFadeMode(mode: com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode) =
        configHelper.setVisualizerFadeMode(mode)
    fun getVisualizerFadeController(): com.anuj.obsidian.ui.visualizer.VisualizerFadeController =
        configHelper.getVisualizerFadeController()
    fun updateVisualizerFade(bass: Float, mid: Float, treble: Float) =
        configHelper.updateVisualizerFade(bass, mid, treble)
    fun onAudioFrameAnalyzed(bass: Float, mid: Float, treble: Float) =
        updateVisualizerFade(bass, mid, treble)

    fun isPlaying(): Boolean = isPlayingState
    fun playWhenReady(): Boolean = playWhenReadyState
    fun getPlaybackState(): Int = currentPlaybackState
    fun getRepeatMode(): Int = currentRepeatMode
    fun getAutoplayMode(): com.anuj.obsidian.ui.AutoplayMode = synchronized(playerLock) { autoplayMode }
    fun getRecentAutoplayTrackIds(): Set<Long> = synchronized(playerLock) { recentAutoplayTrackIds.toSet() }

    fun withPlayer(action: ExoPlayer.() -> Unit) {
        val executeOnMain = {
            if (!isReleased) {
                try {
                    val player = getOrCreateExoPlayer()
                    if (player != null && !isReleased) {
                        player.action()
                    }
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "AudioPlayerManager.withPlayer")
                    Log.e("AudioPlayerManager", "Error executing player action: ${e.message}", e)
                }
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            executeOnMain()
        } else {
            mainHandler.post { executeOnMain() }
        }
    }

    suspend fun withPlayerSuspend(action: ExoPlayer.() -> Unit) {
        withContext(Dispatchers.Main) {
            if (!isReleased) {
                try {
                    val player = getOrCreateExoPlayer()
                    if (player != null && !isReleased) {
                        player.action()
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "AudioPlayerManager.withPlayerSuspend")
                    Log.e("AudioPlayerManager", "Error in withPlayerSuspend: ${e.message}", e)
                }
            }
        }
    }

    internal fun clampSeekTargetMs(requestedMs: Long, playerDurationMs: Long, trackDurationSec: Int): Long =
        streamAndPositionHelper.clampSeekTargetMs(requestedMs, playerDurationMs, trackDurationSec)

    internal inline fun postMainOutsideLock(crossinline block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }
    internal val activePlaybackRequestId = java.util.concurrent.atomic.AtomicLong(0L)
    internal val activePrefetchRequestId = java.util.concurrent.atomic.AtomicLong(0L)
    internal val pendingTransitionRequestId = java.util.concurrent.atomic.AtomicLong(0L)
    internal val trackEndAdvanceGate = com.anuj.obsidian.audio.gapless.GaplessPlaybackCoordinator.TrackEndAdvanceGate()

    @Volatile
    internal var isReleased = false

    internal val resolvedStreamUrls = ConcurrentHashMap<String, String>()
    internal val activeResolutions = ConcurrentHashMap<Long, Deferred<String>>()

    internal fun cacheResolvedStreamUrl(key: String, url: String) =
        streamAndPositionHelper.cacheResolvedStreamUrl(key, url)

    internal fun getStreamCacheKey(track: DownloadedTrack): String =
        streamAndPositionHelper.getStreamCacheKey(track)

    internal fun isSameTrack(a: DownloadedTrack?, b: DownloadedTrack?): Boolean =
        streamAndPositionHelper.isSameTrack(a, b)

    // Playback State
    internal var currentQueueEntry: QueueEntry? = null
    internal var currentPlayingTrack: DownloadedTrack? = null
    internal val shuffleManager = ShuffleManager()
    val queuePrefetchManager = QueuePrefetchCacheManager(context, scope).apply {
        protectedPathsSupplier = { getProtectedPaths() }
    }

    @Volatile internal var currentLoadingType: PlaybackLoadingType = PlaybackLoadingType.NONE

    internal fun hasHealthyPlaybackBufferHeadroom(): Boolean =
        streamAndPositionHelper.hasHealthyPlaybackBufferHeadroom()

    fun getCurrentLoadingType(): PlaybackLoadingType = synchronized(playerLock) { currentLoadingType }
    fun getExoPlayerPlaybackState(): Int {
        return if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runCatching { exoPlayerInstance?.playbackState ?: currentPlaybackState }.getOrDefault(currentPlaybackState)
        } else {
            currentPlaybackState
        }
    }

    internal fun resolveExoPlayerRepeatMode(logicalRepeatMode: Int): Int =
        if (logicalRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

    fun isLikelyLocalTrack(track: DownloadedTrack?): Boolean =
        streamAndPositionHelper.isLikelyLocalTrack(track)

    private val _playbackStateFlow = MutableStateFlow(AuthoritativePlaybackState())
    val playbackStateFlow: StateFlow<AuthoritativePlaybackState> = _playbackStateFlow.asStateFlow()

    // A-B Section Loop State
    val abLoopStartMsFlow: StateFlow<Long?> get() = configHelper.abLoopStartMsFlow
    val abLoopEndMsFlow: StateFlow<Long?> get() = configHelper.abLoopEndMsFlow

    fun setLoopPointA(posMs: Long = getCurrentPositionMs()) = configHelper.setLoopPointA(posMs)
    fun setLoopPointB(posMs: Long = getCurrentPositionMs()) = configHelper.setLoopPointB(posMs)
    fun clearAbLoop() = configHelper.clearAbLoop()

    val dualDeckEngine = com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine(context)
    val dualDeckTelemetryFlow: StateFlow<com.anuj.obsidian.audio.dualdeck.ObsidianEngineTelemetry> = dualDeckEngine.telemetry
    internal val musicAudioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    fun emitAuthoritativeState() {
        _playbackStateFlow.value = getAuthoritativeState()
    }
    internal var allLibraryTracks: List<DownloadedTrack> = emptyList()
    internal var autoplayMode: com.anuj.obsidian.ui.AutoplayMode = com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY
    internal val recentAutoplayTrackIds = ArrayDeque<Long>()

    internal fun recordAutoplayTrackLocked(track: DownloadedTrack?) {
        val id = track?.id ?: return
        if (id <= 0L) return
        recentAutoplayTrackIds.remove(id)
        recentAutoplayTrackIds.addLast(id)
        while (recentAutoplayTrackIds.size > 30) {
            recentAutoplayTrackIds.removeFirst()
        }
    }
    @Volatile internal var isOfflineMode: Boolean = false
    internal var isGaplessEnabled: Boolean = true
    internal var crossfadeDurationSec: Float = 0f
    internal var headsetAutoresume: Boolean = false
    internal var headsetFadeOutOnDisconnect: Boolean = false
    internal var headsetFadeOutDurationSec: Float = 1.5f
    internal val audioFocusCoordinator: AudioFocusCoordinator by lazy {
        streamAndPositionHelper.buildAudioFocusCoordinator(
            dualDeckEngine = dualDeckEngine,
            playWhenReadyStateProvider = { playWhenReadyState },
            setPlayingFalse = { isPlayingState = false },
            withPlayer = ::withPlayer,
            setupPrimaryEnhancer = ::setupPrimaryEnhancer,
            isSleepFadeActive = { transportCoordinator.isSleepFadeActive() },
            play = ::play,
            fadeOutAndPause = ::fadeOutAndPause
        )
    }

    internal var currentPlayJob: Job? = null
    internal var prefetchNextJob: Job? = null
    internal var bufferingWatchdogJob: Job? = null
    internal var offloadObserverJob: Job? = null
    internal var usbDeviceObserverJob: Job? = null
    @Volatile internal var lastAutoTransitionTimestamp: Long = 0L

    internal val analyticsListener: androidx.media3.exoplayer.analytics.AnalyticsListener by lazy {
        PlayerListenerBridge.createAnalyticsListener(::updateCurrentTrackRealFormat)
    }

    init {
        offloadObserverJob = configHelper.observeOffload()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            usbDeviceObserverJob = scope.safeLaunch("UsbDacPreferredDeviceObserver", Dispatchers.Main.immediate) {
                var lastAppliedDeviceId: Int? = -1
                com.anuj.obsidian.audio.usb.UsbDacOutputManager.preferredUsbAudioDevice.collect { usbDevice ->
                    val nextId = usbDevice?.id
                    if (nextId == lastAppliedDeviceId) return@collect
                    lastAppliedDeviceId = nextId
                    val playerSnapshot = synchronized(playerLock) {
                        if (isReleased) return@collect
                        exoPlayerInstance
                    }
                    runCatching { playerSnapshot?.setPreferredAudioDevice(usbDevice) }
                        .onFailure { err -> Log.w(TAG, "setPreferredAudioDevice failed: ${err.message}") }
                    dualDeckEngine.applyPreferredAudioDevice(usbDevice)
                    runCatching { com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.applyPreferredAudioDevice(usbDevice) }
                    runCatching { com.anuj.obsidian.audio.mastering.NeuralFocusSynthController.applyPreferredAudioDevice(usbDevice) }
                }
            }
        }
    }

    internal fun applyOffloadPreferences(eligible: Boolean? = null) = configHelper.applyOffloadPreferences(eligible)

    internal fun flushPendingOffloadPreferences() = configHelper.flushPendingOffloadPreferences()

    internal val playerListener: Player.Listener by lazy { buildPlayerListener() }

    init {
        withPlayer {
            // Ensure initial player instance is initialized on main thread
        }
    }

    fun setCallbacks(
        onProgress: (Float, Int) -> Unit,
        onCompletion: () -> Unit,
        onLoadingState: (PlaybackLoadingType) -> Unit,
        onQueueChanged: (List<DownloadedTrack>) -> Unit,
        onError: (() -> Unit)? = null,
        onErrorMessage: ((String) -> Unit)? = null,
        onTrackTransitioned: ((DownloadedTrack?) -> Unit)? = null,
        onTrackFormatUpdated: ((DownloadedTrack) -> Unit)? = null
    ) {
        onProgressCallback = onProgress
        onCompletionCallback = onCompletion
        onLoadingStateCallback = onLoadingState
        onQueueChangedCallback = onQueueChanged
        onErrorCallback = onError
        onErrorMessageCallback = onErrorMessage
        onTrackTransitionedCallback = onTrackTransitioned
        onTrackFormatUpdatedCallback = onTrackFormatUpdated
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        basePlaybackVolume = clamped
        withPlayer { this.volume = clamped }
    }

    internal fun buildMediaSourceFactory(): DefaultMediaSourceFactory {
        return ObsidianExoPlayerFactory.buildMediaSourceFactory(context)
    }

    private fun buildGlitchFreePlayer(): ExoPlayer {
        return ObsidianExoPlayerFactory.buildGlitchFreePlayer(
            context = context,
            dualDeckEngine = dualDeckEngine,
            musicAudioAttributes = musicAudioAttributes,
            headsetFadeOutOnDisconnect = headsetFadeOutOnDisconnect,
            skipSilenceEnabled = configHelper.skipSilenceEnabled,
            isVolumeNormalizationEnabled = volumeNormalizationController.isEnabled,
            playbackSpeed = currentPlaybackSpeed,
            playbackPitch = currentPlaybackPitch,
            playerListener = playerListener,
            analyticsListener = analyticsListener,
            onInitialStateReady = { playWhenReady, playbackState, initialOffloadEligible ->
                playWhenReadyState = playWhenReady
                currentPlaybackState = playbackState
                configHelper.lastAppliedOffloadEnabled = initialOffloadEligible
                configHelper.pendingOffloadEligible = null
            }
        )
    }

    fun buildMediaItem(entry: QueueEntry, uri: Uri): MediaItem {
        return ObsidianMediaItemFactory.buildMediaItem(context, entry, uri)
    }

    fun buildMediaItem(track: DownloadedTrack, uri: Uri): MediaItem {
        val existingEntry = synchronized(playerLock) {
            currentQueueEntry?.takeIf { it.track.id == track.id } ?: track.toQueueEntry()
        }
        return ObsidianMediaItemFactory.buildMediaItem(context, existingEntry, uri)
    }

    fun setGaplessConfig(enabled: Boolean, crossfadeSec: Float) = configHelper.setGaplessConfig(enabled, crossfadeSec)
    fun setOfflineMode(enabled: Boolean) { isOfflineMode = enabled }
    fun setHeadsetConfig(autoresume: Boolean, fadeOut: Boolean, fadeOutDur: Float) =
        configHelper.setHeadsetConfig(autoresume, fadeOut, fadeOutDur)
    fun setSkipSilenceEnabled(enabled: Boolean) = configHelper.setSkipSilenceEnabled(enabled)
    fun setVolumeNormalization(enabled: Boolean) = configHelper.setVolumeNormalization(enabled)
    fun getPlaybackEngineMode(): String = configHelper.getPlaybackEngineMode()
    fun setPlaybackEngineMode(modeName: String) = configHelper.setPlaybackEngineMode(modeName)
    fun setDualDeckConfig(
        autoMixEnabled: Boolean,
        autoMixDurationSec: Float,
        aAudioLowLatency: Boolean,
        replayGainModeName: String
    ) = configHelper.setDualDeckConfig(autoMixEnabled, autoMixDurationSec, aAudioLowLatency, replayGainModeName)

    internal fun cancelDualDeckAutoMixIfActive() {
        dualDeckAutoMixCoordinator.cancelDualDeckAutoMixIfActive()
    }

    fun isCurrentTrackLocal(): Boolean = configHelper.isCurrentTrackLocal()

    @Volatile internal var basePlaybackVolume: Float = 1.0f

    private fun applyVolumeNormalization() = configHelper.applyVolumeNormalization()

    fun updateTrackData(track: DownloadedTrack) {
        if (currentPlayingTrack?.id == track.id) {
            currentPlayingTrack = track
            if (track.durationSeconds > 0 && streamAndPositionHelper.lastKnownDurationSec <= 0) {
                streamAndPositionHelper.lastKnownDurationSec = track.durationSeconds
            }
            // Do NOT call replaceMediaItem() on the currently playing item: replacing the active MediaItem
            // mid-playback causes ExoPlayer to briefly reset/glitch the live audio pipeline. Updating
            // currentPlayingTrack + notification metadata keeps playback 100% glitch-free.
            ObsidianPlaybackService.updateNotification()
        }
    }

    fun setAllLibraryTracks(tracks: List<DownloadedTrack>) {
        setLibraryTracks(tracks)
    }

    fun setAutoplayMode(mode: com.anuj.obsidian.ui.AutoplayMode) {
        val logicalRepeat = when (mode) {
            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE -> androidx.media3.common.Player.REPEAT_MODE_ONE
            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL -> androidx.media3.common.Player.REPEAT_MODE_ALL
            com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY,
            com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK -> androidx.media3.common.Player.REPEAT_MODE_OFF
        }
        synchronized(playerLock) {
            autoplayMode = mode
            currentRepeatMode = logicalRepeat
        }
        val exoRepeat = resolveExoPlayerRepeatMode(logicalRepeat)
        withPlayer {
            repeatMode = exoRepeat
        }
        updateNextMediaItemInExoPlayer()
        ObsidianPlaybackService.updateNotification()
        notifyPlaybackPreferencesChanged()
        emitAuthoritativeState()
    }

    fun cycleAutoplayMode(): com.anuj.obsidian.ui.AutoplayMode {
        val modes = com.anuj.obsidian.ui.AutoplayMode.entries
        val current = getAutoplayMode()
        val next = modes[(modes.indexOf(current) + 1) % modes.size]
        setAutoplayMode(next)
        return next
    }

    fun updateLibraryContext(tracks: List<DownloadedTrack>) {
        synchronized(playerLock) {
            val currentPos = shuffleManager.getPlaybackContext().contextPosition
            shuffleManager.reconcileLibraryContext(tracks, startIndex = currentPos, shuffle = shuffleManager.isShuffleEnabled())
        }
        updateNextMediaItemInExoPlayer()
    }

    fun getCachedStreamUrl(id: Long): String? = resolvedStreamUrls["id_$id"]
    
    fun getCurrentTrack(): DownloadedTrack? = synchronized(playerLock) { currentPlayingTrack }
    fun getExplicitQueueEntries(): List<QueueEntry> {
        return synchronized(playerLock) {
            shuffleManager.getExplicitQueueEntries()
        }
    }

    fun getExplicitQueue(): List<DownloadedTrack> = synchronized(playerLock) { shuffleManager.getExplicitQueue() }
    
    fun isShuffleEnabled(): Boolean = synchronized(playerLock) { shuffleManager.isShuffleEnabled() }

    fun setShuffleEnabled(enabled: Boolean) = queueOperationsHelper.setShuffleEnabled(enabled)
    fun setAdvancedShuffleMode(mode: AdvancedShuffleMode) = queueOperationsHelper.setAdvancedShuffleMode(mode)
    fun setQueueReturnMode(mode: QueueReturnMode) = queueOperationsHelper.setQueueReturnMode(mode)
    fun restoreExplicitQueue(tracks: List<DownloadedTrack>) = queueOperationsHelper.restoreExplicitQueue(tracks)
    fun addTracksToNextQueue(tracks: List<DownloadedTrack>) = queueOperationsHelper.addTracksToNextQueue(tracks)
    fun addToQueue(tracks: List<DownloadedTrack>) = queueOperationsHelper.addToQueue(tracks)
    fun moveQueueItem(from: Int, to: Int) = queueOperationsHelper.moveQueueItem(from, to)
    fun reorderUpcomingTrack(fromIndex: Int, toIndex: Int) = queueOperationsHelper.reorderUpcomingTrack(fromIndex, toIndex)
    fun replaceExplicitQueueOrder(entries: List<QueueEntry>) = queueOperationsHelper.replaceExplicitQueueOrder(entries)
    fun replaceUpcomingOrder(entries: List<QueueEntry>) = queueOperationsHelper.replaceUpcomingOrder(entries)
    fun updateTrackMetadataOnly(updated: DownloadedTrack) {
        var isCurrent = false
        synchronized(playerLock) {
            if (currentPlayingTrack?.id == updated.id && (updated.id > 0L || currentPlayingTrack?.localFilePath == updated.localFilePath)) {
                currentPlayingTrack = updated
                isCurrent = true
            }
            currentQueueEntry?.let { cur ->
                if (cur.track.id == updated.id && (updated.id > 0L || cur.track.localFilePath == updated.localFilePath)) {
                    currentQueueEntry = cur.copy(track = updated)
                    isCurrent = true
                }
            }
            shuffleManager.updateTrackMetadataInState(updated)
        }
        if (isCurrent && !ObsidianPlaybackService.isServiceNotificationActive()) {
            ObsidianWidgetProvider.updateWidgetsFromSnapshot(
                context = context,
                track = updated,
                isPlaying = isPlaying() || playWhenReady()
            )
        }
        ObsidianPlaybackService.updateNotification()
        ObsidianPlaybackTileService.requestTileUpdate(context)
        emitAuthoritativeState()
    }

    fun updateTracksFavoriteOnly(updatedTracks: List<DownloadedTrack>) {
        if (updatedTracks.isEmpty()) return
        val lookup = FavoriteTrackLookup(updatedTracks.map { it to it.isFavorite })
        var currentChanged = false
        var currentAfter: DownloadedTrack? = null
        synchronized(playerLock) {
            val cur = currentPlayingTrack
            if (cur != null) {
                val nextFavorite = lookup.favoriteFor(cur)
                if (nextFavorite != null && cur.isFavorite != nextFavorite) {
                    currentPlayingTrack = cur.copy(isFavorite = nextFavorite)
                    currentChanged = true
                }
            }
            currentQueueEntry?.let { entry ->
                val nextFavorite = lookup.favoriteFor(entry.track)
                if (nextFavorite != null && entry.track.isFavorite != nextFavorite) {
                    currentQueueEntry = entry.copy(track = entry.track.copy(isFavorite = nextFavorite))
                    currentChanged = true
                }
            }
            if (allLibraryTracks.isNotEmpty()) {
                val patched = patchTracksFavorites(allLibraryTracks, lookup)
                if (patched !== allLibraryTracks) allLibraryTracks = patched
            }
            shuffleManager.updateTracksFavoriteInState(updatedTracks)
            currentAfter = currentPlayingTrack
        }
        if (currentChanged) {
            val cur = currentAfter
            if (cur != null && !ObsidianPlaybackService.isServiceNotificationActive()) {
                ObsidianWidgetProvider.updateWidgetsFromSnapshot(
                    context = context,
                    track = cur,
                    isPlaying = isPlaying() || playWhenReady()
                )
            }
            ObsidianPlaybackService.updateNotification()
            ObsidianPlaybackTileService.requestTileUpdate(context)
        }
    }

    fun updateTrackLyrics(trackId: Long, lyrics: String, title: String = "", artist: String = "") {
        if (lyrics.isBlank()) return
        var changedCurrent = false
        var updatedTrackRef: DownloadedTrack? = null
        synchronized(playerLock) {
            val cur = currentPlayingTrack
            if (cur != null && (cur.id == trackId || (title.isNotBlank() && cur.title.equals(title, ignoreCase = true) && cur.artist.equals(artist, ignoreCase = true)))) {
                if (cur.lyrics != lyrics) {
                    val updated = cur.copy(lyrics = lyrics)
                    currentPlayingTrack = updated
                    currentQueueEntry = currentQueueEntry?.copy(track = updated)
                    shuffleManager.updateTrackMetadataInState(updated)
                    updatedTrackRef = updated
                    changedCurrent = true
                }
            }
        }
        if (changedCurrent) {
            ObsidianPlaybackService.onLyricsStateChanged()
            updatedTrackRef?.let { ObsidianWidgetProvider.onTrackLyricsUpdated(context, it) }
            ObsidianPlaybackTileService.requestTileUpdate(context)
            emitAuthoritativeState()
        }
    }

    fun buildSessionSnapshot(): com.anuj.obsidian.data.model.PlaybackSessionSnapshot? {
        return PlaybackSessionSnapshotHelper.buildSessionSnapshot(
            playerLock = playerLock,
            getCurrentPositionMs = ::getCurrentPositionMs,
            currentPlayingTrackProvider = { currentPlayingTrack },
            shuffleManager = shuffleManager,
            currentRepeatModeProvider = { currentRepeatMode },
            autoplayModeProvider = { autoplayMode },
            currentPlaybackSpeedProvider = { currentPlaybackSpeed },
            currentPlaybackPitchProvider = { currentPlaybackPitch }
        )
    }

    fun restoreSessionSnapshot(
        snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot,
        autoPlay: Boolean = false
    ) {
        PlaybackSessionSnapshotHelper.restoreSessionSnapshot(
            context = context,
            snapshot = snapshot,
            autoPlay = autoPlay,
            playerLock = playerLock,
            shuffleManager = shuffleManager,
            isSameTrack = ::isSameTrack,
            registerDirectStreamUrl = ::registerDirectStreamUrl,
            currentPlayingTrackProvider = { currentPlayingTrack },
            isPlayingStateProvider = { isPlayingState },
            applyRestoredStateLocked = { repeatMode, restoredAutoplayMode, speed, pitch, selectedEntry, initialPosMs, clampedStartSec, shouldAutoPlay ->
                // New snapshots carry the exact mode; legacy ones (null) derive ONE/ALL
                // from repeatMode and keep the current setting for OFF.
                val resolvedAutoplayMode = restoredAutoplayMode ?: when (repeatMode) {
                    Player.REPEAT_MODE_ONE -> com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE
                    Player.REPEAT_MODE_ALL -> com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL
                    else -> autoplayMode
                }
                autoplayMode = resolvedAutoplayMode
                // A carried mode is authoritative; legacy snapshots keep repeatMode as-is.
                currentRepeatMode = if (restoredAutoplayMode != null) when (resolvedAutoplayMode) {
                    com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                    com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
                    com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY,
                    com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK -> Player.REPEAT_MODE_OFF
                } else repeatMode
                withPlayer { this.repeatMode = resolveExoPlayerRepeatMode(currentRepeatMode) }
                currentPlaybackSpeed = speed
                currentPlaybackPitch = pitch
                currentQueueEntry = selectedEntry
                currentPlayingTrack = selectedEntry.track
                streamAndPositionHelper.lastObservedPlayerPosMs = initialPosMs
                lastSeekTargetPositionMs = initialPosMs
                streamAndPositionHelper.seekBasePositionMs = initialPosMs
                streamAndPositionHelper.lastKnownDurationSec = selectedEntry.track.durationSeconds.coerceAtLeast(0)
                isPlayingState = shouldAutoPlay
                playWhenReadyState = shouldAutoPlay
                currentLoadingType = PlaybackLoadingType.NONE
                if (shouldAutoPlay) {
                    pendingLazyRestoreEntry = null
                    pendingLazyRestorePosSec = 0f
                } else {
                    // Keep ExoPlayer & pre-caching 100% idle until user explicitly clicks a song or taps Play
                    pendingLazyRestoreEntry = selectedEntry
                    pendingLazyRestorePosSec = clampedStartSec
                }
            },
            currentQueueEntryProvider = { currentQueueEntry },
            internalPlayQueueEntry = ::internalPlayQueueEntry,
            onProgressCallbackProvider = { onProgressCallback },
            emitAuthoritativeState = ::emitAuthoritativeState
        )
    }
    fun clearUpcomingTracks() = queueOperationsHelper.clearUpcomingTracks()
    fun clearAllQueueAndUpcoming() = queueOperationsHelper.clearAllQueueAndUpcoming()
    fun reshuffle() = queueOperationsHelper.reshuffle()
    fun setLibraryTracks(tracks: List<DownloadedTrack>) {
        val snapshot = tracks.toList()
        val shouldEmit = synchronized(playerLock) {
            allLibraryTracks = snapshot
            shuffleManager.setLibraryTracks(snapshot)
            currentPlayingTrack != null || snapshot.isNotEmpty()
        }
        if (shouldEmit) {
            emitAuthoritativeState()
        }
    }
    fun clearQueue() = queueOperationsHelper.clearQueue()
    fun removeFromQueue(index: Int): DownloadedTrack? = queueOperationsHelper.removeFromQueue(index)
    fun removeQueueEntriesByIds(
        entryIds: Set<String>,
        fallbackTrackByEntryId: Map<String, DownloadedTrack> = emptyMap()
    ): Int = queueOperationsHelper.removeQueueEntriesByIds(entryIds, fallbackTrackByEntryId)
    fun clearExcludedAutoplayTracks() = queueOperationsHelper.clearExcludedAutoplayTracks()
    fun clearAllForFullPlaybackReset() {
        synchronized(playerLock) {
            currentPlayingTrack = null
            currentQueueEntry = null
            pendingLazyRestoreEntry = null
            pendingLazyRestorePosSec = 0f
            isPlayingState = false
            playWhenReadyState = false
            currentLoadingType = PlaybackLoadingType.NONE
            currentPlaybackState = Player.STATE_IDLE
            shuffleManager.clearAllForFullPlaybackReset()
            recentAutoplayTrackIds.clear()
            streamAndPositionHelper.lastObservedPlayerPosMs = 0L
            streamAndPositionHelper.seekBasePositionMs = 0L
            streamAndPositionHelper.lastKnownDurationSec = 0
            streamAndPositionHelper.lastObservedBufferedAheadMs = 0L
            streamAndPositionHelper.seekSettledByDiscontinuity = true
            lastSeekTargetPositionMs = 0L
            lastSeekCommitTimeMs = 0L
            isUserSeeking = false
        }
        progressTracker.cancel()
        transportCoordinator.resetPlayback()
        emitAuthoritativeState()
        ObsidianPlaybackService.updateNotification()
        ObsidianPlaybackTileService.requestTileUpdate(context)
    }
    fun playQueueIndex(index: Int): DownloadedTrack? = queueOperationsHelper.playQueueIndex(index)
    fun getAdvancedShuffleMode(): AdvancedShuffleMode = synchronized(playerLock) { shuffleManager.getShuffleTraversal().mode }
    fun getQueueReturnMode(): QueueReturnMode = synchronized(playerLock) { shuffleManager.getQueueReturnMode() }
    fun shuffleExplicitQueue() = queueOperationsHelper.shuffleExplicitQueue()
    fun reshuffleUpcoming() = queueOperationsHelper.reshuffleUpcoming()

    fun getPlaybackContext(): PlaybackContext = synchronized(playerLock) { shuffleManager.getPlaybackContext() }
    fun getShuffleTraversal(): ShuffleTraversal = synchronized(playerLock) { shuffleManager.getShuffleTraversal() }
    fun getShuffledList(): List<DownloadedTrack> = synchronized(playerLock) { shuffleManager.getShuffledList() }

    fun restoreShuffledState(tracks: List<DownloadedTrack>, index: Int) =
        queueOperationsHelper.restoreShuffledState(tracks, index)

    fun getAuthoritativeState(): AuthoritativePlaybackState = queueOperationsHelper.getAuthoritativeState()

    fun getDurationSeconds(): Int = streamAndPositionHelper.getDurationSeconds()
    fun isSettlingSeek(): Boolean = streamAndPositionHelper.isSettlingSeek()
    fun getCurrentPositionMs(): Long = streamAndPositionHelper.getCurrentPositionMs()

    fun toggleShuffle() {
        val currentlyShuffling = isShuffleEnabled()
        val newMode = if (currentlyShuffling) {
            AdvancedShuffleMode.SHUFFLE_OFF
        } else {
            AdvancedShuffleMode.SHUFFLE_ALL
        }
        setAdvancedShuffleMode(newMode)
    }

    fun getQueuePositionInfo(): Pair<Int, Int> {
        synchronized(playerLock) {
            val cur = currentPlayingTrack
            val curEntryId = currentQueueEntry?.entryId
            val entries = if (shuffleManager.isShuffleEnabled()) {
                shuffleManager.getShuffledEntries().ifEmpty { shuffleManager.getPlaybackContext().entries }
            } else {
                shuffleManager.getPlaybackContext().entries
            }
            if (cur == null || entries.isEmpty()) return Pair(1, 1)
            val index = (if (curEntryId != null) entries.indexOfFirst { it.entryId == curEntryId } else -1)
                .takeIf { it >= 0 }
                ?: entries.indexOfFirst { isSameTrack(it.track, cur) }
            val displayIdx = if (index >= 0) index + 1 else 1
            val total = entries.size.coerceAtLeast(1)
            return Pair(displayIdx, total)
        }
    }

    fun getUpcomingQueueEntries(maxCount: Int = Int.MAX_VALUE): List<QueueEntry> {
        return PlaybackQueueResolutionHelper.getUpcomingQueueEntries(
            maxCount = maxCount,
            playerLock = playerLock,
            shuffleManager = shuffleManager,
            allLibraryTracksProvider = { allLibraryTracks },
            currentPlayingTrackProvider = { currentPlayingTrack },
            currentRepeatModeProvider = { currentRepeatMode },
            autoplayModeProvider = { autoplayMode },
            recentAutoplayTrackIdsProvider = { recentAutoplayTrackIds.toSet() },
            nextRecommendedTrackProvider = { nextRecommendedTrackProvider },
            isOfflineModeProvider = { isOfflineMode },
            onlineChartTracksProvider = { onlineChartTracksProvider?.invoke().orEmpty() }
        )
    }

    fun getUpcomingTracks(maxCount: Int = Int.MAX_VALUE): List<DownloadedTrack> {
        return getUpcomingQueueEntries(maxCount).map { it.track }
    }

    fun playUpcomingTrack(track: DownloadedTrack) {
        val targetEntry = synchronized(playerLock) {
            val found = shuffleManager.findUpcomingEntryForTrack(track)
            if (found != null) {
                found
            } else {
                val ctx = shuffleManager.getPlaybackContext()
                val idx = ctx.indexOfTrack(track)
                if (idx >= 0) {
                    if (!shuffleManager.isShuffleEnabled()) {
                        shuffleManager.setPlaybackContext(ctx, idx, false, AdvancedShuffleMode.SHUFFLE_OFF)
                    }
                    ctx.entries[idx]
                } else {
                    track.toQueueEntry()
                }
            }
        }
        internalPlayQueueEntry(targetEntry, 0f, autoPlay = true)
    }





    fun registerDirectStreamUrl(id: Long, url: String) {
        if (url.isNotBlank()) cacheResolvedStreamUrl("id_$id", url)
    }

    fun registerDirectStreamUrl(track: DownloadedTrack, url: String) {
        if (url.isNotBlank()) cacheResolvedStreamUrl(getStreamCacheKey(track), url)
    }

    fun playContext(
        context: PlaybackContext,
        startIndex: Int = 0,
        startPositionSec: Float = 0f,
        isShuffle: Boolean = false,
        repeatMode: Int = currentRepeatMode,
        autoPlay: Boolean = true,
        forceReshuffle: Boolean = false
    ) = performPlayContext(context, startIndex, startPositionSec, isShuffle, repeatMode, autoPlay, forceReshuffle)

    fun playPlaylist(
        tracks: List<DownloadedTrack>,
        startIndex: Int = 0,
        startPositionSec: Float = 0f,
        isShuffle: Boolean = false,
        repeatMode: Int = currentRepeatMode,
        autoPlay: Boolean = true,
        sourceType: PlaybackSourceType = PlaybackSourceType.PLAYLIST,
        sourceId: String = "",
        sourceTitle: String = "",
        forceReshuffle: Boolean = false
    ) {
        val context = PlaybackContext(
            sourceType = sourceType,
            sourceId = sourceId,
            sourceTitle = sourceTitle,
            tracks = tracks,
            contextPosition = startIndex
        )
        playContext(context, startIndex, startPositionSec, isShuffle, repeatMode, autoPlay, forceReshuffle)
    }

    fun playTrack(
        track: DownloadedTrack,
        directStreamUrl: String = "",
        contextTracks: List<DownloadedTrack>? = null,
        sourceType: PlaybackSourceType = PlaybackSourceType.ALL_SONGS,
        sourceId: String = ""
    ) = performPlayTrack(track, directStreamUrl, contextTracks, sourceType, sourceId)

    internal fun commitPlaybackTransition(requestId: Long, entry: QueueEntry, autoPlay: Boolean = true, startPos: Float = 0f) =
        entryTransitionCoordinator.commitPlaybackTransition(requestId, entry, autoPlay, startPos)

    internal fun internalPlayQueueEntry(entry: QueueEntry, startPos: Float, autoPlay: Boolean = true) =
        entryTransitionCoordinator.internalPlayQueueEntry(entry, startPos, autoPlay)

    internal fun internalPlayTrack(track: DownloadedTrack, startPos: Float, autoPlay: Boolean = true, skipHistoryPush: Boolean = false) {
        val existingEntry = synchronized(playerLock) {
            val curEntry = currentQueueEntry
            if (curEntry != null && isSameTrack(curEntry.track, track)) {
                curEntry
            } else {
                shuffleManager.getPlaybackContext().entries.firstOrNull { isSameTrack(it.track, track) }
                    ?: track.toQueueEntry()
            }
        }
        internalPlayQueueEntry(existingEntry, startPos, autoPlay)
    }

    suspend fun resolveTrackMediaUri(track: DownloadedTrack): Uri? {
        return PlaybackQueueResolutionHelper.resolveTrackMediaUri(
            context = context,
            track = track,
            isOfflineMode = isOfflineMode,
            queuePrefetchManager = queuePrefetchManager,
            resolvedStreamUrls = resolvedStreamUrls,
            getStreamCacheKey = ::getStreamCacheKey
        )
    }

    /**
     * Returns up to [maxCount] upcoming [QueueEntry] items in exact playback order:
     * 1. Explicit Queue ("Play Next" / "Add to Queue")
     * 2. Upcoming PlaybackContext / Shuffled traversal entries
     * 3. Repeat-All wrap-around or Autoplay Library fallback
     */
    fun getNextUpcomingEntries(maxCount: Int = QueuePrefetchCacheManager.PREFETCH_LOOKAHEAD_COUNT): List<QueueEntry> {
        return PlaybackQueueResolutionHelper.getNextUpcomingEntries(
            maxCount = maxCount,
            playerLock = playerLock,
            shuffleManager = shuffleManager,
            allLibraryTracksProvider = { allLibraryTracks },
            currentPlayingTrackProvider = { currentPlayingTrack },
            currentQueueEntryProvider = { currentQueueEntry },
            currentRepeatModeProvider = { currentRepeatMode },
            autoplayModeProvider = { autoplayMode },
            nextRecommendedTrackProvider = { nextRecommendedTrackProvider },
            registerDirectStreamUrl = ::registerDirectStreamUrl,
            recentAutoplayTrackIdsProvider = { recentAutoplayTrackIds.toSet() },
            isOfflineModeProvider = { isOfflineMode },
            onlineChartTracksProvider = { onlineChartTracksProvider?.invoke().orEmpty() }
        )
    }

    fun getNextEntryPreview(): QueueEntry? {
        return getNextUpcomingEntries(1).firstOrNull()
    }

    internal fun updateNextMediaItemInExoPlayer(expectedRequestId: Long? = null) =
        entryTransitionCoordinator.updateNextMediaItemInExoPlayer(expectedRequestId)

    fun updateCurrentTrack(track: DownloadedTrack) {
        synchronized(playerLock) {
            if (currentPlayingTrack?.title.equals(track.title, ignoreCase = true)) {
                currentPlayingTrack = track
            }
        }
    }

    internal fun updateCurrentTrackRealFormat(format: androidx.media3.common.Format) =
        entryTransitionCoordinator.updateCurrentTrackRealFormat(format)

    internal fun handleAutoTransition() = entryTransitionCoordinator.handleAutoTransition()

    internal fun advanceAfterTrackEnd() {
        skipToNextInternal()
    }

    fun getNextTrackPreview(): DownloadedTrack? = transportCoordinator.getNextTrackPreview()
    fun getPreviousTrackPreview(): DownloadedTrack? = transportCoordinator.getPreviousTrackPreview()
    fun skipToNext() = transportCoordinator.skipToNext()
    internal fun skipToNextInternal() = transportCoordinator.skipToNextInternal()
    fun skipToPrevious(forceSkip: Boolean = false) = transportCoordinator.skipToPrevious(forceSkip)
    internal fun skipToPreviousInternal() = transportCoordinator.skipToPreviousInternal()
    fun skipToNextCategory(): DownloadedTrack? = transportCoordinator.skipToNextCategory()
    fun skipToPreviousCategory(): DownloadedTrack? = transportCoordinator.skipToPreviousCategory()
    fun pause() = transportCoordinator.pause()
    fun fadeOutAndPause(durationMs: Long = 5000L, onFinished: () -> Unit = {}) =
        transportCoordinator.fadeOutAndPause(durationMs, onFinished)
    fun togglePlayPause() = transportCoordinator.togglePlayPause()
    fun stopPlayback() = transportCoordinator.stopPlayback()
    fun play() = transportCoordinator.play()
    fun ensureServiceStarted() = transportCoordinator.ensureServiceStarted()

    @Volatile var isUserSeeking: Boolean = false
    @Volatile var lastSeekCommitTimeMs: Long = 0L
    @Volatile var lastSeekTargetPositionMs: Long = 0L

    fun seekTo(positionSeconds: Float, isScrubbing: Boolean = false) =
        transportCoordinator.seekTo(positionSeconds, isScrubbing)

    fun setPlaybackSpeed(speed: Float) = setPlaybackParameters(speed = speed, pitch = currentPlaybackPitch)

    fun setPlaybackParameters(speed: Float = currentPlaybackSpeed, pitch: Float = currentPlaybackPitch) =
        transportCoordinator.setPlaybackParameters(speed, pitch)

    fun getPlaybackSpeed(): Float = currentPlaybackSpeed

    fun getPlaybackPitch(): Float = currentPlaybackPitch

    internal fun startProgressTracker(trackId: Long, requestId: Long, fallbackDurationSec: Int) {
        progressTracker.start(trackId, requestId, fallbackDurationSec)
    }

    internal fun setupPrimaryEnhancer(sessionId: Int, forceReattach: Boolean = false) =
        configHelper.setupPrimaryEnhancer(sessionId, forceReattach)

    fun insertTrackAtIndex(track: DownloadedTrack, index: Int): Boolean =
        queueOperationsHelper.insertTrackAtIndex(track, index)

    fun removeTrackAtIndex(index: Int): DownloadedTrack? =
        queueOperationsHelper.removeTrackAtIndex(index)

    fun moveTrackInQueue(fromIndex: Int, toIndex: Int): Boolean =
        queueOperationsHelper.moveTrackInQueue(fromIndex, toIndex)

    fun swapQueueTracks(index1: Int, index2: Int): Boolean =
        queueOperationsHelper.swapQueueTracks(index1, index2)

    fun clearQueueAfterIndex(index: Int): List<DownloadedTrack> =
        queueOperationsHelper.clearQueueAfterIndex(index)

    fun clearQueueAfterCurrentTrack(): List<DownloadedTrack> =
        queueOperationsHelper.clearQueueAfterCurrentTrack()

    fun getSmartShuffleMode(): ShuffleMode = synchronized(playerLock) { shuffleManager.getSmartShuffleMode() }

    fun setShuffleMode(mode: ShuffleMode) = queueOperationsHelper.setShuffleMode(mode)

    fun getPlaybackHistory(): List<PlaybackHistory> = synchronized(playerLock) { shuffleManager.getFullPlaybackHistory() }

    fun getRecentlyPlayedTracks(): List<Long> = synchronized(playerLock) { shuffleManager.getRecentlyPlayedTracks() }

    fun clearCallbacks() {
        synchronized(playerLock) {
            onProgressCallback = null
            onCompletionCallback = null
            onLoadingStateCallback = null
            onQueueChangedCallback = null
            onErrorCallback = null
            onErrorMessageCallback = null
            onTrackTransitionedCallback = null
            onTrackFormatUpdatedCallback = null
            nextRecommendedTrackProvider = null
            onlineChartTracksProvider = null
            onEarlySkipCallback = null
            onPlaybackPreferencesChangedCallback = null
        }
    }

    fun release() {
        com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.setActivePlaybackUri(null)
        performRelease()
    }

    /**
     * Coordinates queue prefetch shutdown before attempting a safe [SimpleCache] reset.
     * Refuses to release or erase the cache if live playback or any open [CacheDataSource] is active,
     * so cache cleanup can never interrupt the current playing track.
     */
    suspend fun resetMediaCacheSafely(recreateAfterReset: Boolean = true): ObsidianCacheDataSourceFactory.CacheResetResult {
        if (isPlayingState || ObsidianCacheDataSourceFactory.hasActivePlaybackConsumers()) {
            return ObsidianCacheDataSourceFactory.CacheResetResult(
                performed = false,
                freedBytes = 0L,
                recreated = false,
                skippedReason = "Active playback is currently using SimpleCache"
            )
        }
        return ObsidianCacheDataSourceFactory.resetSharedCacheSafely(
            context = context,
            cancelPrefetch = { queuePrefetchManager.cancelPendingPrefetches(keepTrackId = null) },
            recreateAfterReset = recreateAfterReset
        )
    }

    fun getProtectedPaths(): Set<String> = configHelper.getProtectedPaths()

    companion object {
        internal const val TAG = "AudioPlayerManager"

        fun getSimpleCache(context: Context): SimpleCache? =
            ObsidianCacheDataSourceFactory.getOrCreateSimpleCache(context)

        fun releaseSimpleCache() =
            ObsidianCacheDataSourceFactory.releaseSharedCacheIfIdle()
    }
}

