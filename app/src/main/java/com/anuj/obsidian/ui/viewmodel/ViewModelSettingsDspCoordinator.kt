package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DspPreset
import com.anuj.obsidian.data.model.PREMADE_DSP_PRESETS
import com.anuj.obsidian.data.model.STUDIO_DEFAULT_PRESET_ID
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.ObsidianDspPreset
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.VisualizerFadeController
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Modular coordinator for DSP state/presets, theme & visualizer settings,
 * and sleep timer scheduling extracted from ObsidianViewModel.
 */
internal class ViewModelSettingsDspCoordinator(
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val settingsFlow: StateFlow<AppSettings>,
    private val playerStateFlow: StateFlow<PlayerState>,
    private val dspStateFlow: MutableStateFlow<DspState>,
    private val visualizerFadeOpacityFlow: MutableStateFlow<Float>,
    private val visualizerFadeModeFlow: MutableStateFlow<VisualizerFadeController.FadeMode>,
    private val sleepTimerMinutesFlow: MutableStateFlow<Int>,
    private val syncPlayerState: () -> Unit,
    private val showToast: (String) -> Unit
) {
    private var sleepTimerJob: Job? = null
    private var dspSyncPersistJob: Job? = null

    fun applyObsidianDspPreset(preset: ObsidianDspPreset) {
        ObsidianDspEngine.updateState {
            it.copy(
                eqGains = preset.eqGains,
                bassGainDb = preset.bassGainDb,
                isBassEnabled = preset.isBassEnabled,
                clarityGainDb = preset.clarityGainDb,
                isClarityEnabled = preset.isClarityEnabled,
                isFieldSurroundEnabled = preset.isFieldSurroundEnabled,
                surroundWidthPercent = preset.surroundWidthPercent,
                isConvolverEnabled = preset.isConvolverEnabled,
                selectedImpulseId = preset.selectedImpulseId,
                convolverWetPercent = preset.convolverWetPercent
            )
        }
    }

    fun applyDspPreset(preset: DspPreset) {
        dspStateFlow.update {
            it.copy(
                activePresetId = preset.id,
                bassBoostDb = preset.bassBoostDb,
                trebleBoostDb = preset.trebleBoostDb,
                soundstageWidth = preset.soundstageWidth,
                eqGains = preset.eqGains,
                dynamicRangeCompression = preset.dynamicRangeCompression,
                tubeWarmth = preset.tubeWarmth
            )
        }
        ObsidianDspEngine.updateState {
            it.copy(
                isBassEnabled = preset.bassBoostDb > 0f,
                bassGainDb = preset.bassBoostDb,
                isClarityEnabled = preset.trebleBoostDb > 0f,
                clarityGainDb = preset.trebleBoostDb.coerceAtLeast(0f),
                isFieldSurroundEnabled = preset.soundstageWidth > 1.0f,
                surroundWidthPercent = ((preset.soundstageWidth - 1.0f) * 100f).coerceIn(50f, 200f),
                eqGains = preset.eqGains,
                isTubeEnabled = preset.tubeWarmth,
                isDynamicSystemEnabled = preset.dynamicRangeCompression
            )
        }
        persistDsp()
    }

    fun applyStudioDefault() {
        ObsidianDspEngine.updateState { ObsidianDspEngine.studioDefaultState(it) }
        dspStateFlow.update {
            it.copy(
                activePresetId = STUDIO_DEFAULT_PRESET_ID,
                isDspEnabled = true,
                bassBoostDb = 0f,
                trebleBoostDb = 0f,
                soundstageWidth = 1f,
                eqGains = List(it.eqBandCount.coerceAtLeast(10)) { 0f },
                preampGainDb = 0f,
                tubeWarmth = false,
                dynamicRangeCompression = false
            )
        }
        persistDsp()
    }

    fun setBassBoost(db: Float) {
        dspStateFlow.update { it.copy(bassBoostDb = db, activePresetId = "custom") }
        ObsidianDspEngine.updateState { it.copy(isBassEnabled = db > 0f, bassGainDb = db) }
        persistDsp()
    }

    fun setTrebleBoost(db: Float) {
        dspStateFlow.update { it.copy(trebleBoostDb = db, activePresetId = "custom") }
        ObsidianDspEngine.updateState { it.copy(isClarityEnabled = db > 0f, clarityGainDb = db.coerceAtLeast(0f)) }
        persistDsp()
    }

    fun setSoundstageWidth(width: Float) {
        dspStateFlow.update { it.copy(soundstageWidth = width, activePresetId = "custom") }
        ObsidianDspEngine.updateState {
            it.copy(
                isFieldSurroundEnabled = width > 1.0f,
                surroundWidthPercent = (width * 100f).coerceIn(50f, 200f)
            )
        }
        persistDsp()
    }

    fun setEqGain(bandIndex: Int, gainDb: Float) {
        dspStateFlow.update { current ->
            val list = current.eqGains.toMutableList()
            if (bandIndex in list.indices) {
                list[bandIndex] = gainDb
            }
            current.copy(eqGains = list, activePresetId = "custom")
        }
        ObsidianDspEngine.updateState { current ->
            val list = current.eqGains.toMutableList()
            if (bandIndex in list.indices) {
                list[bandIndex] = gainDb
            }
            current.copy(eqGains = list)
        }
        persistDsp()
    }

    private fun persistDsp() {
        repository.persistDspState(dspStateFlow.value)
    }

    private fun resizeGains(gains: List<Float>, count: Int): List<Float> =
        // Fast path: same size + all finite -> reuse instance (callers treat
        // gain lists as immutable; setters copy via toMutableList).
        if (gains.size == count && gains.all { it.isFinite() }) gains
        else List(count) { idx -> gains.getOrElse(idx) { 0f }.let { if (it.isFinite()) it else 0f } }

    fun setEqBandCount(count: Int) {
        if (count !in setOf(10, 15, 25, 31)) return
        val current = dspStateFlow.value
        if (current.eqBandCount == count) return
        val resized = resizeGains(current.eqGains, count)
        dspStateFlow.update { it.copy(eqBandCount = count, eqGains = resized, activePresetId = "custom") }
        ObsidianDspEngine.updateState { it.copy(eqBandMode = count, eqGains = resizeGains(it.eqGains, count)) }
        persistDsp()
    }

    fun setDspEnabled(enabled: Boolean) {
        dspStateFlow.update { it.copy(isDspEnabled = enabled) }
        ObsidianDspEngine.updateState { it.copy(isMasterEnabled = enabled) }
        persistDsp()
    }

    fun setPreampGain(db: Float) {
        val clamped = db.coerceIn(-12f, 12f)
        dspStateFlow.update { it.copy(preampGainDb = clamped) }
        ObsidianDspEngine.updateState { it.copy(preampGainDb = clamped) }
        persistDsp()
    }

    /**
     * Loads the persisted settings-side DSP state into both holders. No-op on first
     * run (nothing persisted yet): the engine's current state is the truth then, and
     * [syncDspStateFromEngine] seeds + persists from it, so boot sound is unchanged.
     */
    fun loadPersistedDspState() {
        if (!repository.hasPersistedDspState()) return
        val saved = repository.loadDspState()
        dspStateFlow.value = saved
        ObsidianDspEngine.updateState {
            it.copy(
                isMasterEnabled = saved.isDspEnabled,
                eqBandMode = saved.eqBandCount,
                eqGains = resizeGains(saved.eqGains, saved.eqBandCount),
                preampGainDb = saved.preampGainDb.coerceIn(-12f, 12f),
                isBassEnabled = saved.bassBoostDb > 0f,
                bassGainDb = saved.bassBoostDb.coerceIn(0f, 18f),
                isClarityEnabled = saved.trebleBoostDb > 0f,
                clarityGainDb = saved.trebleBoostDb.coerceIn(0f, 14f),
                isFieldSurroundEnabled = saved.soundstageWidth > 1.0f,
                surroundWidthPercent = (saved.soundstageWidth * 100f).coerceIn(50f, 200f),
                isTubeEnabled = saved.tubeWarmth,
                isDynamicSystemEnabled = saved.dynamicRangeCompression
            )
        }
    }

    /**
     * Reverse-syncs engine-side changes (DSP sheet, parametric edits, device profiles)
     * into the settings-side [DspState] so the Settings equalizer never shows stale
     * values. Writes only the settings flow + persistence, never the engine, so the
     * forward setters cannot loop through this.
     */
    fun syncDspStateFromEngine(engine: ObsidianDspState) {
        val current = dspStateFlow.value
        val bandCount = engine.eqBandMode.takeIf { it in setOf(10, 15, 25, 31) } ?: current.eqBandCount
        val newGains = resizeGains(engine.eqGains, bandCount)
        // Fast path: when every mapped field already equals current (common
        // for emissions from non-mapped engine params like reverb drags),
        // the mapped copy below would be equal and skipped anyway. The only
        // possible difference is activePresetId flipping to a premade preset
        // with identical gains, so fall through unless it already matches.
        // Float comparisons use toBits() to mirror data-class equality.
        if (bandCount == current.eqBandCount && newGains == current.eqGains &&
            engine.isMasterEnabled == current.isDspEnabled &&
            (if (engine.isBassEnabled) engine.bassGainDb else 0f).toBits() == current.bassBoostDb.toBits() &&
            (if (engine.isClarityEnabled) engine.clarityGainDb else 0f).toBits() == current.trebleBoostDb.toBits() &&
            (engine.surroundWidthPercent / 100f).coerceIn(0.5f, 2f).toBits() == current.soundstageWidth.toBits() &&
            engine.preampGainDb.coerceIn(-12f, 12f).toBits() == current.preampGainDb.toBits() &&
            engine.isTubeEnabled == current.tubeWarmth &&
            engine.isDynamicSystemEnabled == current.dynamicRangeCompression
        ) {
            val matchedPresetId = PREMADE_DSP_PRESETS.firstOrNull { it.eqGains == newGains }?.id
            if (matchedPresetId == null || matchedPresetId == current.activePresetId) return
        }
        val matchedPreset = PREMADE_DSP_PRESETS.firstOrNull { it.eqGains == newGains }?.id
        val mapped = current.copy(
            isDspEnabled = engine.isMasterEnabled,
            bassBoostDb = if (engine.isBassEnabled) engine.bassGainDb else 0f,
            trebleBoostDb = if (engine.isClarityEnabled) engine.clarityGainDb else 0f,
            soundstageWidth = (engine.surroundWidthPercent / 100f).coerceIn(0.5f, 2f),
            eqBandCount = bandCount,
            eqGains = newGains,
            preampGainDb = engine.preampGainDb.coerceIn(-12f, 12f),
            tubeWarmth = engine.isTubeEnabled,
            dynamicRangeCompression = engine.isDynamicSystemEnabled,
            activePresetId = matchedPreset
                ?: if (newGains != current.eqGains || bandCount != current.eqBandCount) "custom"
                else current.activePresetId
        )
        if (mapped != current) {
            dspStateFlow.value = mapped
            // Debounced like the engine's global persist (350ms): EQ/DSP-sheet
            // drags emit per tick, and JSON persistence per tick on the
            // collector thread was pure churn. Flow above stays live; the
            // job persists the latest value once ticks settle.
            dspSyncPersistJob?.cancel()
            dspSyncPersistJob = ObsidianApplication.applicationScope.launch {
                delay(350L)
                repository.persistDspState(dspStateFlow.value)
            }
        }
    }

    fun setBitPerfectDac(enabled: Boolean) {
        dspStateFlow.update { it.copy(isBitPerfectDac = enabled) }
        UsbDacOutputManager.setBitPerfectPreference(enabled)
        persistDsp()
    }

    fun toggleTubeWarmth() {
        val next = !dspStateFlow.value.tubeWarmth
        dspStateFlow.update { it.copy(tubeWarmth = next) }
        ObsidianDspEngine.updateState { it.copy(isTubeEnabled = next) }
        persistDsp()
    }

    fun toggleDynamicRangeCompression() {
        val next = !dspStateFlow.value.dynamicRangeCompression
        dspStateFlow.update { it.copy(dynamicRangeCompression = next) }
        ObsidianDspEngine.updateState { it.copy(isDynamicSystemEnabled = next) }
        persistDsp()
    }

    fun resetToStandardPlayback() {
        ObsidianDspEngine.updateState {
            it.copy(
                isMasterEnabled = false,
                isDdcEnabled = false,
                isBassEnabled = false,
                bassGainDb = 0f,
                isClarityEnabled = false,
                clarityGainDb = 0f,
                isTubeEnabled = false,
                isConvolverEnabled = false,
                isFieldSurroundEnabled = false,
                surroundWidthPercent = 100f,
                isDynamicSystemEnabled = false,
                isEqEnabled = false,
                eqGains = List(it.eqGains.size.coerceAtLeast(10)) { 0f },
                preampGainDb = 0f,
                isParametricEqEnabled = false
            )
        }
        dspStateFlow.update {
            it.copy(
                activePresetId = "flat",
                isBitPerfectDac = false,
                bassBoostDb = 0f,
                trebleBoostDb = 0f,
                soundstageWidth = 1.0f,
                tubeWarmth = false,
                dynamicRangeCompression = false,
                resamplingRate = "Native (Auto)",
                eqGains = List(it.eqGains.size.coerceAtLeast(10)) { 0f }
            )
        }
        persistDsp()
        UsbDacOutputManager.setBitPerfectPreference(false)
        playerManager.setPlaybackParameters(speed = 1.0f, pitch = 1.0f)
        repository.updateSettings {
            it.copy(
                playbackEngineMode = "EXOPLAYER_STANDARD",
                dualDeckAutoMixEnabled = false,
                dualDeckAAudioLowLatency = false,
                crossfadeDurationSec = 0f,
                skipSilenceEnabled = false,
                volumeNormalizationEnabled = false,
                dualDeckReplayGainMode = "OFF"
            )
        }
        syncPlayerState()
        showToast("Switched back to standard playback")
    }

    fun saveVisualizerSettings(presetId: Int, bgEnabled: Boolean, alpha: Float) {
        repository.persistVisualizerSettings(presetId, bgEnabled, alpha)
        if (bgEnabled) {
            DevicePerformanceManager.resetRuntimeThrottle()
            val cur = settingsFlow.value
            val mode = if (cur.visualizerPerformanceMode.equals("disabled", ignoreCase = true)) "smooth_60" else cur.visualizerPerformanceMode
            DevicePerformanceManager.applySettings(
                performanceMode = mode,
                fpsLimit = cur.visualizerFpsLimit.coerceAtLeast(30),
                visualizerMasterEnabled = true
            )
        }
    }

    fun setVisualizerMasterEnabled(enabled: Boolean) {
        repository.persistVisualizerMasterEnabled(enabled)
        if (enabled) {
            DevicePerformanceManager.resetRuntimeThrottle()
            if (visualizerFadeOpacityFlow.value <= 0.05f) {
                setVisualizerFadeOpacity(1f)
            }
        }
        val cur = settingsFlow.value
        val mode = if (enabled && cur.visualizerPerformanceMode.equals("disabled", ignoreCase = true)) "smooth_60" else cur.visualizerPerformanceMode
        DevicePerformanceManager.applySettings(
            performanceMode = mode,
            fpsLimit = cur.visualizerFpsLimit.coerceAtLeast(30),
            visualizerMasterEnabled = enabled
        )
    }

    fun setBackgroundVisualizerEnabled(enabled: Boolean) {
        repository.persistBackgroundVisualizerEnabled(enabled)
        if (enabled) {
            DevicePerformanceManager.resetRuntimeThrottle()
            val cur = settingsFlow.value
            val mode = if (cur.visualizerPerformanceMode.equals("disabled", ignoreCase = true)) "smooth_60" else cur.visualizerPerformanceMode
            DevicePerformanceManager.applySettings(
                performanceMode = mode,
                fpsLimit = cur.visualizerFpsLimit.coerceAtLeast(30),
                visualizerMasterEnabled = true
            )
        }
    }

    fun setVisualizerFpsLimit(fps: Int) {
        repository.persistVisualizerFpsLimit(fps)
        DevicePerformanceManager.resetRuntimeThrottle()
        val cur = settingsFlow.value
        DevicePerformanceManager.applySettings(
            performanceMode = cur.visualizerPerformanceMode,
            fpsLimit = fps,
            visualizerMasterEnabled = cur.visualizerMasterEnabled
        )
    }

    fun setVisualizerPerformanceMode(mode: String) {
        val isEnabling = !mode.equals("disabled", ignoreCase = true)
        repository.updateSettings {
            it.copy(
                visualizerPerformanceMode = mode,
                visualizerMasterEnabled = if (isEnabling) true else it.visualizerMasterEnabled,
                backgroundVisualizerEnabled = if (isEnabling) true else it.backgroundVisualizerEnabled
            )
        }
        if (isEnabling) {
            DevicePerformanceManager.resetRuntimeThrottle()
        }
        val cur = settingsFlow.value
        DevicePerformanceManager.applySettings(
            performanceMode = mode,
            fpsLimit = cur.visualizerFpsLimit.coerceAtLeast(30),
            visualizerMasterEnabled = if (isEnabling) true else cur.visualizerMasterEnabled
        )
    }

    fun setVisualizerFadeOpacity(opacity: Float) {
        val clamped = opacity.coerceIn(0f, 1f)
        visualizerFadeOpacityFlow.value = clamped
        playerManager.setVisualizerFadeOpacity(clamped)
        repository.saveVisualizerFadeOpacity(clamped)
    }

    fun setVisualizerFadeMode(mode: VisualizerFadeController.FadeMode) {
        visualizerFadeModeFlow.value = mode
        playerManager.setVisualizerFadeMode(mode)
        repository.saveVisualizerFadeMode(mode)
    }

    fun setVisualizationsOffAndFadeControls(enabled: Boolean) {
        val curOpacity = settingsFlow.value.playerControlsFadeOpacity
        if (enabled) {
            setVisualizerMasterEnabled(false)
            setVisualizerFadeOpacity(0f)
            repository.persistPlayerControlsFade(true, curOpacity)
        } else {
            setVisualizerMasterEnabled(true)
            setVisualizerFadeOpacity(1f)
            repository.persistPlayerControlsFade(false, curOpacity)
        }
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerMinutesFlow.value = minutes
        if (minutes == 0) return
        if (minutes == -1) {
            sleepTimerJob = ObsidianApplication.applicationScope.launch {
                val trackAtStart = playerStateFlow.value.currentTrack?.id
                while (isActive) {
                    delay(500L)
                    val cur = playerStateFlow.value.currentTrack
                    val durMs = (playerManager.getDurationSeconds().coerceAtLeast(1) * 1000L)
                    val posMs = playerManager.getCurrentPositionMs()
                    val remMs = durMs - posMs
                    if (cur != null && trackAtStart != null && cur.id != trackAtStart) {
                        sleepTimerMinutesFlow.value = 0
                        playerManager.pause()
                        syncPlayerState()
                        break
                    }
                    if (playerStateFlow.value.isPlaying && remMs in 1L..5200L) {
                        sleepTimerMinutesFlow.value = 0
                        playerManager.fadeOutAndPause(remMs.coerceIn(800L, 4800L)) {
                            syncPlayerState()
                        }
                        break
                    }
                }
            }
            return
        }
        // Wall-clock anchored (elapsedRealtime), not per-minute decrement loops that drift
        // or stretch under Doze.
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + minutes * 60_000L
        sleepTimerJob = ObsidianApplication.applicationScope.launch {
            while (true) {
                val remainingMs = deadlineMs - android.os.SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) {
                    sleepTimerMinutesFlow.value = 0
                    break
                }
                sleepTimerMinutesFlow.value = ((remainingMs + 59_999L) / 60_000L).toInt()
                delay(minOf(remainingMs, 1000L))
                currentCoroutineContext().ensureActive()
            }
            if (playerStateFlow.value.isPlaying) {
                playerManager.fadeOutAndPause(5000L) {
                    syncPlayerState()
                }
            }
        }
    }

    fun extendSleepTimer(extraMinutes: Int) {
        if (extraMinutes <= 0) return
        val current = sleepTimerMinutesFlow.value
        val nextMinutes = if (current > 0) (current + extraMinutes).coerceAtMost(180) else extraMinutes.coerceIn(1, 180)
        startSleepTimer(nextMinutes)
        showToast("Sleep timer extended to ${nextMinutes}m")
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerMinutesFlow.value = 0
    }
}
