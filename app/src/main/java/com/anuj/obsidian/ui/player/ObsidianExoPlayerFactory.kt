package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.providers.JioSaavnProvider
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.util.safeLaunch
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
internal object ObsidianExoPlayerFactory {

    fun buildMediaSourceFactory(context: Context): DefaultMediaSourceFactory {
        // Resolve the shared SimpleCache lazily under atomic DATA_SOURCE consumer leases inside
        // ObsidianCacheDataSourceFactory rather than acquiring an unleased SimpleCache here.
        val dataSourceFactory = ObsidianCacheDataSourceFactory(
            context = context,
            simpleCache = null,
            cachePriority = C.PRIORITY_PLAYBACK
        )

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)

        return DefaultMediaSourceFactory(context, extractorsFactory)
            .setDataSourceFactory(dataSourceFactory)
    }

    fun buildGlitchFreePlayer(
        context: Context,
        dualDeckEngine: ObsidianDualDeckEngine,
        musicAudioAttributes: AudioAttributes,
        headsetFadeOutOnDisconnect: Boolean,
        skipSilenceEnabled: Boolean,
        isVolumeNormalizationEnabled: Boolean,
        playbackSpeed: Float,
        playbackPitch: Float,
        playerListener: Player.Listener,
        analyticsListener: AnalyticsListener,
        onInitialStateReady: (playWhenReady: Boolean, playbackState: Int, initialOffloadEligible: Boolean) -> Unit
    ): ExoPlayer {
        val observedUnderruns = AudioLatencyDiagnosticEngine.getObservedUnderrunCount()
        val bufferConfig = AudioBufferConfigEvaluator.evaluate(context, observedUnderruns)
        val loadControl = if (dualDeckEngine.isActive) {
            dualDeckEngine.buildLowLatencyLoadControl()
        } else {
            DefaultLoadControl.Builder()
                .setAllocator(DefaultAllocator(true, bufferConfig.allocatorChunkSize))
                .setBufferDurationsMs(
                    bufferConfig.minBufferMs,
                    bufferConfig.maxBufferMs,
                    bufferConfig.bufferForPlaybackMs,
                    bufferConfig.bufferForPlaybackAfterRebufferMs
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(bufferConfig.backBufferDurationMs, true)
                .build()
        }

        val primaryPcmProcessor = ObsidianDspEngine.createPcmAudioProcessor()
        val renderersFactory = object : DefaultRenderersFactory(context) {
            @Suppress("DEPRECATION")
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink? {
                val bufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(maxOf(bufferConfig.minPcmBufferDurationUs, 400_000))
                    .setMaxPcmBufferDurationUs(maxOf(bufferConfig.maxPcmBufferDurationUs, 800_000))
                    .setPcmBufferMultiplicationFactor(maxOf(bufferConfig.pcmBufferMultiplicationFactor, 4))
                    .setOffloadBufferDurationUs(50_000_000)
                    .build()
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(false)
                    .setAudioTrackBufferSizeProvider(bufferSizeProvider)
                    .setAudioProcessors(arrayOf(primaryPcmProcessor))
                    .build()
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // Audio-only player: omit video hardware renderers to prevent Codec2 HAL component interface resource query errors
            }
        }
            .setEnableDecoderFallback(true)
            .setEnableAudioFloatOutput(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        // Acquire PLAYER lease atomically BEFORE initializing SimpleCache or building ExoPlayer so a
        // concurrent cache reset can never observe an idle cache during player construction.
        val playerLease = ObsidianCacheDataSourceFactory.acquireConsumerLease(
            ObsidianCacheDataSourceFactory.CacheConsumerKind.PLAYER
        )
        var builtPlayer: ExoPlayer? = null
        try {
            AudioPlayerManager.getSimpleCache(context)
            val mediaSourceFactory = buildMediaSourceFactory(context)

            val player = ExoPlayer.Builder(context, renderersFactory)
                .setLooper(android.os.Looper.getMainLooper())
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setPriorityTaskManager(ObsidianCacheDataSourceFactory.priorityTaskManager)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setAudioAttributes(musicAudioAttributes, true)
                .setHandleAudioBecomingNoisy(!headsetFadeOutOnDisconnect)
                .setSeekParameters(SeekParameters.CLOSEST_SYNC)
                .setSeekBackIncrementMs(10_000L)
                .setSeekForwardIncrementMs(10_000L)
                .setMaxSeekToPreviousPositionMs(3_000L)
                .build()
            builtPlayer = player

            ObsidianCacheDataSourceFactory.bindPlayerLease(player, playerLease)
            dualDeckEngine.registerDeckProcessor(player, primaryPcmProcessor)
            com.anuj.obsidian.audio.gapless.GaplessPlaybackCoordinator.configurePlayerForGapless(player)
            player.addListener(playerListener)
            player.addAnalyticsListener(analyticsListener)

            // Configure initial offload policy BEFORE any MediaItem prepares to avoid mid-song AudioTrack resets.
            // Always use ultra-stable PCM AudioTrack when Dual-Deck engine is active.
            val initialOffloadEligible = !dualDeckEngine.isActive && AudioOffloadController.evaluateCurrentEligibility(
                isVolumeNormalizationEnabled = isVolumeNormalizationEnabled,
                playbackSpeed = playbackSpeed,
                playbackPitch = playbackPitch
            )
            val initialOffloadPrefs = AudioOffloadController.buildOffloadPreferences(initialOffloadEligible)
            onInitialStateReady(player.playWhenReady, player.playbackState, initialOffloadEligible)
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setAudioOffloadPreferences(initialOffloadPrefs)
                .build()
            player.skipSilenceEnabled = skipSilenceEnabled
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                val preferredUsb = com.anuj.obsidian.audio.usb.UsbDacOutputManager.getPreferredUsbAudioDevice()
                if (preferredUsb != null) {
                    runCatching { player.setPreferredAudioDevice(preferredUsb) }
                }
            }

            return player
        } catch (t: Throwable) {
            builtPlayer?.let { p ->
                runCatching { p.release() }
                ObsidianCacheDataSourceFactory.unregisterActivePlayer(p)
            }
            playerLease.close()
            throw t
        }
    }
}

internal class PlaybackErrorRecoveryHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerLock: Any,
    private val activePlaybackRequestId: AtomicLong,
    private val resolvedStreamUrls: ConcurrentHashMap<String, String>,
    private val getStreamCacheKey: (DownloadedTrack) -> String,
    private val queuePrefetchManager: QueuePrefetchCacheManager,
    private val isOfflineModeProvider: () -> Boolean,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val setCurrentPlayingTrack: (DownloadedTrack) -> Unit,
    private val setCurrentLoadingType: (PlaybackLoadingType) -> Unit,
    private val isReleasedProvider: () -> Boolean,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val buildMediaItem: (DownloadedTrack, Uri) -> androidx.media3.common.MediaItem,
    private val clampSeekTargetMs: (Long, Long, Int) -> Long,
    private val cancelBufferingWatchdog: () -> Unit,
    private val stopPlayingFlagsForUnrecoverableError: () -> Unit,
    private val emitAuthoritativeState: () -> Unit,
    private val skipToNextInternal: () -> Unit,
    private val pausePlayer: () -> Unit,
    private val onLoadingStateChanged: (PlaybackLoadingType) -> Unit,
    private val onErrorMessage: (String) -> Unit,
    private val onError: () -> Unit
) {
    @Volatile var attemptedAlacFallbackTrackId: Long? = null
    @Volatile var audioTrackRecoveryCount: Int = 0
    @Volatile var audioTrackRecoveryTrackId: Long = 0L
    @Volatile var networkRetryCount: Int = 0
    @Volatile var consecutiveFailures: Int = 0

    private val failedSourcesByTrackId = ConcurrentHashMap<Long, MutableSet<String>>()
    private val failedProvidersByTrackId = ConcurrentHashMap<Long, MutableSet<String>>()
    private val sourceRecoveryAttemptsByTrackId = ConcurrentHashMap<Long, Int>()
    private val inFlightRecoveryRequestId = AtomicLong(-1L)
    private val lastTerminalErrorRequestId = AtomicLong(-1L)

    fun resetForTrackSuccess(trackId: Long) {
        networkRetryCount = 0
        consecutiveFailures = 0
        failedSourcesByTrackId.remove(trackId)
        failedProvidersByTrackId.remove(trackId)
        sourceRecoveryAttemptsByTrackId.remove(trackId)
        inFlightRecoveryRequestId.set(-1L)
        if (audioTrackRecoveryTrackId == trackId) {
            audioTrackRecoveryCount = 0
        }
    }

    private fun isTempCacheFilePath(pathOrUri: String): Boolean {
        val raw = pathOrUri.trim()
        if (raw.isBlank()) return false
        return raw.contains("/TempMusic/") ||
            raw.contains("/ytdlp_playback_stage/") ||
            raw.contains("/PrefetchAudioCache/") ||
            raw.contains("/StreamMasterBuffer/") ||
            raw.contains("recovered_stream_")
    }

    private fun toSearchResultItem(track: DownloadedTrack, failingUrl: String): com.anuj.obsidian.data.model.SearchResultItem {
        val ytVid = com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.extractYouTubeVideoId(failingUrl)
            .ifBlank { com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.extractYouTubeVideoId(track.localFilePath) }
        val inferredId = when {
            ytVid.isNotBlank() -> "yt_$ytVid"
            track.providerSource.contains("YouTube", true) -> "yt_${track.id}"
            else -> "trk_${track.id}"
        }
        return com.anuj.obsidian.data.model.SearchResultItem(
            id = inferredId,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationSeconds = track.durationSeconds.coerceAtLeast(0),
            coverUrl = track.albumArtUrl,
            provider = track.providerSource.ifBlank { "Auto" },
            isrc = track.isrc,
            releaseYear = track.releaseDate,
            streamUrl = ""
        )
    }

    private fun updateRecoveryLoadingUi(loadingType: PlaybackLoadingType) {
        synchronized(playerLock) {
            setCurrentLoadingType(loadingType)
        }
        emitAuthoritativeState()
        onLoadingStateChanged(loadingType)
    }

    private fun emitTerminalPlaybackFailure(
        error: PlaybackException,
        errorRequestId: Long,
        explicitMessage: String? = null,
        allowAutoSkip: Boolean = true
    ) {
        // Prevent duplicate error dialogs/toasts or duplicate auto-skips for the same failed playback request.
        if (errorRequestId > 0L && !lastTerminalErrorRequestId.compareAndSet(
                lastTerminalErrorRequestId.get().takeIf { it != errorRequestId } ?: -1L,
                errorRequestId
            )
        ) {
            Log.d(TAG, "Suppressing duplicate terminal playback error callback for requestId=$errorRequestId")
            return
        }
        networkRetryCount = 0
        inFlightRecoveryRequestId.compareAndSet(errorRequestId, -1L)
        cancelBufferingWatchdog()
        synchronized(playerLock) {
            stopPlayingFlagsForUnrecoverableError()
        }
        emitAuthoritativeState()
        val curTrack = currentPlayingTrackProvider()
        Log.e(
            TAG,
            "Terminal playback failure: ${PlayerErrorRecoveryCoordinator.formatDiagnosticSummary(error, curTrack?.id, curTrack?.providerSource)} requestId=$errorRequestId"
        )
        val friendlyMessage = explicitMessage?.takeIf { it.isNotBlank() }
            ?: PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(error)
        onLoadingStateChanged(PlaybackLoadingType.NONE)
        onErrorMessage(friendlyMessage)
        onError()

        if (!allowAutoSkip) {
            consecutiveFailures = 0
            pausePlayer()
            return
        }

        scope.safeLaunch("UnrecoverableErrorAutoSkip", Dispatchers.Main) {
            consecutiveFailures++
            if (consecutiveFailures <= PlayerErrorRecoveryCoordinator.MAX_CONSECUTIVE_TRACK_FAILURES &&
                activePlaybackRequestId.get() == errorRequestId
            ) {
                delay(500)
                if (activePlaybackRequestId.get() == errorRequestId) {
                    skipToNextInternal()
                }
            } else {
                Log.e(TAG, "Consecutive failures limit reached, pausing.")
                consecutiveFailures = 0
                pausePlayer()
            }
        }
    }

    fun handlePlayerError(error: PlaybackException) {
        val errTrack = currentPlayingTrackProvider()
        val errorRequestId = activePlaybackRequestId.get()
        Log.e(
            TAG,
            "Player Error: ${PlayerErrorRecoveryCoordinator.formatDiagnosticSummary(error, errTrack?.id, errTrack?.providerSource)} requestId=$errorRequestId"
        )
        ObsidianCrashLogger.logPlaybackError(error)
        HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.ERROR)
        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.ERROR)

        val cachedOrStream = errTrack?.let {
            resolvedStreamUrls[getStreamCacheKey(it)]
                ?: if (it.id != 0L) resolvedStreamUrls["id_${it.id}"] else null
        }

        if (errTrack != null && attemptedAlacFallbackTrackId != errTrack.id &&
            PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, errTrack, cachedOrStream)
        ) {
            attemptedAlacFallbackTrackId = errTrack.id
            val alacSource = PlayerErrorRecoveryCoordinator.resolveReadableAlacSourcePath(
                context = context,
                track = errTrack,
                preferredPath = errTrack.localFilePath,
                cachedOrStreamUrl = cachedOrStream
            ) ?: errTrack.localFilePath

            val priorFailure = AlacAudioDecoder.getLastFailureDiagnostic(alacSource)
            if (priorFailure != null) {
                Log.e(TAG, "Skipping duplicate ALAC decode retry for track ${errTrack.id}: $priorFailure")
                emitTerminalPlaybackFailure(
                    error = error,
                    errorRequestId = errorRequestId,
                    explicitMessage = "ALAC playback failed: $priorFailure",
                    allowAutoSkip = false
                )
                return
            }

            Log.w(
                TAG,
                "Playback error on ALAC track ${errTrack.id}. Decoding via verified Apple ALAC pipeline..."
            )
            updateRecoveryLoadingUi(PlaybackLoadingType.RECOVERING_STREAM)
            scope.safeLaunch("AudioPlayerManagerAlacFallback", Dispatchers.IO) {
                val result = AlacAudioDecoder.decodeAlacWithDiagnostics(
                    context = context,
                    sourcePath = alacSource,
                    isCancelled = { activePlaybackRequestId.get() != errorRequestId }
                )
                if (activePlaybackRequestId.get() != errorRequestId) {
                    // Never delete a committed shared WAV cache file when a request becomes stale.
                    return@safeLaunch
                }
                when (result) {
                    is com.anuj.obsidian.util.AlacDecodeResult.Success -> {
                        withContext(Dispatchers.Main) {
                            if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                            val item = buildMediaItem(errTrack, Uri.fromFile(result.wavFile))
                            withPlayer {
                                setMediaItem(item)
                                prepare()
                                play()
                            }
                        }
                    }

                    is com.anuj.obsidian.util.AlacDecodeResult.Failure -> {
                        withContext(Dispatchers.Main) {
                            if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                            Log.e(
                                TAG,
                                "ALAC fallback decode failed for track ${errTrack.id}: ${result.reason}"
                            )
                            emitTerminalPlaybackFailure(
                                error = error,
                                errorRequestId = errorRequestId,
                                explicitMessage = "ALAC playback failed: ${result.reason}",
                                allowAutoSkip = false
                            )
                        }
                    }
                }
            }
            return
        }

        if (PlayerErrorRecoveryCoordinator.isAudioTrackWriteFailure(error)) {
            val trackId = errTrack?.id ?: currentPlayingTrackProvider()?.id ?: 0L
            if (audioTrackRecoveryTrackId != trackId) {
                audioTrackRecoveryTrackId = trackId
                audioTrackRecoveryCount = 0
            }
            if (audioTrackRecoveryCount < PlayerErrorRecoveryCoordinator.MAX_AUDIO_TRACK_RECOVERIES) {
                audioTrackRecoveryCount++
                Log.w(
                    TAG,
                    "AudioTrack write failure (-6 DEAD_OBJECT) detected ($audioTrackRecoveryCount/${PlayerErrorRecoveryCoordinator.MAX_AUDIO_TRACK_RECOVERIES}). Resetting AudioTrack and resuming..."
                )
                var currentPos = 0L
                withPlayer { currentPos = currentPosition }
                val curTrack = errTrack ?: currentPlayingTrackProvider()

                scope.safeLaunch("AudioTrackReset", Dispatchers.Main) {
                    synchronized(playerLock) {
                        if (isReleasedProvider() || activePlaybackRequestId.get() != errorRequestId) return@safeLaunch
                    }
                    if (curTrack != null) {
                        val cachedOrRawPath = curTrack.localFilePath.ifBlank {
                            resolvedStreamUrls[getStreamCacheKey(curTrack)] ?: resolvedStreamUrls["id_${curTrack.id}"] ?: ""
                        }
                        if (cachedOrRawPath.isNotBlank()) {
                            withPlayer {
                                val uriToUse = if (cachedOrRawPath.startsWith("http://") ||
                                    cachedOrRawPath.startsWith("https://") ||
                                    cachedOrRawPath.startsWith("content://") ||
                                    cachedOrRawPath.startsWith("file://")
                                ) {
                                    Uri.parse(cachedOrRawPath)
                                } else {
                                    Uri.fromFile(File(cachedOrRawPath))
                                }
                                val item = buildMediaItem(curTrack, uriToUse)
                                val clampedSeek = clampSeekTargetMs(currentPos, this.duration, curTrack.durationSeconds)
                                setMediaItem(item, clampedSeek.coerceAtLeast(0L))
                                prepare()
                                play()
                            }
                        }
                    }
                }
                return
            }
            Log.e(
                TAG,
                "AudioTrack recovery limit reached for track $trackId. Falling through to standard error handling."
            )
        }

        val cacheKey = errTrack?.let { getStreamCacheKey(it) }.orEmpty()
        val cachedResolved = if (errTrack != null) {
            resolvedStreamUrls[cacheKey] ?: if (errTrack.id != 0L) resolvedStreamUrls["id_${errTrack.id}"] else null
        } else null
        val failingUrl = (cachedResolved?.takeIf { it.isNotBlank() } ?: errTrack?.localFilePath).orEmpty()
        val isRecoverableTarget = errTrack != null &&
            (failingUrl.startsWith("http", ignoreCase = true) ||
                errTrack.localFilePath.isBlank() ||
                isTempCacheFilePath(failingUrl))

        val errorCategory = PlayerErrorRecoveryCoordinator.classifyPlaybackError(error)
        val attemptsSoFar = errTrack?.let { sourceRecoveryAttemptsByTrackId[it.id] ?: 0 } ?: 0

        if (errTrack != null &&
            isRecoverableTarget &&
            !isOfflineModeProvider() &&
            PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(error) &&
            attemptsSoFar < PlayerErrorRecoveryCoordinator.MAX_SOURCE_RECOVERIES_PER_TRACK
        ) {
            if (!inFlightRecoveryRequestId.compareAndSet(-1L, errorRequestId)) {
                if (inFlightRecoveryRequestId.get() == errorRequestId) {
                    Log.d(TAG, "Stream recovery already in flight for trackId=${errTrack.id} requestId=$errorRequestId; ignoring duplicate error event")
                    return
                }
                inFlightRecoveryRequestId.set(errorRequestId)
            }
            val recoveryAttempt = attemptsSoFar + 1
            sourceRecoveryAttemptsByTrackId[errTrack.id] = recoveryAttempt

            var currentPos = 0L
            withPlayer { currentPos = currentPosition }
            val safeResumePosMs = if (currentPos >= 1_500L) {
                clampSeekTargetMs(currentPos, -1L, errTrack.durationSeconds)
            } else {
                0L
            }
            Log.w(
                TAG,
                "Recoverable stream error: ${PlayerErrorRecoveryCoordinator.formatDiagnosticSummary(error, errTrack.id, errTrack.providerSource)} " +
                    "attempt=$recoveryAttempt/${PlayerErrorRecoveryCoordinator.MAX_SOURCE_RECOVERIES_PER_TRACK} resumePosMs=$safeResumePosMs decision=re_resolve"
            )
            updateRecoveryLoadingUi(PlaybackLoadingType.RECOVERING_STREAM)

            val failedSet = failedSourcesByTrackId.computeIfAbsent(errTrack.id) {
                java.util.Collections.synchronizedSet(HashSet())
            }
            val failedProvidersSet = failedProvidersByTrackId.computeIfAbsent(errTrack.id) {
                java.util.Collections.synchronizedSet(HashSet())
            }
            if (failingUrl.isNotBlank()) failedSet.add(failingUrl)
            if (!cachedResolved.isNullOrBlank()) failedSet.add(cachedResolved)
            if (errTrack.localFilePath.isNotBlank() &&
                (errTrack.localFilePath.startsWith("http", true) || isTempCacheFilePath(errTrack.localFilePath))
            ) {
                failedSet.add(errTrack.localFilePath)
            }

            scope.safeLaunch("AudioPlayerManagerStreamRecovery", Dispatchers.IO) {
                try {
                    // Report playback failure against active provider without interrupting UX
                    val failedProviderId = com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker
                        .inferProviderId(errTrack.providerSource.ifBlank { failingUrl })
                    com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.recordPlaybackFailure(
                        providerId = failedProviderId,
                        category = errorCategory
                    )
                    // Immediately exclude rate-limited/reload-rejected providers, or any provider that failed again on retry >= 2
                    if (errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_429 ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.CLIENT_RELOAD_REQUIRED ||
                        recoveryAttempt >= 2
                    ) {
                        failedProvidersSet.add(failedProviderId)
                    }

                    // Immediately invalidate failing URL & temporary cached files so dead sources are never reused
                    if (cacheKey.isNotBlank()) resolvedStreamUrls.remove(cacheKey)
                    if (errTrack.id != 0L) resolvedStreamUrls.remove("id_${errTrack.id}")
                    if (failingUrl.isNotBlank()) {
                        com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.invalidateFailedPlaybackSource(
                            context = context,
                            failingUriOrPath = failingUrl
                        )
                    }
                    if (!cachedResolved.isNullOrBlank() && cachedResolved != failingUrl) {
                        com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.invalidateFailedPlaybackSource(
                            context = context,
                            failingUriOrPath = cachedResolved
                        )
                    }
                    queuePrefetchManager.invalidateTrackCache(errTrack)

                    if (errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_429 ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_5XX ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.CONNECTION_TIMEOUT
                    ) {
                        val backoffMs = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
                            .computeBackoffMs(recoveryAttempt, baseDelayMs = 450L, maxDelayMs = 2_000L)
                        delay(backoffMs)
                    }
                    if (activePlaybackRequestId.get() != errorRequestId) return@safeLaunch

                    suspend fun applyRecoveredUriAndPlay(recoveredUriOrUrl: String, updatedProviderLabel: String? = null) {
                        if (activePlaybackRequestId.get() != errorRequestId) return
                        val updatedTrack = errTrack.copy(
                            localFilePath = recoveredUriOrUrl,
                            providerSource = updatedProviderLabel?.ifBlank { errTrack.providerSource } ?: errTrack.providerSource
                        )
                        val targetUri = if (recoveredUriOrUrl.startsWith("http://", true) ||
                            recoveredUriOrUrl.startsWith("https://", true) ||
                            recoveredUriOrUrl.startsWith("content://", true) ||
                            recoveredUriOrUrl.startsWith("file://", true)
                        ) {
                            Uri.parse(recoveredUriOrUrl)
                        } else {
                            Uri.fromFile(File(recoveredUriOrUrl))
                        }
                        withContext(Dispatchers.Main) {
                            val stillCurrent = synchronized(playerLock) {
                                !isReleasedProvider() &&
                                    activePlaybackRequestId.get() == errorRequestId &&
                                    currentPlayingTrackProvider()?.id == errTrack.id
                            }
                            if (!stillCurrent) {
                                Log.d(TAG, "Discarding stale stream recovery callback for trackId=${errTrack.id} requestId=$errorRequestId")
                                return@withContext
                            }
                            if (cacheKey.isNotBlank()) resolvedStreamUrls[cacheKey] = recoveredUriOrUrl
                            if (errTrack.id != 0L) resolvedStreamUrls["id_${errTrack.id}"] = recoveredUriOrUrl
                            setCurrentPlayingTrack(updatedTrack)
                            val item = buildMediaItem(updatedTrack, targetUri)
                            withPlayer {
                                val effectiveResumePos = if (safeResumePosMs > 0L) {
                                    clampSeekTargetMs(safeResumePosMs, this.duration, updatedTrack.durationSeconds)
                                } else {
                                    0L
                                }
                                setMediaItem(item, effectiveResumePos)
                                prepare()
                                play()
                            }
                            emitAuthoritativeState()
                        }
                    }

                    // 1. Try verified alternate bitrate URLs (excluding already-failed and expired URLs)
                    val catalogExcluded = synchronized(failedProvidersSet) {
                        com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.PROVIDER_CATALOG in failedProvidersSet
                    }
                    if (!catalogExcluded && failingUrl.startsWith("http", ignoreCase = true)) {
                        val fallbackCandidates = JioSaavnProvider
                            .getFallbackCandidateUrls(failingUrl)
                            .filter {
                                it !in failedSet &&
                                    com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it)
                            }
                        for (altUrl in fallbackCandidates) {
                            if (activePlaybackRequestId.get() != errorRequestId) return@safeLaunch
                            val probe = com.anuj.obsidian.data.remote.MusicApiStreamResolver.probeStreamUrlReachable(altUrl)
                            if (probe.reachable) {
                                Log.i(TAG, "Recovered trackId=${errTrack.id} via verified alternate bitrate stream (http=${probe.httpCode})")
                                applyRecoveredUriAndPlay(altUrl)
                                return@safeLaunch
                            } else {
                                failedSet.add(altUrl)
                                com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.invalidateStreamUrl(altUrl)
                            }
                        }
                    }

                    // 2. Full candidate/provider re-extraction (excluding all previously failed URLs/files and excluded providers)
                    val excludedSnapshot = synchronized(failedSet) { failedSet.toSet() }
                    val excludedProvidersSnapshot = synchronized(failedProvidersSet) { failedProvidersSet.toSet() }
                    val searchItem = toSearchResultItem(errTrack, failingUrl)
                    val reExtracted = com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.resolveForPlayback(
                        context = context,
                        item = searchItem,
                        excludedUrls = excludedSnapshot,
                        excludedProviders = excludedProvidersSnapshot
                    )
                    if (activePlaybackRequestId.get() != errorRequestId) return@safeLaunch

                    if (reExtracted is com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.PlaybackResolution.Success &&
                        reExtracted.playableUriOrUrl.isNotBlank() &&
                        reExtracted.playableUriOrUrl !in failedSet
                    ) {
                        Log.i(
                            TAG,
                            "Recovered trackId=${errTrack.id} via provider=${reExtracted.providerLabel} " +
                                "(fromCache=${reExtracted.fromCache}, excludedProviders=$excludedProvidersSnapshot)"
                        )
                        applyRecoveredUriAndPlay(reExtracted.playableUriOrUrl, reExtracted.providerLabel)
                        return@safeLaunch
                    }

                    // 3. Only try full-stream recovery buffer if the URL wasn't rejected by HTTP error, rate limit, or invalid HTML/content type
                    val isHttpRejected = errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_403 ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_404 ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_429 ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_5XX ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.CLIENT_RELOAD_REQUIRED ||
                        errorCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL
                    if (failingUrl.startsWith("http", ignoreCase = true) && !isHttpRejected) {
                        runCatching {
                            context.cacheDir.listFiles { f ->
                                f.name.startsWith("recovered_stream_${errTrack.id}_") && f.name.endsWith(".flac")
                            }?.forEach { stale -> runCatching { stale.delete() } }
                        }
                        val recoveredFile = File(
                            context.cacheDir,
                            "recovered_stream_${errTrack.id}_${System.nanoTime()}.flac"
                        )
                        val resultFile = try {
                            FlacStreamBufferManager.streamAndRecoverFullAudio(
                                client = MusicApiService.client,
                                streamUrl = failingUrl,
                                destinationFile = recoveredFile,
                                trackTitle = errTrack.title,
                                trackArtist = errTrack.artist,
                                trackAlbum = errTrack.album,
                                durationSeconds = errTrack.durationSeconds
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "Stream buffer recovery failed for trackId=${errTrack.id}: ${com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.sanitizeDiagnosticMessage(e.message)}")
                            null
                        }
                        if (activePlaybackRequestId.get() != errorRequestId) {
                            if (resultFile != null && resultFile.exists()) runCatching { resultFile.delete() }
                            return@safeLaunch
                        }
                        if (resultFile != null && resultFile.exists() && resultFile.length() > 0L) {
                            applyRecoveredUriAndPlay(resultFile.absolutePath)
                            return@safeLaunch
                        }
                    }

                    if (activePlaybackRequestId.get() == errorRequestId) {
                        withContext(Dispatchers.Main) {
                            val stillCurrent = synchronized(playerLock) {
                                !isReleasedProvider() &&
                                    activePlaybackRequestId.get() == errorRequestId &&
                                    currentPlayingTrackProvider()?.id == errTrack.id
                            }
                            if (stillCurrent) {
                                emitTerminalPlaybackFailure(error, errorRequestId)
                            }
                        }
                    }
                } finally {
                    inFlightRecoveryRequestId.compareAndSet(errorRequestId, -1L)
                }
            }
            return
        }

        if (PlayerErrorRecoveryCoordinator.isTransientNetworkError(error) &&
            networkRetryCount < PlayerErrorRecoveryCoordinator.MAX_NETWORK_RETRIES
        ) {
            networkRetryCount++
            var currentPos = 0L
            withPlayer { currentPos = currentPosition }
            Log.w(
                TAG,
                "Transient network exception detected. Retrying playback ($networkRetryCount/${PlayerErrorRecoveryCoordinator.MAX_NETWORK_RETRIES}) from position $currentPos ms..."
            )
            updateRecoveryLoadingUi(PlaybackLoadingType.RECOVERING_STREAM)

            val errorTrackId = currentPlayingTrackProvider()?.id
            scope.safeLaunch("AudioPlayerManagerRetry", Dispatchers.Main) {
                delay(PlayerErrorRecoveryCoordinator.computeRetryBackoffMs(networkRetryCount))
                synchronized(playerLock) {
                    if (isReleasedProvider()) return@safeLaunch
                    if (activePlaybackRequestId.get() != errorRequestId) return@safeLaunch
                    if (currentPlayingTrackProvider()?.id != errorTrackId) return@safeLaunch
                }
                withPlayer {
                    prepare()
                    val clampedSeek = clampSeekTargetMs(currentPos, this.duration, errTrack?.durationSeconds ?: 0)
                    seekTo(clampedSeek)
                    play()
                }
            }
        } else {
            emitTerminalPlaybackFailure(error, errorRequestId)
        }
    }

    private companion object {
        const val TAG = "AudioPlayerManager"
    }
}
