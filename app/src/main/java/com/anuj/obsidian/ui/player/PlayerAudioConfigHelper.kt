package com.anuj.obsidian.ui.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.VisualizerFadeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Encapsulates offload preference toggling, gapless/headset/silence/volume-normalization
 * configuration, dual-deck mode switching, A-B loop points, visualizer fade delegation,
 * primary audio session DSP/enhancer attachment, and cache-protected path resolution for
 * [AudioPlayerManager].
 */
@OptIn(UnstableApi::class)
internal class PlayerAudioConfigHelper(
    private val tag: String,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val playerLock: Any,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val dualDeckAutoMixCoordinatorProvider: () -> DualDeckAutoMixCoordinator,
    private val volumeNormalizationController: VolumeNormalizationController,
    private val audioFocusCoordinatorProvider: () -> AudioFocusCoordinator,
    private val exoPlayerProvider: () -> ExoPlayer?,
    private val isReleasedProvider: () -> Boolean,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentQueueEntryProvider: () -> QueueEntry?,
    private val getExplicitQueue: () -> List<DownloadedTrack>,
    private val isShuffleEnabled: () -> Boolean,
    private val currentPlaybackSpeedProvider: () -> Float,
    private val currentPlaybackPitchProvider: () -> Float,
    private val isGaplessEnabledProvider: () -> Boolean,
    private val setGaplessState: (enabled: Boolean, crossfadeSec: Float) -> Unit,
    private val setHeadsetState: (autoresume: Boolean, fadeOut: Boolean, fadeOutDurSec: Float) -> Unit,
    private val setBasePlaybackVolume: (Float) -> Unit,
    private val computeTargetDeckVolume: () -> Float,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val updateNextMediaItemInExoPlayer: () -> Unit,
    private val cancelDualDeckAutoMixIfActive: () -> Unit
) {
    private val fadeController = VisualizerFadeController()

    private val _abLoopStartMsFlow = MutableStateFlow<Long?>(null)
    val abLoopStartMsFlow: StateFlow<Long?> = _abLoopStartMsFlow.asStateFlow()
    private val _abLoopEndMsFlow = MutableStateFlow<Long?>(null)
    val abLoopEndMsFlow: StateFlow<Long?> = _abLoopEndMsFlow.asStateFlow()

    @Volatile var lastAppliedOffloadEnabled: Boolean? = null
    @Volatile var pendingOffloadEligible: Boolean? = null
    @Volatile private var lastEnhancedSessionId: Int = 0
    @Volatile private var lastVolumeNormEnabled: Boolean? = null
    @Volatile var skipSilenceEnabled: Boolean = false
        private set

    fun observeOffload(): Job = AudioOffloadController.observeOffloadEligibility(
        scope = scope,
        isVolumeNormalizationEnabledProvider = { volumeNormalizationController.isEnabled },
        playbackSpeedProvider = currentPlaybackSpeedProvider,
        playbackPitchProvider = currentPlaybackPitchProvider,
        onEligibilityChanged = { eligible -> applyOffloadPreferences(eligible) }
    )

    fun setVisualizerFadeOpacity(opacity: Float) {
        fadeController.setFadeOpacity(opacity)
        Log.d(tag, "Visualizer fade opacity set to: $opacity")
    }

    fun getVisualizerFadeOpacity(): Float = fadeController.getFadeOpacity()

    fun setVisualizerFadeMode(mode: VisualizerFadeController.FadeMode) {
        fadeController.setFadeMode(mode)
        Log.d(tag, "Visualizer fade mode set to: $mode")
    }

    fun getVisualizerFadeController(): VisualizerFadeController = fadeController

    fun updateVisualizerFade(bass: Float, mid: Float, treble: Float) {
        fadeController.updateAudioLevels(bass, mid, treble)
    }

    fun setLoopPointA(posMs: Long) {
        val safeA = posMs.coerceAtLeast(0L)
        _abLoopStartMsFlow.value = safeA
        val currentB = _abLoopEndMsFlow.value
        if (currentB != null && currentB <= safeA + 400L) {
            _abLoopEndMsFlow.value = null
        }
    }

    fun setLoopPointB(posMs: Long) {
        val startA = _abLoopStartMsFlow.value ?: 0L
        val safeB = posMs.coerceAtLeast(0L)
        if (safeB > startA + 400L) {
            if (_abLoopStartMsFlow.value == null) {
                _abLoopStartMsFlow.value = 0L
            }
            _abLoopEndMsFlow.value = safeB
        }
    }

    fun clearAbLoop() {
        _abLoopStartMsFlow.value = null
        _abLoopEndMsFlow.value = null
    }

    fun applyOffloadPreferences(eligible: Boolean? = null) {
        // Compressed hardware offload combined with custom PCM AudioProcessors and Dual-Deck AutoMix
        // causes severe OEM AudioTrack crackling/static bursts on Android 13-16 devices.
        val rawEligible = eligible ?: AudioOffloadController.evaluateCurrentEligibility(
            isVolumeNormalizationEnabled = volumeNormalizationController.isEnabled,
            playbackSpeed = currentPlaybackSpeedProvider(),
            playbackPitch = currentPlaybackPitchProvider()
        )
        val shouldEnable = rawEligible && !dualDeckEngine.isActive && !skipSilenceEnabled
        val offloadPrefs = AudioOffloadController.buildOffloadPreferences(shouldEnable)
        if (exoPlayerProvider() == null) return
        val runnable = Runnable {
            synchronized(playerLock) {
                val target = exoPlayerProvider()
                if (!isReleasedProvider() && target != null) {
                    val alreadyApplied = lastAppliedOffloadEnabled == shouldEnable &&
                        target.trackSelectionParameters.audioOffloadPreferences == offloadPrefs
                    if (alreadyApplied) {
                        pendingOffloadEligible = null
                        return@synchronized
                    }
                    // Defer ANY offload transition while audio is actively playing so AudioTrack never tears down / cracks mid-song
                    if (target.isPlaying && target.playbackState == Player.STATE_READY) {
                        pendingOffloadEligible = shouldEnable
                        return@synchronized
                    }
                    pendingOffloadEligible = null
                    lastAppliedOffloadEnabled = shouldEnable
                    if (target.trackSelectionParameters.audioOffloadPreferences != offloadPrefs) {
                        target.trackSelectionParameters = target.trackSelectionParameters
                            .buildUpon()
                            .setAudioOffloadPreferences(offloadPrefs)
                            .build()
                    }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            mainHandler.post(runnable)
        }
    }

    fun flushPendingOffloadPreferences() {
        val pending = pendingOffloadEligible ?: return
        applyOffloadPreferences(pending)
    }

    fun setGaplessConfig(enabled: Boolean, crossfadeSec: Float) {
        val changed = isGaplessEnabledProvider() != enabled
        setGaplessState(enabled, crossfadeSec)
        if (changed) {
            updateNextMediaItemInExoPlayer()
        }
    }

    fun setHeadsetConfig(autoresume: Boolean, fadeOut: Boolean, fadeOutDur: Float) {
        setHeadsetState(autoresume, fadeOut, fadeOutDur)
        audioFocusCoordinatorProvider().updateHeadsetPolicy(autoresume, fadeOut, fadeOutDur)
        withPlayer {
            setHandleAudioBecomingNoisy(!fadeOut)
        }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        if (skipSilenceEnabled == enabled) return
        skipSilenceEnabled = enabled
        withPlayer {
            this.skipSilenceEnabled = enabled
        }
        applyOffloadPreferences()
    }

    fun setVolumeNormalization(enabled: Boolean) {
        if (lastVolumeNormEnabled == enabled) return
        lastVolumeNormEnabled = enabled
        volumeNormalizationController.setEnabled(
            enabled = enabled,
            currentTrackProvider = currentPlayingTrackProvider,
            explicitQueueProvider = getExplicitQueue,
            isShuffleEnabledProvider = isShuffleEnabled,
            onBaseVolumeUpdated = { newBaseVol ->
                setBasePlaybackVolume(newBaseVol)
                if (!dualDeckEngine.isActive) {
                    withPlayer { volume = newBaseVol }
                }
            }
        )
        applyOffloadPreferences()
    }

    fun getPlaybackEngineMode(): String = dualDeckEngine.engineCore.id

    fun setPlaybackEngineMode(modeName: String) {
        val nextCore = PlaybackEngineCore.fromId(modeName)
        if (dualDeckEngine.engineCore == nextCore) return
        dualDeckEngine.updateConfiguration(core = nextCore)
        if (nextCore == PlaybackEngineCore.LEGACY_MEDIA3) {
            dualDeckAutoMixCoordinatorProvider().cancelJobs()
            dualDeckEngine.releaseSecondaryDeck()
            applyVolumeNormalization()
            updateNextMediaItemInExoPlayer()
        } else {
            currentQueueEntryProvider()?.let { entry ->
                dualDeckAutoMixCoordinatorProvider().launchPrimaryDualDeckAnalysis(entry)
            }
            updateNextMediaItemInExoPlayer()
        }
        Log.i(tag, "Switched active playback engine core -> ${nextCore.displayName}")
    }

    fun setDualDeckConfig(
        autoMixEnabled: Boolean,
        autoMixDurationSec: Float,
        aAudioLowLatency: Boolean,
        replayGainModeName: String
    ) {
        val rgMode = ObsidianDualDeckEngine.parseReplayGainMode(replayGainModeName)
        val clampedDuration = autoMixDurationSec.coerceIn(1.0f, 12.0f)
        if (dualDeckEngine.autoMixEnabled == autoMixEnabled &&
            kotlin.math.abs(dualDeckEngine.autoMixDurationSec - clampedDuration) < 0.01f &&
            dualDeckEngine.lowLatencyEnabled == aAudioLowLatency &&
            dualDeckEngine.replayGainMode == rgMode
        ) {
            return
        }
        val prevAutoMix = dualDeckEngine.autoMixEnabled
        dualDeckEngine.updateConfiguration(
            autoMix = autoMixEnabled,
            autoMixSec = clampedDuration,
            lowLatency = aAudioLowLatency,
            rgMode = rgMode
        )
        if (dualDeckEngine.isActive) {
            if (!autoMixEnabled) {
                cancelDualDeckAutoMixIfActive()
            }
            currentQueueEntryProvider()?.let { dualDeckAutoMixCoordinatorProvider().launchPrimaryDualDeckAnalysis(it) }
            if (prevAutoMix != autoMixEnabled) {
                updateNextMediaItemInExoPlayer()
            }
        }
    }

    fun isCurrentTrackLocal(): Boolean {
        val track = currentPlayingTrackProvider() ?: return false
        if (track.localFilePath.isBlank()) return false
        val file = File(track.localFilePath)
        return file.exists() && file.length() > 0
    }

    fun applyVolumeNormalization() {
        volumeNormalizationController.applyNormalization(
            currentTrackProvider = currentPlayingTrackProvider,
            explicitQueueProvider = getExplicitQueue,
            isShuffleEnabledProvider = isShuffleEnabled,
            onBaseVolumeUpdated = { newBaseVol ->
                setBasePlaybackVolume(newBaseVol)
                if (!dualDeckEngine.isAutoMixInProgress) {
                    val steadyVol = computeTargetDeckVolume()
                    withPlayer { volume = steadyVol }
                }
            }
        )
    }

    fun setupPrimaryEnhancer(sessionId: Int, forceReattach: Boolean = false) {
        if (sessionId <= 0) return
        synchronized(playerLock) {
            if (!forceReattach && lastEnhancedSessionId == sessionId) return
            lastEnhancedSessionId = sessionId
            volumeNormalizationController.onAudioSessionIdChanged(
                sessionId = sessionId,
                currentTrackProvider = currentPlayingTrackProvider,
                explicitQueueProvider = getExplicitQueue,
                isShuffleEnabledProvider = isShuffleEnabled,
                onBaseVolumeUpdated = { newBaseVol ->
                    setBasePlaybackVolume(newBaseVol)
                    if (!dualDeckEngine.isAutoMixInProgress) {
                        val steadyVol = computeTargetDeckVolume()
                        withPlayer { volume = steadyVol }
                    }
                }
            )
        }

        ObsidianDspEngine.attachAudioSession(sessionId)
        AudioAnalysisEngine.attachAudioSession(sessionId)
    }

    fun getProtectedPaths(): Set<String> {
        val set = mutableSetOf<String>()
        synchronized(playerLock) {
            currentPlayingTrackProvider()?.localFilePath?.takeIf { it.isNotBlank() }?.let { set.add(it) }
            currentQueueEntryProvider()?.track?.localFilePath?.takeIf { it.isNotBlank() }?.let { set.add(it) }
            dualDeckEngine.cuedDeckState?.entry?.track?.localFilePath?.takeIf { it.isNotBlank() }?.let { set.add(it) }
            dualDeckEngine.cuedDeckState?.uri?.path?.takeIf { !it.isNullOrBlank() }?.let { set.add(it) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                synchronized(playerLock) {
                    exoPlayerProvider()?.let { player ->
                        for (i in 0 until player.mediaItemCount) {
                            val item = player.getMediaItemAt(i)
                            item.localConfiguration?.uri?.path?.takeIf { !it.isNullOrBlank() }?.let { set.add(it) }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(tag, "getProtectedPaths notice: ${e.message}")
            }
        }
        return set
    }
}
