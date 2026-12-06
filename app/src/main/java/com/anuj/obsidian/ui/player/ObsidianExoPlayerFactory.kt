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
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
internal object ObsidianExoPlayerFactory {

    fun buildMediaSourceFactory(context: Context): DefaultMediaSourceFactory {
        val dataSourceFactory = ObsidianCacheDataSourceFactory(
            context = context,
            simpleCache = AudioPlayerManager.getSimpleCache(context),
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
    }
}

internal class PlaybackErrorRecoveryHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerLock: Any,
    private val activePlaybackRequestId: AtomicLong,
    private val resolvedStreamUrls: ConcurrentHashMap<String, String>,
    private val getStreamCacheKey: (DownloadedTrack) -> String,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val setCurrentPlayingTrack: (DownloadedTrack) -> Unit,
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

    fun handlePlayerError(error: PlaybackException) {
        Log.e(TAG, "Player Error: ${error.errorCodeName} (Code: ${error.errorCode})", error)
        ObsidianCrashLogger.logPlaybackError(error)
        HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.ERROR)
        AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.ERROR)

        val errTrack = currentPlayingTrackProvider()
        if (errTrack != null && attemptedAlacFallbackTrackId != errTrack.id &&
            PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, errTrack)
        ) {
            attemptedAlacFallbackTrackId = errTrack.id
            val errorRequestId = activePlaybackRequestId.get()
            Log.w(
                TAG,
                "Playback error on potential ALAC/M4A track ${errTrack.id}. Attempting ALAC to WAV software fallback decode..."
            )
            scope.safeLaunch("AudioPlayerManagerAlacFallback", Dispatchers.IO) {
                val wav = AlacAudioDecoder.decodeAlacToWav(context, errTrack.localFilePath)
                if (activePlaybackRequestId.get() != errorRequestId) {
                    if (wav != null && wav.exists()) {
                        wav.delete()
                    }
                    return@safeLaunch
                }
                if (wav != null && wav.exists() && wav.length() > 44) {
                    withContext(Dispatchers.Main) {
                        if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                        val item = buildMediaItem(errTrack, Uri.fromFile(wav))
                        withPlayer {
                            setMediaItem(item)
                            prepare()
                            play()
                        }
                    }
                } else {
                    if (wav != null && wav.exists()) {
                        wav.delete()
                    }
                    withContext(Dispatchers.Main) {
                        if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                        Log.e(
                            TAG,
                            "ALAC fallback WAV conversion failed or invalid for track ${errTrack.id}. Proceeding to standard error handling."
                        )
                        onError()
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
                val errorRequestId = activePlaybackRequestId.get()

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
                                // Prefer atomic replace + prepare over stop()+clearMediaItems() to preserve AudioTrack & minimize stutter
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

        val failingUrl = errTrack?.localFilePath?.ifBlank {
            resolvedStreamUrls[getStreamCacheKey(errTrack)] ?: resolvedStreamUrls["id_${errTrack.id}"] ?: ""
        }.orEmpty()
        if (errTrack != null &&
            PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(error) &&
            (failingUrl.startsWith("http", ignoreCase = true) || errTrack.localFilePath.isBlank())
        ) {
            var currentPos = 0L
            withPlayer { currentPos = currentPosition }
            Log.w(
                TAG,
                "Recoverable stream error for track ${errTrack.id} at pos $currentPos ms (url=$failingUrl). Checking alternate bitrate candidates before buffer recovery..."
            )
            val errorRequestId = activePlaybackRequestId.get()
            scope.safeLaunch("AudioPlayerManagerStreamRecovery", Dispatchers.IO) {
                // 1. Try fast bitrate fallback URLs (e.g. _160.mp4 / _96.mp4 when _320.mp4 returns HTTP 404)
                val fallbackCandidates = JioSaavnProvider
                    .getFallbackCandidateUrls(failingUrl)
                    .filter { it != failingUrl && MusicApiService.isSafeFullLengthUrl(it) }
                for (altUrl in fallbackCandidates) {
                    val reachable = runCatching {
                        val req = Request.Builder()
                            .url(altUrl)
                            .header("Range", "bytes=0-1023")
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .build()
                        MusicApiService.apiClient.newCall(req).execute().use { resp ->
                            resp.isSuccessful || resp.code == 206
                        }
                    }.getOrDefault(false)
                    if (reachable) {
                        if (activePlaybackRequestId.get() != errorRequestId) return@safeLaunch
                        Log.i(TAG, "Switching '${errTrack.title}' to verified alternate bitrate stream: $altUrl")
                        val cacheKey = getStreamCacheKey(errTrack)
                        resolvedStreamUrls[cacheKey] = altUrl
                        if (errTrack.id != 0L) {
                            resolvedStreamUrls["id_${errTrack.id}"] = altUrl
                        }
                        val updatedTrack = errTrack.copy(localFilePath = altUrl)
                        withContext(Dispatchers.Main) {
                            if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                            setCurrentPlayingTrack(updatedTrack)
                            val item = buildMediaItem(updatedTrack, Uri.parse(altUrl))
                            withPlayer {
                                setMediaItem(item)
                                prepare()
                                val clampedSeek = clampSeekTargetMs(currentPos, this.duration, updatedTrack.durationSeconds)
                                if (clampedSeek > 0L) {
                                    seekTo(clampedSeek)
                                }
                                play()
                            }
                            emitAuthoritativeState()
                        }
                        return@safeLaunch
                    }
                }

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
                    Log.w(TAG, "Stream recovery failed for '${errTrack.title}': ${e.message}")
                    null
                }
                if (activePlaybackRequestId.get() == errorRequestId && resultFile != null && resultFile.exists() && resultFile.length() > 0) {
                    val cacheKey = getStreamCacheKey(errTrack)
                    resolvedStreamUrls[cacheKey] = resultFile.absolutePath
                    if (errTrack.id != 0L) {
                        resolvedStreamUrls["id_${errTrack.id}"] = resultFile.absolutePath
                    }
                    withContext(Dispatchers.Main) {
                        if (activePlaybackRequestId.get() != errorRequestId) return@withContext
                        val item = buildMediaItem(errTrack, Uri.fromFile(resultFile))
                        withPlayer {
                            setMediaItem(item)
                            prepare()
                            val clampedSeek = clampSeekTargetMs(currentPos, this.duration, errTrack.durationSeconds)
                            if (clampedSeek > 0L) {
                                seekTo(clampedSeek)
                            }
                            play()
                        }
                    }
                } else if (activePlaybackRequestId.get() == errorRequestId) {
                    val cacheKey = getStreamCacheKey(errTrack)
                    resolvedStreamUrls.remove(cacheKey)
                    if (errTrack.id != 0L) {
                        resolvedStreamUrls.remove("id_${errTrack.id}")
                    }
                    withContext(Dispatchers.Main) {
                        onError()
                        consecutiveFailures++
                        if (consecutiveFailures <= PlayerErrorRecoveryCoordinator.MAX_CONSECUTIVE_TRACK_FAILURES &&
                            activePlaybackRequestId.get() == errorRequestId
                        ) {
                            delay(350)
                            if (activePlaybackRequestId.get() == errorRequestId) {
                                skipToNextInternal()
                            }
                        } else {
                            consecutiveFailures = 0
                            pausePlayer()
                        }
                    }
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

            val errorRequestId = activePlaybackRequestId.get()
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
            networkRetryCount = 0
            cancelBufferingWatchdog()
            synchronized(playerLock) {
                stopPlayingFlagsForUnrecoverableError()
            }
            emitAuthoritativeState()
            val friendlyMessage = PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(error)
            onLoadingStateChanged(PlaybackLoadingType.NONE)
            onErrorMessage(friendlyMessage)
            onError()

            val errorReqId = activePlaybackRequestId.get()
            scope.safeLaunch("UnrecoverableErrorAutoSkip", Dispatchers.Main) {
                consecutiveFailures++
                if (consecutiveFailures <= PlayerErrorRecoveryCoordinator.MAX_CONSECUTIVE_TRACK_FAILURES) {
                    delay(500)
                    if (activePlaybackRequestId.get() == errorReqId) {
                        skipToNextInternal()
                    }
                } else {
                    Log.e(TAG, "Consecutive failures limit reached, pausing.")
                    consecutiveFailures = 0
                    pausePlayer()
                }
            }
        }
    }

    private companion object {
        const val TAG = "AudioPlayerManager"
    }
}
