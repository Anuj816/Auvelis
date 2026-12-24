package com.anuj.obsidian.audio.dj

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

enum class CrossfaderCurve(val label: String) {
    CONSTANT_POWER("CONST PWR"),
    LINEAR("LINEAR"),
    FAST_CUT("FAST CUT")
}

@Immutable
data class HotCuePoint(
    val id: Int,
    val positionMs: Long = 0L,
    val label: String = "CUE $id",
    val isActive: Boolean = false
)

@Immutable
data class DjDeckState(
    val deckId: String,
    val track: DownloadedTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bpm: Float = 120.0f,
    val pitchPercent: Float = 0.0f,
    val pitchRangePercent: Float = 8.0f,
    val keyLockEnabled: Boolean = false,
    val effectiveSpeed: Float = 1.0f,
    val isLoopActive: Boolean = false,
    val loopBeats: Float = 4.0f,
    val loopStartMs: Long = 0L,
    val loopEndMs: Long = 0L,
    val lowKill: Boolean = false,
    val midKill: Boolean = false,
    val highKill: Boolean = false,
    val lowGain: Float = 1.0f,
    val midGain: Float = 1.0f,
    val highGain: Float = 1.0f,
    val trimGain: Float = 1.0f,
    val volume: Float = 1.0f,
    val vuLevel: Float = 0.0f,
    val hotCues: List<HotCuePoint> = listOf(
        HotCuePoint(1), HotCuePoint(2), HotCuePoint(3), HotCuePoint(4)
    )
)

@Immutable
data class DjMixerState(
    val crossfaderPosition: Float = 0.5f,
    val crossfaderCurve: CrossfaderCurve = CrossfaderCurve.CONSTANT_POWER,
    val masterVolume: Float = 1.0f,
    val isSyncActive: Boolean = false,
    val deckA: DjDeckState = DjDeckState("DECK_A"),
    val deckB: DjDeckState = DjDeckState("DECK_B")
)

@Immutable
data class DjLiveTelemetry(
    val deckAVu: Float = 0f,
    val deckAPosMs: Long = 0L,
    val deckBVu: Float = 0f,
    val deckBPosMs: Long = 0L
)

@OptIn(UnstableApi::class)
object ObsidianDjDeckEngine {
    private const val TAG = "ObsidianDjDeckEngine"

    const val DJ_MIN_BUFFER_MS = 350
    const val DJ_MAX_BUFFER_MS = 2500
    const val DJ_BUFFER_FOR_PLAYBACK_MS = 120
    const val DJ_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 250

    private val _mixerState = MutableStateFlow(DjMixerState())
    val mixerState: StateFlow<DjMixerState> = _mixerState.asStateFlow()

    private val _liveTelemetry = MutableStateFlow(DjLiveTelemetry())
    val liveTelemetry: StateFlow<DjLiveTelemetry> = _liveTelemetry.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val engineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianDjDeckEngine")
    )

    val eqProcessorA = DjThreeBandEqProcessor()
    val eqProcessorB = DjThreeBandEqProcessor()

    private var deckAPlayer: ExoPlayer? = null
    private var deckBPlayer: ExoPlayer? = null
    private var deckALoadJob: Job? = null
    private var deckBLoadJob: Job? = null
    private var deckAResolvedUri: Uri? = null
    private var deckBResolvedUri: Uri? = null
    private var loopMonitorJob: Job? = null
    private var djAudioFocusRequest: android.media.AudioFocusRequest? = null
    @Volatile private var hasDjAudioFocus: Boolean = false

    private val djAudioFocusListener = android.media.AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            android.media.AudioManager.AUDIOFOCUS_LOSS,
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "DJ audio focus lost ($focusChange): pausing all DJ decks")
                pauseAllDecks()
            }
        }
    }

    private fun requestDjAudioFocus(): Boolean {
        if (!ObsidianApplication.isInitialized) return true
        val am = ObsidianApplication.instance.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            ?: return true
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val req = djAudioFocusRequest ?: android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(djAudioFocusListener, mainHandler)
                    .build()
                    .also { djAudioFocusRequest = it }
                val res = am.requestAudioFocus(req)
                hasDjAudioFocus = (res == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                hasDjAudioFocus
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus(
                    djAudioFocusListener,
                    android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.AUDIOFOCUS_GAIN
                )
                hasDjAudioFocus = (res == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                hasDjAudioFocus
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed requesting DJ audio focus: ${e.message}")
            true
        }
    }

    private fun abandonDjAudioFocusIfIdle() {
        val anyPlaying = _mixerState.value.deckA.isPlaying || _mixerState.value.deckB.isPlaying
        if (anyPlaying || !hasDjAudioFocus || !ObsidianApplication.isInitialized) return
        val am = ObsidianApplication.instance.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                djAudioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(djAudioFocusListener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed abandoning DJ audio focus: ${e.message}")
        } finally {
            hasDjAudioFocus = false
        }
    }

    fun createLowLatencyLoadControl(): DefaultLoadControl {
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DJ_MIN_BUFFER_MS,
                DJ_MAX_BUFFER_MS,
                DJ_BUFFER_FOR_PLAYBACK_MS,
                DJ_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }

    private fun buildDeckExoPlayer(context: Context, deckId: String): ExoPlayer {
        val appCtx = context.applicationContext
        val loadControl = createLowLatencyLoadControl()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(20000)
            .setReadTimeoutMs(30000)
            .setAllowCrossProtocolRedirects(true)
            .setKeepPostFor302Redirects(true)
            .setUserAgent("AuvelisAudio/2.6.1 (Android; DJ Studio)")

        val dataSourceFactory = DefaultDataSource.Factory(appCtx, httpDataSourceFactory)
        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
        val mediaSourceFactory = DefaultMediaSourceFactory(appCtx, extractorsFactory)
            .setDataSourceFactory(dataSourceFactory)

        val processor = if (deckId == "DECK_A") eqProcessorA else eqProcessorB
        val renderersFactory = object : DefaultRenderersFactory(appCtx) {
            @Suppress("DEPRECATION")
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(false)
                    .setAudioProcessors(arrayOf(processor))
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
                out: ArrayList<Renderer>
            ) {
                // Audio-only DJ deck pipeline
            }
        }

        return ExoPlayer.Builder(appCtx, renderersFactory)
            .setLooper(Looper.getMainLooper())
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            .setAudioAttributes(audioAttributes, false)
            .build()
            .apply {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    val preferredUsb = com.anuj.obsidian.audio.usb.UsbDacOutputManager.getPreferredUsbAudioDevice()
                    if (preferredUsb != null) {
                        runCatching { setPreferredAudioDevice(preferredUsb) }
                    }
                }
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                updateDeckState(deckId) { it.copy(isBuffering = true) }
                            }
                            Player.STATE_READY -> {
                                val resolvedDuration = if (duration > 0L && duration != C.TIME_UNSET) duration else null
                                updateDeckState(deckId) {
                                    it.copy(
                                        isBuffering = false,
                                        errorMessage = null,
                                        durationMs = resolvedDuration ?: it.durationMs
                                    )
                                }
                            }
                            Player.STATE_ENDED -> {
                                val cur = _mixerState.value
                                val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
                                if (deck.isLoopActive) {
                                    seekTo(deck.loopStartMs)
                                    play()
                                } else {
                                    pause()
                                    seekTo(0L)
                                    updateDeckState(deckId) {
                                        it.copy(isPlaying = false, isBuffering = false, currentPositionMs = 0L, vuLevel = 0f)
                                    }
                                    syncDeckTelemetry(deckId, posMs = 0L, vuLevel = 0f)
                                    ensureLoopAndPositionMonitor()
                                }
                            }
                            Player.STATE_IDLE -> {
                                updateDeckState(deckId) { it.copy(isBuffering = false) }
                            }
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateDeckState(deckId) {
                            it.copy(
                                isPlaying = isPlaying,
                                vuLevel = if (isPlaying) it.vuLevel else 0f
                            )
                        }
                        if (!isPlaying) syncDeckTelemetry(deckId, vuLevel = 0f)
                        ensureLoopAndPositionMonitor()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val reason = error.localizedMessage?.take(120) ?: "Playback error (${error.errorCodeName})"
                        Log.w(TAG, "$deckId ExoPlayer error: $reason", error)
                        updateDeckState(deckId) {
                            it.copy(isPlaying = false, isBuffering = false, errorMessage = reason, vuLevel = 0f)
                        }
                        syncDeckTelemetry(deckId, vuLevel = 0f)
                        ensureLoopAndPositionMonitor()
                    }
                })
            }
    }

    private fun getOrCreateDeckPlayer(deckId: String): ExoPlayer? {
        return try {
            val appCtx = ObsidianApplication.instance.applicationContext
            if (deckId == "DECK_A") {
                deckAPlayer ?: buildDeckExoPlayer(appCtx, "DECK_A").also { deckAPlayer = it }
            } else {
                deckBPlayer ?: buildDeckExoPlayer(appCtx, "DECK_B").also { deckBPlayer = it }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to create ExoPlayer for $deckId: ${e.message}")
            updateDeckState(deckId) { it.copy(isBuffering = false, errorMessage = "Audio engine unavailable") }
            null
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private inline fun updateDeckState(deckId: String, crossinline transform: (DjDeckState) -> DjDeckState) {
        _mixerState.update { cur ->
            if (deckId == "DECK_A") {
                cur.copy(deckA = transform(cur.deckA))
            } else {
                cur.copy(deckB = transform(cur.deckB))
            }
        }
    }

    private fun syncDeckTelemetry(deckId: String, posMs: Long? = null, vuLevel: Float? = null) {
        _liveTelemetry.update { prev ->
            if (deckId == "DECK_A") {
                prev.copy(
                    deckAPosMs = posMs ?: prev.deckAPosMs,
                    deckAVu = vuLevel ?: prev.deckAVu
                )
            } else {
                prev.copy(
                    deckBPosMs = posMs ?: prev.deckBPosMs,
                    deckBVu = vuLevel ?: prev.deckBVu
                )
            }
        }
    }

    private fun readDeckPositionSafe(deckId: String, fallbackMs: Long): Long {
        val telemetryPos = if (deckId == "DECK_A") _liveTelemetry.value.deckAPosMs else _liveTelemetry.value.deckBPosMs
        val bestFallback = if (telemetryPos > 0L) telemetryPos else fallbackMs
        if (Looper.myLooper() != Looper.getMainLooper()) return bestFallback
        val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
        return try {
            player?.currentPosition?.takeIf { it >= 0L } ?: bestFallback
        } catch (_: Throwable) {
            bestFallback
        }
    }

    private suspend fun resolveDjUri(track: DownloadedTrack): Uri? = withContext(Dispatchers.IO) {
        // 1. Reuse AudioPlayerManager's full resolver (handles local files, MediaStore DATA/ID, SAF URIs,
        //    ALAC -> WAV decoding, QueuePrefetchCacheManager, active downloads, and online stream resolution).
        try {
            val resolved = ObsidianApplication.playerManager.resolveTrackMediaUri(track)
            if (resolved != null) return@withContext resolved
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is LinkageError) throw e
            Log.w(TAG, "playerManager.resolveTrackMediaUri failed: ${e.message}")
        }

        // 2. Fallback direct path / URI parse if playerManager could not resolve
        val rawPath = track.localFilePath.trim()
        if (rawPath.isBlank()) return@withContext null
        return@withContext when {
            rawPath.startsWith("http://") || rawPath.startsWith("https://") ||
                rawPath.startsWith("content://") || rawPath.startsWith("file://") -> Uri.parse(rawPath)
            rawPath.startsWith("/") -> {
                val f = File(rawPath)
                if (f.exists() && f.length() > 0L) Uri.fromFile(f) else null
            }
            else -> null
        }
    }

    fun loadTrackToDeck(deckId: String, track: DownloadedTrack, autoPlay: Boolean = false) {
        val estimatedBpm = estimateBpm(track)
        val durationMs = (track.durationSeconds * 1000L).coerceAtLeast(1000L)
        val prevDeck = if (deckId == "DECK_A") _mixerState.value.deckA else _mixerState.value.deckB
        val newDeck = DjDeckState(
            deckId = deckId,
            track = track,
            isPlaying = false,
            isBuffering = true,
            errorMessage = null,
            currentPositionMs = 0L,
            durationMs = durationMs,
            bpm = estimatedBpm,
            pitchPercent = 0.0f,
            pitchRangePercent = prevDeck.pitchRangePercent,
            keyLockEnabled = prevDeck.keyLockEnabled,
            effectiveSpeed = 1.0f,
            loopBeats = prevDeck.loopBeats,
            lowGain = prevDeck.lowGain,
            midGain = prevDeck.midGain,
            highGain = prevDeck.highGain,
            trimGain = prevDeck.trimGain,
            volume = prevDeck.volume
        )
        updateDeckState(deckId) { newDeck }
        syncDeckTelemetry(deckId, posMs = 0L, vuLevel = 0f)

        val processor = if (deckId == "DECK_A") eqProcessorA else eqProcessorB
        processor.setKills(false, false, false)
        processor.setBandGains(newDeck.lowGain, newDeck.midGain, newDeck.highGain)
        processor.trimGain = newDeck.trimGain

        if (deckId == "DECK_A") {
            deckALoadJob?.cancel()
            deckAResolvedUri = null
        } else {
            deckBLoadJob?.cancel()
            deckBResolvedUri = null
        }

        val job = engineScope.launch {
            try {
                runCatching {
                    deckAPlayer?.takeIf { deckId == "DECK_A" }?.stop()
                    deckBPlayer?.takeIf { deckId == "DECK_B" }?.stop()
                }

                val uri = resolveDjUri(track)
                if (uri == null) {
                    updateDeckState(deckId) {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            errorMessage = "Audio source unavailable for \"${track.title}\""
                        )
                    }
                    return@launch
                }

                if (deckId == "DECK_A") deckAResolvedUri = uri else deckBResolvedUri = uri

                val player = getOrCreateDeckPlayer(deckId) ?: return@launch
                val uriLower = uri.toString().lowercase()
                val itemBuilder = MediaItem.Builder().setUri(uri)
                when {
                    uriLower.contains(".m3u8") || uriLower.contains("mpegurl") ->
                        itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
                    uriLower.contains(".mpd") || uriLower.contains("dash+xml") ->
                        itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
                }
                runCatching {
                    player.setMediaItem(itemBuilder.build())
                    player.playbackParameters = PlaybackParameters(1.0f, 1.0f)
                    player.playWhenReady = autoPlay
                    player.prepare()
                    applyCrossfaderVolumes()
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Failed to prepare track on $deckId: ${e.message}", e)
                    updateDeckState(deckId) {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            errorMessage = e.localizedMessage ?: "Failed to load track"
                        )
                    }
                }
                if (autoPlay) {
                    try {
                        ObsidianApplication.playerManager.pause()
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed pausing main playerManager before $deckId playback: ${e.message}")
                    }
                    runCatching { com.anuj.obsidian.audio.mastering.NeuralFocusSynthController.stop() }
                    requestDjAudioFocus()
                }
                if ((track.bpm == null || track.bpm !in 40f..220f) &&
                    track.localFilePath.isNotBlank() &&
                    ObsidianApplication.isInitialized
                ) {
                    val analysis = runCatching {
                        com.anuj.obsidian.audio.analysis.AudioAnalysisScanner.analyzeFile(
                            ObsidianApplication.instance,
                            track
                        )
                    }.onFailure { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                    }.getOrNull()
                    val detectedBpm = analysis?.bpm?.takeIf { it.isFinite() && it in 40f..220f }
                    if (detectedBpm != null) {
                        updateDeckState(deckId) { cur ->
                            if (cur.track?.id == track.id && cur.track.localFilePath == track.localFilePath) {
                                cur.copy(bpm = detectedBpm)
                            } else {
                                cur
                            }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to prepare track on $deckId: ${e.message}", e)
                updateDeckState(deckId) {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        errorMessage = e.localizedMessage ?: "Failed to load track"
                    )
                }
            }
        }
        if (deckId == "DECK_A") deckALoadJob = job else deckBLoadJob = job
    }

    fun retryDeckLoad(deckId: String) {
        val deck = if (deckId == "DECK_A") _mixerState.value.deckA else _mixerState.value.deckB
        val track = deck.track ?: return
        loadTrackToDeck(deckId, track, autoPlay = true)
    }

    fun clearDeckError(deckId: String) {
        updateDeckState(deckId) { it.copy(errorMessage = null) }
    }

    fun togglePlayPause(deckId: String) {
        val cur = _mixerState.value
        val targetDeck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val track = targetDeck.track ?: return

        if (targetDeck.errorMessage != null) {
            loadTrackToDeck(deckId, track, autoPlay = true)
            return
        }

        val nextPlaying = !targetDeck.isPlaying
        runOnMain {
            val player = getOrCreateDeckPlayer(deckId)
            if (player != null) {
                if (nextPlaying) {
                    try {
                        ObsidianApplication.playerManager.pause()
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed pausing main playerManager on $deckId resume: ${e.message}")
                    }
                    runCatching { com.anuj.obsidian.audio.mastering.NeuralFocusSynthController.stop() }
                    requestDjAudioFocus()
                    if (player.playbackState == Player.STATE_ENDED) {
                        runCatching { player.seekTo(0L) }
                    } else if (player.playbackState == Player.STATE_IDLE) {
                        val cachedUri = if (deckId == "DECK_A") deckAResolvedUri else deckBResolvedUri
                        if (cachedUri == null) {
                            loadTrackToDeck(deckId, track, autoPlay = true)
                            return@runOnMain
                        }
                        runCatching { player.prepare() }
                    }
                    runCatching {
                        applyCrossfaderVolumes()
                        player.play()
                    }
                    updateDeckState(deckId) { it.copy(isPlaying = true, errorMessage = null) }
                } else {
                    runCatching { player.pause() }
                    updateDeckState(deckId) { it.copy(isPlaying = false, vuLevel = 0f) }
                    syncDeckTelemetry(deckId, vuLevel = 0f)
                    abandonDjAudioFocusIfIdle()
                }
            }
            ensureLoopAndPositionMonitor()
        }
    }

    fun cueDeck(deckId: String) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        if (deck.track == null) return
        val cue1 = deck.hotCues.firstOrNull { it.id == 1 && it.isActive }
        val targetPos = cue1?.positionMs ?: 0L
        runOnMain {
            val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
            runCatching {
                player?.pause()
                player?.seekTo(targetPos)
            }
        }
        updateDeckState(deckId) {
            it.copy(isPlaying = false, currentPositionMs = targetPos, vuLevel = 0f)
        }
        syncDeckTelemetry(deckId, posMs = targetPos, vuLevel = 0f)
        ensureLoopAndPositionMonitor()
    }

    fun seekToFraction(deckId: String, fraction: Float) {
        if (!fraction.isFinite()) return
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        if (deck.durationMs <= 0L) return
        val targetMs = (fraction.coerceIn(0f, 1f) * deck.durationMs).roundToLong().coerceIn(0L, deck.durationMs)
        updateDeckState(deckId) { it.copy(currentPositionMs = targetMs) }
        syncDeckTelemetry(deckId, posMs = targetMs)
        runOnMain {
            val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
            runCatching { player?.seekTo(targetMs) }
        }
    }

    fun scratchDeck(deckId: String, deltaMs: Long) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        if (deck.track == null || deck.durationMs <= 0L) return
        val basePos = readDeckPositionSafe(deckId, deck.currentPositionMs)
        val targetMs = (basePos + deltaMs).coerceIn(0L, deck.durationMs)
        updateDeckState(deckId) { it.copy(currentPositionMs = targetMs) }
        syncDeckTelemetry(deckId, posMs = targetMs)
        runOnMain {
            val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
            runCatching { player?.seekTo(targetMs) }
        }
    }

    fun togglePitchRange(deckId: String) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val newRange = if (deck.pitchRangePercent <= 8.0f) 16.0f else 8.0f
        val reClampedPitch = deck.pitchPercent.coerceIn(-newRange, newRange)
        updateDeckState(deckId) { it.copy(pitchRangePercent = newRange) }
        setPitchPercent(deckId, reClampedPitch)
    }

    fun resetPitch(deckId: String) {
        setPitchPercent(deckId, 0.0f)
        _mixerState.update { it.copy(isSyncActive = false) }
    }

    fun toggleKeyLock(deckId: String) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val nextKeyLock = !deck.keyLockEnabled
        updateDeckState(deckId) { it.copy(keyLockEnabled = nextKeyLock) }
        setPitchPercent(deckId, deck.pitchPercent)
    }

    fun setPitchPercent(deckId: String, pitch: Float) {
        if (!pitch.isFinite()) return
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val rangeLimit = deck.pitchRangePercent.coerceIn(8.0f, 16.0f)
        val clamped = pitch.coerceIn(-rangeLimit, rangeLimit)
        val speed = (1.0f + (clamped / 100.0f)).coerceIn(0.5f, 2.0f)
        val pitchFactor = if (deck.keyLockEnabled) 1.0f else speed

        updateDeckState(deckId) { it.copy(pitchPercent = clamped, effectiveSpeed = speed) }

        runOnMain {
            val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
            runCatching { player?.playbackParameters = PlaybackParameters(speed, pitchFactor) }
        }
    }

    fun setDeckVolume(deckId: String, volume: Float) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0f, 1f)
        updateDeckState(deckId) { it.copy(volume = clamped) }
        runOnMain { applyCrossfaderVolumes() }
    }

    fun setMasterVolume(volume: Float) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0f, 1f)
        _mixerState.update { it.copy(masterVolume = clamped) }
        runOnMain { applyCrossfaderVolumes() }
    }

    fun setDeckTrim(deckId: String, trim: Float) {
        if (!trim.isFinite()) return
        val clamped = trim.coerceIn(0.25f, 1.5f)
        if (deckId == "DECK_A") eqProcessorA.trimGain = clamped else eqProcessorB.trimGain = clamped
        updateDeckState(deckId) { it.copy(trimGain = clamped) }
    }

    fun setCrossfader(pos: Float) {
        if (!pos.isFinite()) return
        val clamped = pos.coerceIn(0.0f, 1.0f)
        _mixerState.update { it.copy(crossfaderPosition = clamped) }
        runOnMain { applyCrossfaderVolumes() }
    }

    fun setCrossfaderCurve(curve: CrossfaderCurve) {
        _mixerState.update { it.copy(crossfaderCurve = curve) }
        runOnMain { applyCrossfaderVolumes() }
    }

    private fun applyCrossfaderVolumes() {
        val state = _mixerState.value
        val xf = if (state.crossfaderPosition.isFinite()) state.crossfaderPosition.coerceIn(0.0f, 1.0f) else 0.5f
        val (curveA, curveB) = when (state.crossfaderCurve) {
            CrossfaderCurve.LINEAR -> (1.0f - xf) to xf
            CrossfaderCurve.CONSTANT_POWER -> {
                val angle = xf * (Math.PI / 2.0)
                cos(angle).toFloat() to sin(angle).toFloat()
            }
            CrossfaderCurve.FAST_CUT -> {
                val a = if (xf <= 0.85f) 1.0f else ((1.0f - xf) / 0.15f).coerceIn(0f, 1f)
                val b = if (xf >= 0.15f) 1.0f else (xf / 0.15f).coerceIn(0f, 1f)
                a to b
            }
        }
        val gainA = curveA * state.masterVolume * state.deckA.volume
        val gainB = curveB * state.masterVolume * state.deckB.volume
        runCatching {
            deckAPlayer?.volume = gainA.coerceIn(0.0f, 1.0f)
            deckBPlayer?.volume = gainB.coerceIn(0.0f, 1.0f)
        }
    }

    fun triggerHotCue(deckId: String, cueId: Int) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val cue = deck.hotCues.find { it.id == cueId } ?: return

        if (cue.isActive) {
            updateDeckState(deckId) { it.copy(currentPositionMs = cue.positionMs) }
            syncDeckTelemetry(deckId, posMs = cue.positionMs)
            runOnMain {
                val player = if (deckId == "DECK_A") deckAPlayer else deckBPlayer
                runCatching { player?.seekTo(cue.positionMs) }
            }
        } else {
            val livePos = readDeckPositionSafe(deckId, deck.currentPositionMs)
            val newCues = deck.hotCues.map {
                if (it.id == cueId) it.copy(positionMs = livePos, isActive = true) else it
            }
            updateDeckState(deckId) { it.copy(currentPositionMs = livePos, hotCues = newCues) }
            syncDeckTelemetry(deckId, posMs = livePos)
        }
    }

    fun clearHotCue(deckId: String, cueId: Int) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val newCues = deck.hotCues.map {
            if (it.id == cueId) it.copy(positionMs = 0L, isActive = false) else it
        }
        updateDeckState(deckId) { it.copy(hotCues = newCues) }
    }

    fun toggleLoop(deckId: String, beats: Float = 4.0f) {
        val safeBeats = if (beats.isFinite() && beats > 0f) beats.coerceIn(0.25f, 32f) else 4.0f
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val rawEffectiveBpm = deck.bpm * deck.effectiveSpeed
        val effectiveBpm = if (rawEffectiveBpm.isFinite()) rawEffectiveBpm.coerceIn(60.0f, 240.0f) else 120.0f
        val msPerBeat = 60000.0f / effectiveBpm
        val loopLengthMs = (msPerBeat * safeBeats).roundToLong().coerceAtLeast(120L)

        if (deck.isLoopActive && safeBeats == deck.loopBeats) {
            updateDeckState(deckId) { it.copy(isLoopActive = false) }
        } else {
            val livePos = if (deck.isLoopActive) deck.loopStartMs else readDeckPositionSafe(deckId, deck.currentPositionMs)
            val beatIndex = (livePos.toFloat() / msPerBeat).roundToLong()
            var quantizedStart = (beatIndex * msPerBeat).roundToLong().coerceAtLeast(0L)
            val end = if (deck.durationMs > 240L) {
                if (quantizedStart + loopLengthMs > deck.durationMs) {
                    quantizedStart = (deck.durationMs - loopLengthMs).coerceAtLeast(0L)
                }
                (quantizedStart + loopLengthMs).coerceAtMost(deck.durationMs)
            } else {
                quantizedStart + loopLengthMs
            }
            updateDeckState(deckId) {
                it.copy(
                    isLoopActive = true,
                    loopBeats = safeBeats,
                    loopStartMs = quantizedStart,
                    loopEndMs = end
                )
            }
        }
    }

    fun toggleEqKill(deckId: String, band: String) {
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val updated = when (band.lowercase()) {
            "low" -> deck.copy(lowKill = !deck.lowKill)
            "mid" -> deck.copy(midKill = !deck.midKill)
            "high" -> deck.copy(highKill = !deck.highKill)
            else -> deck
        }
        val processor = if (deckId == "DECK_A") eqProcessorA else eqProcessorB
        processor.setKills(updated.lowKill, updated.midKill, updated.highKill)
        updateDeckState(deckId) { updated }
    }

    fun setBandGain(deckId: String, band: String, gain: Float) {
        // coerceIn leaves NaN untouched, which would silence the deck permanently.
        val clamped = if (gain.isFinite()) gain.coerceIn(0f, 2f) else 1f
        val cur = _mixerState.value
        val deck = if (deckId == "DECK_A") cur.deckA else cur.deckB
        val updated = when (band.lowercase()) {
            "low" -> deck.copy(lowGain = clamped)
            "mid" -> deck.copy(midGain = clamped)
            "high" -> deck.copy(highGain = clamped)
            else -> deck
        }
        val processor = if (deckId == "DECK_A") eqProcessorA else eqProcessorB
        processor.setBandGains(updated.lowGain, updated.midGain, updated.highGain)
        updateDeckState(deckId) { updated }
    }

    fun resetDeckEq(deckId: String) {
        val processor = if (deckId == "DECK_A") eqProcessorA else eqProcessorB
        processor.setKills(false, false, false)
        processor.setBandGains(1.0f, 1.0f, 1.0f)
        processor.trimGain = 1.0f
        updateDeckState(deckId) {
            it.copy(
                lowKill = false,
                midKill = false,
                highKill = false,
                lowGain = 1.0f,
                midGain = 1.0f,
                highGain = 1.0f,
                trimGain = 1.0f
            )
        }
    }

    fun syncBpm() {
        val cur = _mixerState.value
        val masterBpm = if (cur.deckA.isPlaying) {
            cur.deckA.bpm * cur.deckA.effectiveSpeed
        } else {
            cur.deckB.bpm * cur.deckB.effectiveSpeed
        }
        val targetDeck = if (cur.deckA.isPlaying) "DECK_B" else "DECK_A"

        if (targetDeck == "DECK_A" && cur.deckA.bpm > 0) {
            val pitchDelta = ((masterBpm - cur.deckA.bpm) / cur.deckA.bpm) * 100f
            if (kotlin.math.abs(pitchDelta) > 8.0f && cur.deckA.pitchRangePercent < 16.0f) {
                updateDeckState("DECK_A") { it.copy(pitchRangePercent = 16.0f) }
            }
            setPitchPercent("DECK_A", pitchDelta)
        } else if (cur.deckB.bpm > 0) {
            val pitchDelta = ((masterBpm - cur.deckB.bpm) / cur.deckB.bpm) * 100f
            if (kotlin.math.abs(pitchDelta) > 8.0f && cur.deckB.pitchRangePercent < 16.0f) {
                updateDeckState("DECK_B") { it.copy(pitchRangePercent = 16.0f) }
            }
            setPitchPercent("DECK_B", pitchDelta)
        }
        _mixerState.update { it.copy(isSyncActive = true) }
    }

    fun applyPreferredAudioDevice(device: android.media.AudioDeviceInfo?) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        runOnMain {
            runCatching { deckAPlayer?.setPreferredAudioDevice(device) }
            runCatching { deckBPlayer?.setPreferredAudioDevice(device) }
        }
    }

    fun pauseAllDecks() {
        runOnMain {
            runCatching { deckAPlayer?.pause() }
            runCatching { deckBPlayer?.pause() }
            _mixerState.update { cur ->
                cur.copy(
                    deckA = cur.deckA.copy(isPlaying = false, vuLevel = 0f),
                    deckB = cur.deckB.copy(isPlaying = false, vuLevel = 0f)
                )
            }
            _liveTelemetry.update { it.copy(deckAVu = 0f, deckBVu = 0f) }
            loopMonitorJob?.cancel()
            loopMonitorJob = null
            abandonDjAudioFocusIfIdle()
        }
    }

    fun release() {
        runOnMain {
            deckALoadJob?.cancel()
            deckBLoadJob?.cancel()
            loopMonitorJob?.cancel()
            loopMonitorJob = null
            try { deckAPlayer?.release() } catch (_: Throwable) {}
            try { deckBPlayer?.release() } catch (_: Throwable) {}
            deckAPlayer = null
            deckBPlayer = null
            deckAResolvedUri = null
            deckBResolvedUri = null
            eqProcessorA.reset()
            eqProcessorB.reset()
            _mixerState.value = DjMixerState()
            _liveTelemetry.value = DjLiveTelemetry()
            abandonDjAudioFocusIfIdle()
        }
    }

    private fun ensureLoopAndPositionMonitor() {
        val anyPlaying = _mixerState.value.deckA.isPlaying || _mixerState.value.deckB.isPlaying
        if (!anyPlaying) {
            loopMonitorJob?.cancel()
            loopMonitorJob = null
            return
        }
        if (loopMonitorJob?.isActive == true) return

        loopMonitorJob = engineScope.launch {
            while (isActive) {
                val snap = _mixerState.value
                if (!snap.deckA.isPlaying && !snap.deckB.isPlaying) break

                val prev = _liveTelemetry.value
                var posA = prev.deckAPosMs
                deckAPlayer?.let { player ->
                    if (snap.deckA.isPlaying) {
                        runCatching {
                            if (player.playbackState != Player.STATE_IDLE && player.mediaItemCount > 0) {
                                val pos = player.currentPosition.coerceAtLeast(0L)
                                if (snap.deckA.isLoopActive && snap.deckA.loopEndMs > snap.deckA.loopStartMs && pos >= snap.deckA.loopEndMs) {
                                    player.seekTo(snap.deckA.loopStartMs)
                                    posA = snap.deckA.loopStartMs
                                } else {
                                    posA = pos
                                }
                            }
                        }
                    }
                }

                var posB = prev.deckBPosMs
                deckBPlayer?.let { player ->
                    if (snap.deckB.isPlaying) {
                        runCatching {
                            if (player.playbackState != Player.STATE_IDLE && player.mediaItemCount > 0) {
                                val pos = player.currentPosition.coerceAtLeast(0L)
                                if (snap.deckB.isLoopActive && snap.deckB.loopEndMs > snap.deckB.loopStartMs && pos >= snap.deckB.loopEndMs) {
                                    player.seekTo(snap.deckB.loopStartMs)
                                    posB = snap.deckB.loopStartMs
                                } else {
                                    posB = pos
                                }
                            }
                        }
                    }
                }

                val vuA = if (snap.deckA.isPlaying) eqProcessorA.currentVuLevel else 0f
                val vuB = if (snap.deckB.isPlaying) eqProcessorB.currentVuLevel else 0f

                val vuDeltaA = kotlin.math.abs(vuA - prev.deckAVu)
                val vuDeltaB = kotlin.math.abs(vuB - prev.deckBVu)
                val posDeltaA = kotlin.math.abs(posA - prev.deckAPosMs)
                val posDeltaB = kotlin.math.abs(posB - prev.deckBPosMs)

                if (vuDeltaA > 0.015f || vuDeltaB > 0.015f || posDeltaA >= 120L || posDeltaB >= 120L) {
                    _liveTelemetry.value = DjLiveTelemetry(
                        deckAVu = vuA,
                        deckAPosMs = posA,
                        deckBVu = vuB,
                        deckBPosMs = posB
                    )
                }

                val pollInterval = DevicePerformanceManager.currentBudget.djTelemetryIntervalMs.coerceIn(24L, 100L)
                delay(pollInterval)
            }
        }
    }

    private fun estimateBpm(track: DownloadedTrack): Float {
        return track.bpm?.takeIf { it.isFinite() && it in 40f..220f } ?: 120.0f
    }
}
