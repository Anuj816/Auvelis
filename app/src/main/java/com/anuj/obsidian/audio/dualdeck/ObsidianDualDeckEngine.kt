package com.anuj.obsidian.audio.dualdeck

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.anuj.obsidian.audio.replaygain.ReplayGainEngine
import com.anuj.obsidian.audio.replaygain.ReplayGainMode
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

enum class PlaybackEngineCore(val id: String, val displayName: String, val subtitle: String) {
    LEGACY_MEDIA3(
        id = "LEGACY_MEDIA3",
        displayName = "Single-Deck Engine",
        subtitle = "Single-deck adaptive buffer pipeline"
    ),
    OBSIDIAN_ENGINE(
        id = "OBSIDIAN_ENGINE",
        displayName = "Dual-Deck Float32 Studio",
        subtitle = "Dual-deck beat-aligned AutoMix, EBU R128 loudness & low-latency direct path"
    );

    companion object {
        fun fromId(id: String?): PlaybackEngineCore {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OBSIDIAN_ENGINE
        }
    }
}

enum class ObsidianDeckId(val label: String) {
    DECK_A("DECK A"),
    DECK_B("DECK B")
}

@Immutable
data class ObsidianEngineTelemetry(
    val isActive: Boolean = true,
    val engineCore: PlaybackEngineCore = PlaybackEngineCore.OBSIDIAN_ENGINE,
    val activeDeck: ObsidianDeckId = ObsidianDeckId.DECK_A,
    val isAutoMixTransitioning: Boolean = false,
    val autoMixBlendFraction: Float = 0f,
    val autoMixCountdownSec: Float = 0f,
    val cuedNextTrackTitle: String = "",
    val cuedNextTrackId: Long = 0L,
    val detectedBpm: Float = 0f,
    val nextTrackBpm: Float = 0f,
    val appliedReplayGainDb: Float = 0f,
    val beatMatchedTempoRatio: Float = 1.0f,
    val outputPipelineLabel: String = "Auvelis Float32 Direct",
    val isBitPerfectDirect: Boolean = false,
    val isLowLatencyEnabled: Boolean = true,
    val replayGainMode: ReplayGainMode = ReplayGainMode.SMART_AUTO
)

data class ObsidianCuedDeckState(
    val entry: QueueEntry,
    val uri: Uri,
    val analysis: ObsidianTrackAnalysis?,
    val replayGainMultiplier: Float,
    val replayGainDb: Float,
    val isReady: Boolean = false
)

/**
 * Obsidian Dual-Deck Native Kotlin Playback Engine Controller.
 *
 * Designed as a clean, hot-switchable alternative beside the Legacy Media3 path inside AudioPlayerManager:
 * - True overlapping Dual-Deck AutoMix / Beat-Aligned Crossfade (primary + secondary ExoPlayer decks
 *   without audio-focus collisions, equal-power cos/sin curves, phase tempo nudge).
 * - Background PCM analysis via [ObsidianAudioAnalyzer] for onset BPM + LUFS estimation.
 * - EBU R128 / ReplayGain 2.0 integrated volume leveling with anti-clipping peak limiting.
 * - Low-latency Float32 AudioSink & API 34+ Bit-Perfect USB DAC awareness via [UsbDacOutputManager].
 */
@OptIn(UnstableApi::class)
class ObsidianDualDeckEngine(
    private val context: Context
) {
    companion object {
        private const val TAG = "ObsidianDualDeckEngine"

        fun parseReplayGainMode(modeName: String?): ReplayGainMode {
            return ReplayGainMode.entries.firstOrNull {
                it.name.equals(modeName, ignoreCase = true)
            } ?: ReplayGainMode.SMART_AUTO
        }

        /**
         * Constant-power cos/sin crossfade curve so acoustic energy stays balanced during dual-deck overlap.
         * @return Pair(outgoingGain, incomingGain) in [0f, baseVolume]
         */
        fun computeEqualPowerGains(progress: Float, baseVolume: Float = 1.0f): Pair<Float, Float> {
            val safeBase = baseVolume.coerceIn(0.05f, 1.0f)
            return AutoMixFadePlanner.equalPowerGains(progress, safeBase, safeBase)
        }

        /**
         * Snaps the requested AutoMix crossfade duration to an integer bar (4-beat phrase) when BPM is valid,
         * clamping between 2s and 12s and respecting available tail margin.
         */
        fun computeBeatAlignedCrossfadeWindowMs(
            outgoingBpm: Float,
            incomingBpm: Float,
            configuredSec: Float,
            trackDurationMs: Long
        ): Long {
            val baseMs = (configuredSec.coerceIn(1f, 12f) * 1000f).roundToLong()
            if (trackDurationMs in 1L..16_000L) {
                return (trackDurationMs / 4L).coerceIn(1000L, 4000L)
            }
            val refBpm = when {
                outgoingBpm in 68f..176f -> outgoingBpm
                incomingBpm in 68f..176f -> incomingBpm
                else -> return baseMs.coerceIn(1000L, 12000L)
            }
            val barMs = (4.0 * 60_000.0 / refBpm.toDouble()).coerceIn(1000.0, 4000.0)
            val bars = (baseMs.toDouble() / barMs).roundToLong().coerceIn(1L, 6L)
            val snapped = (bars * barMs).roundToLong().coerceIn(1000L, 12000L)
            return if (trackDurationMs > 0L) {
                minOf(snapped, max(1000L, trackDurationMs / 3L))
            } else {
                snapped
            }
        }

        /**
         * Computes gradual beat-match tempo ratio when outgoing & incoming BPMs are within harmonic DJ range (±12%),
         * smoothly relaxing toward 1.0f once mix settles past 65%.
         */
        fun computeBeatMatchedTempoRatio(
            outgoingBpm: Float,
            incomingBpm: Float,
            mixProgress: Float
        ): Float {
            if (outgoingBpm !in 68f..176f || incomingBpm !in 68f..176f) return 1.0f
            val ratio = outgoingBpm / incomingBpm
            if (ratio !in 0.88f..1.12f) return 1.0f
            val blendRelax = ((mixProgress - 0.55f) / 0.45f).coerceIn(0f, 1f)
            return ratio + (1.0f - ratio) * blendRelax
        }

        /**
         * Resolves ReplayGain 2.0 / EBU R128 linear multiplier and equivalent dB adjustment.
         * Uses file ReplayGain/R128 tags via [ReplayGainEngine] first, falling back to Obsidian PCM LUFS telemetry
         * when tags are missing.
         */
        fun computeEffectiveReplayGain(
            context: Context?,
            track: DownloadedTrack?,
            analysis: ObsidianTrackAnalysis?,
            isAlbumContext: Boolean,
            mode: ReplayGainMode,
            targetLufs: Float = -14.0f
        ): Pair<Float, Float> {
            if (track == null || mode == ReplayGainMode.OFF) return 1.0f to 0.0f

            val taggedMultiplier = ReplayGainEngine.calculateVolumeMultiplier(
                context = context,
                track = track,
                isAlbumContext = isAlbumContext,
                mode = mode
            )
            // If file carried explicit ReplayGain/R128 tags, use its exact dB scaling
            if (kotlin.math.abs(taggedMultiplier - 1.0f) > 0.005f) {
                // Clamp first so the reported dB matches the gain actually applied
                val clamped = taggedMultiplier.coerceIn(0.15f, 1.0f)
                val db = (20.0 * kotlin.math.log10(clamped.toDouble())).toFloat()
                return clamped to db
            }

            // Fallback: use Obsidian PCM integrated LUFS if available
            val lufs = analysis?.integratedLufs
            if (lufs == null || !lufs.isFinite() || !analysis.isFromDecodedPcm) {
                return 1.0f to 0.0f
            }
            val desiredGainDb = (targetLufs - lufs).coerceIn(-12.0f, 6.0f)
            var linear = 10.0.pow((desiredGainDb / 20.0).toDouble()).toFloat()
            val peak = analysis.peakLinear
            if (peak > 0.05f) {
                val maxSafe = 0.985f / peak
                if (linear > maxSafe) {
                    linear = maxSafe
                }
            }
            val clampedLinear = linear.coerceIn(0.20f, 1.0f)
            val actualDb = (20.0 * kotlin.math.log10(clampedLinear.toDouble())).toFloat()
            return clampedLinear to actualDb
        }
    }

    @Volatile var engineCore: PlaybackEngineCore = PlaybackEngineCore.OBSIDIAN_ENGINE
        private set
    @Volatile var autoMixEnabled: Boolean = true
        private set
    @Volatile var autoMixDurationSec: Float = 6.0f
        private set
    @Volatile var lowLatencyEnabled: Boolean = true
        private set
    @Volatile var replayGainMode: ReplayGainMode = ReplayGainMode.SMART_AUTO
        private set

    val isActive: Boolean
        get() = engineCore == PlaybackEngineCore.OBSIDIAN_ENGINE

    @Volatile var activeDeck: ObsidianDeckId = ObsidianDeckId.DECK_A
        private set
    @Volatile var secondaryDeckPlayer: ExoPlayer? = null
        private set
    @Volatile var cuedDeckState: ObsidianCuedDeckState? = null
        private set
    @Volatile var currentTrackAnalysis: ObsidianTrackAnalysis? = null
        private set
    @Volatile var currentReplayGainMultiplier: Float = 1.0f
        private set
    @Volatile var currentReplayGainDb: Float = 0.0f
        private set
    @Volatile var isAutoMixInProgress: Boolean = false
        private set
    @Volatile var autoMixStartedAtPosMs: Long = 0L
        private set
    @Volatile var autoMixWindowDurationMs: Long = 6000L
        private set
    @Volatile var cuedRequestTrackId: Long = -1L
        private set

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val _telemetry = MutableStateFlow(ObsidianEngineTelemetry())
    val telemetry: StateFlow<ObsidianEngineTelemetry> = _telemetry.asStateFlow()

    init {
        publishTelemetry()
    }

    fun updateConfiguration(
        core: PlaybackEngineCore = engineCore,
        autoMix: Boolean = autoMixEnabled,
        autoMixSec: Float = autoMixDurationSec,
        lowLatency: Boolean = lowLatencyEnabled,
        rgMode: ReplayGainMode = replayGainMode
    ) {
        engineCore = core
        autoMixEnabled = autoMix
        autoMixDurationSec = autoMixSec.coerceIn(1.0f, 12.0f)
        lowLatencyEnabled = lowLatency
        replayGainMode = rgMode
        publishTelemetry()
    }

    private val deckProcessors = java.util.IdentityHashMap<ExoPlayer, ObsidianPcmDspAudioProcessor>()
    private val attachedSecondaryListeners = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ExoPlayer, Boolean>())
    )

    private fun attachSecondaryErrorListenerIfNeeded(player: ExoPlayer?) {
        if (player == null) return
        if (!attachedSecondaryListeners.add(player)) return
        runOnMain {
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    if (player !== secondaryDeckPlayer) return
                    Log.w(TAG, "Secondary AutoMix deck error (recovering quietly without interrupting primary): ${error.message}")
                    cancelAndResetAutoMix()
                    cuedRequestTrackId = -1L
                    cuedDeckState = null
                }
            })
        }
    }

    fun registerDeckProcessor(player: ExoPlayer, processor: ObsidianPcmDspAudioProcessor) {
        synchronized(deckProcessors) {
            deckProcessors[player] = processor
        }
    }

    fun unregisterDeckProcessor(player: ExoPlayer?) {
        if (player == null) return
        val proc = synchronized(deckProcessors) { deckProcessors.remove(player) }
        attachedSecondaryListeners.remove(player)
        ObsidianDspEngine.unregisterPcmAudioProcessor(proc)
    }

    fun buildLowLatencyLoadControl(): DefaultLoadControl {
        val observedUnderruns = com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine.getObservedUnderrunCount()
        val cfg = com.anuj.obsidian.util.AudioBufferConfigEvaluator.evaluate(context, observedUnderruns)
        return DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, cfg.allocatorChunkSize))
            .setBufferDurationsMs(
                cfg.minBufferMs,
                cfg.maxBufferMs,
                cfg.bufferForPlaybackMs,
                cfg.bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(cfg.backBufferDurationMs, true)
            .build()
    }

    private fun buildSecondaryDeckLoadControl(cfg: com.anuj.obsidian.util.AudioBufferConfig): DefaultLoadControl {
        return DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, cfg.allocatorChunkSize))
            .setBufferDurationsMs(
                cfg.minBufferMs,
                cfg.maxBufferMs,
                cfg.bufferForPlaybackMs,
                cfg.bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(cfg.backBufferDurationMs, true)
            .build()
    }

    /**
     * Builds the secondary AutoMix deck with `handleAudioFocus = false` so both tracks overlap cleanly
     * without triggering Android audio focus ducking/pause against the primary deck.
     */
    fun getOrCreateSecondaryDeck(mediaSourceFactory: MediaSource.Factory): ExoPlayer {
        secondaryDeckPlayer?.let { return it }

        val deckPcmProcessor = ObsidianDspEngine.createPcmAudioProcessor()
        val observedUnderruns = com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine.getObservedUnderrunCount()
        val secondaryCfg = com.anuj.obsidian.util.AudioBufferConfigEvaluator.evaluateForSecondaryDeck(context, observedUnderruns)

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // Audio-only player: skip allocating video/Codec2 renderers
            }

            @Suppress("DEPRECATION")
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val bufferSizeProvider = androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(maxOf(secondaryCfg.minPcmBufferDurationUs, 400_000))
                    .setMaxPcmBufferDurationUs(maxOf(secondaryCfg.maxPcmBufferDurationUs, 800_000))
                    .setPcmBufferMultiplicationFactor(maxOf(secondaryCfg.pcmBufferMultiplicationFactor, 4))
                    .setOffloadBufferDurationUs(50_000_000)
                    .build()
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(false)
                    .setAudioTrackBufferSizeProvider(bufferSizeProvider)
                    .setAudioProcessors(arrayOf(deckPcmProcessor))
                    .build()
            }
        }
            .setEnableDecoderFallback(true)
            .setEnableAudioFloatOutput(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val secondaryLease = com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.acquireConsumerLease(
            com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.CacheConsumerKind.PLAYER
        )
        var builtPlayer: ExoPlayer? = null
        val player = try {
            val created = ExoPlayer.Builder(context, renderersFactory)
                .setLooper(android.os.Looper.getMainLooper())
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(buildSecondaryDeckLoadControl(secondaryCfg))
                .setPriorityTaskManager(com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.priorityTaskManager)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setHandleAudioBecomingNoisy(true)
                .setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                .setSeekBackIncrementMs(10_000L)
                .setSeekForwardIncrementMs(10_000L)
                .setMaxSeekToPreviousPositionMs(3_000L)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    false // Never steal focus from primary deck during dual-deck AutoMix
                )
                .build()
            builtPlayer = created
            com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.bindPlayerLease(created, secondaryLease)
            created
        } catch (t: Throwable) {
            builtPlayer?.let { p ->
                runCatching { p.release() }
                com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.unregisterActivePlayer(p)
            }
            secondaryLease.close()
            throw t
        }

        // Always keep dual-deck secondary deck on clean PCM AudioTrack to prevent OEM offload crackling
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(
                androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                    .build()
            )
            .build()

        player.volume = 0f
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val preferredUsb = com.anuj.obsidian.audio.usb.UsbDacOutputManager.getPreferredUsbAudioDevice()
            if (preferredUsb != null) {
                lastAppliedSecondaryDeviceId = preferredUsb.id
                runCatching { player.setPreferredAudioDevice(preferredUsb) }
            }
        }
        registerDeckProcessor(player, deckPcmProcessor)
        secondaryDeckPlayer = player
        attachSecondaryErrorListenerIfNeeded(player)
        return player
    }

    @Volatile
    private var lastAppliedSecondaryDeviceId: Int? = -1

    fun applyPreferredAudioDevice(device: android.media.AudioDeviceInfo?) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val nextId = device?.id
            if (nextId == lastAppliedSecondaryDeviceId) return
            lastAppliedSecondaryDeviceId = nextId
            runOnMain {
                runCatching { secondaryDeckPlayer?.setPreferredAudioDevice(device) }
            }
        }
    }

    fun swapDecks(outgoingDeckPlayer: ExoPlayer?): ObsidianDeckId {
        activeDeck = if (activeDeck == ObsidianDeckId.DECK_A) ObsidianDeckId.DECK_B else ObsidianDeckId.DECK_A
        secondaryDeckPlayer = outgoingDeckPlayer
        attachSecondaryErrorListenerIfNeeded(outgoingDeckPlayer)
        isAutoMixInProgress = false
        cuedDeckState = null
        cuedRequestTrackId = -1L
        publishTelemetry()
        return activeDeck
    }

    fun updatePrimaryAnalysis(
        track: DownloadedTrack?,
        analysis: ObsidianTrackAnalysis?,
        gainMultiplier: Float,
        gainDb: Float
    ) {
        currentTrackAnalysis = analysis
        currentReplayGainMultiplier = gainMultiplier
        currentReplayGainDb = gainDb
        publishTelemetry()
    }

    fun markCueStarted(trackId: Long) {
        cuedRequestTrackId = trackId
    }

    fun clearCueRequestIfUnready(trackId: Long) {
        if (cuedRequestTrackId == trackId && cuedDeckState?.isReady != true) {
            cuedRequestTrackId = -1L
        }
    }

    fun markCueReady(state: ObsidianCuedDeckState) {
        cuedDeckState = state
        publishTelemetry(
            cuedTitle = state.entry.track.title,
            cuedId = state.entry.track.id,
            nextBpm = state.analysis?.estimatedBpm ?: 0f
        )
    }

    fun beginAutoMixTransition(startPosMs: Long, windowDurationMs: Long) {
        isAutoMixInProgress = true
        autoMixStartedAtPosMs = startPosMs
        autoMixWindowDurationMs = windowDurationMs.coerceAtLeast(1500L)
        publishTelemetry(
            transitioning = true,
            blendFraction = 0f,
            countdownSec = windowDurationMs / 1000f
        )
    }

    fun updateAutoMixProgress(
        blendFraction: Float,
        countdownSec: Float,
        tempoRatio: Float
    ) {
        publishTelemetry(
            transitioning = true,
            blendFraction = blendFraction.coerceIn(0f, 1f),
            countdownSec = countdownSec.coerceAtLeast(0f),
            tempoRatio = tempoRatio
        )
    }

    private fun runOnMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun cancelAndResetAutoMix() {
        isAutoMixInProgress = false
        cuedDeckState = null
        cuedRequestTrackId = -1L
        val targetDeck = secondaryDeckPlayer
        if (targetDeck != null) {
            runOnMain {
                runCatching {
                    targetDeck.pause()
                    targetDeck.stop()
                    targetDeck.clearMediaItems()
                    targetDeck.volume = 0f
                    targetDeck.playbackParameters = PlaybackParameters(1.0f, 1.0f)
                }
            }
        }
        publishTelemetry(
            transitioning = false,
            blendFraction = 0f,
            countdownSec = 0f,
            tempoRatio = 1.0f,
            cuedTitle = "",
            cuedId = 0L,
            nextBpm = 0f
        )
    }

    fun releaseSecondaryDeck() {
        isAutoMixInProgress = false
        cuedDeckState = null
        cuedRequestTrackId = -1L
        val sec = secondaryDeckPlayer
        secondaryDeckPlayer = null
        unregisterDeckProcessor(sec)
        if (sec != null) {
            runOnMain {
                try {
                    // Separate guards: one failing call must not skip release().
                    runCatching { sec.pause() }.onFailure { Log.w(TAG, "Secondary deck pause failed: ${it.message}") }
                    runCatching { sec.stop() }.onFailure { Log.w(TAG, "Secondary deck stop failed: ${it.message}") }
                    runCatching { sec.clearMediaItems() }.onFailure { Log.w(TAG, "Secondary deck clear failed: ${it.message}") }
                    runCatching { sec.volume = 0f }.onFailure { Log.w(TAG, "Secondary deck volume failed: ${it.message}") }
                    runCatching { sec.release() }.onFailure {
                        Log.w(TAG, "Error releasing secondary dual deck: ${it.message}")
                    }
                } finally {
                    com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.unregisterActivePlayer(sec)
                }
            }
        }
        publishTelemetry(
            transitioning = false,
            blendFraction = 0f,
            countdownSec = 0f,
            tempoRatio = 1.0f,
            cuedTitle = "",
            cuedId = 0L,
            nextBpm = 0f
        )
    }

    fun publishTelemetry(
        transitioning: Boolean = isAutoMixInProgress,
        blendFraction: Float = 0f,
        countdownSec: Float = 0f,
        tempoRatio: Float = 1.0f,
        cuedTitle: String = cuedDeckState?.entry?.track?.title.orEmpty(),
        cuedId: Long = cuedDeckState?.entry?.track?.id ?: 0L,
        nextBpm: Float = cuedDeckState?.analysis?.estimatedBpm ?: 0f
    ) {
        val dac = UsbDacOutputManager.dacInfo.value
        val bitPerfectDirect = isActive && (dac.isApi34BitPerfectMixerActive || (dac.isConnected && !ObsidianDspEngine.hasActiveProcessing()))
        val pipelineLabel = if (!isActive) {
            "Auvelis Direct"
        } else {
            val parts = buildList {
                add(if (lowLatencyEnabled) "Auvelis Float32 Direct" else "Auvelis Dual-Deck")
                if (autoMixEnabled) add("AutoMix ${autoMixDurationSec.toInt()}s")
                if (dac.isApi34BitPerfectMixerActive) add("API34 Bit-Perfect")
                else if (dac.isConnected) add("USB Direct")
            }
            parts.joinToString(" • ")
        }

        _telemetry.value = ObsidianEngineTelemetry(
            isActive = isActive,
            engineCore = engineCore,
            activeDeck = activeDeck,
            isAutoMixTransitioning = transitioning,
            autoMixBlendFraction = blendFraction,
            autoMixCountdownSec = countdownSec,
            cuedNextTrackTitle = cuedTitle,
            cuedNextTrackId = cuedId,
            detectedBpm = currentTrackAnalysis?.estimatedBpm ?: 0f,
            nextTrackBpm = nextBpm,
            appliedReplayGainDb = currentReplayGainDb,
            beatMatchedTempoRatio = tempoRatio,
            outputPipelineLabel = pipelineLabel,
            isBitPerfectDirect = bitPerfectDirect,
            isLowLatencyEnabled = lowLatencyEnabled,
            replayGainMode = replayGainMode
        )
    }
}
