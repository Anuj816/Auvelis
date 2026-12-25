@file:Suppress("UnsafeOptInUsageError", "DEPRECATION")


package com.anuj.obsidian.ui.dsp

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import com.anuj.obsidian.data.model.OBSIDIAN_DDC_PROFILES
import com.anuj.obsidian.data.model.OBSIDIAN_IMPULSE_RESPONSES
import com.anuj.obsidian.data.model.ObsidianDspState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Obsidian4Android In-App DSP Audio Processing Engine (Non-Root).
 * 
 * Directly binds to Android AudioSessionId to process all audio in real-time with
 * hardware-accelerated DSP filters:
 * - Obsidian-DDC Headphone Acoustic Correction
 * - Obsidian Dynamic Bass & Sub-Woofer Synthesizer
 * - Obsidian Clarity (X-HiFi / Ozone+ transient enhancer)
 * - Obsidian Tube Simulator (Vacuum tube harmonic saturation)
 * - Convolver (Impulse Response Room & Vintage Console emulation)
 * - Field Surround & Haas Differential Stereo Widener
 * - Dynamic System Peak Limiter & Multi-band protection
 * - 10-Band Audiophile Equalizer
 */
object ObsidianDspEngine {
    private const val TAG = "ObsidianDspEngine"
    private const val GLOBAL_STATE_KEY = "dsp_global_state_json_v1"

    @Volatile private var persistContext: Context? = null
    @Volatile private var restorePending: Boolean = false
    @Volatile private var userModifiedBeforeRestore: Boolean = false
    private var persistJob: Job? = null

    val pcmDspProcessor = ObsidianPcmDspAudioProcessor()
    private val registeredProcessors = java.util.concurrent.CopyOnWriteArrayList<ObsidianPcmDspAudioProcessor>()

    fun createPcmAudioProcessor(): ObsidianPcmDspAudioProcessor {
        val proc = ObsidianPcmDspAudioProcessor()
        val state = _dspState.value
        proc.updateStateAndBands(state, state.eqBandMode)
        registeredProcessors.add(proc)
        return proc
    }

    fun unregisterPcmAudioProcessor(proc: ObsidianPcmDspAudioProcessor?) {
        if (proc != null) {
            registeredProcessors.remove(proc)
        }
    }

    private val _dspState = MutableStateFlow(ObsidianDspState())
    val dspState: StateFlow<ObsidianDspState> = _dspState.asStateFlow()

    /** Live compiled-chain sections from the primary processor (single state source). */
    val activeDspSections: StateFlow<Set<DspSection>> get() = pcmDspProcessor.activeSections

    private val _fftData = MutableStateFlow(ByteArray(0))
    val fftData: StateFlow<ByteArray> = _fftData.asStateFlow()

    private var currentSessionId: Int = 0
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var environmentalReverb: EnvironmentalReverb? = null
    private var dynamicsProcessingHelper: ObsidianDynamicsProcessingHelper? = null

    val dspLock = Any()
    private val dspScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianDspEngine")
    )

    fun attachAudioSession(sessionId: Int) {
        if (sessionId <= 0) return
        val shouldAttach = synchronized(dspLock) {
            if (sessionId == currentSessionId) {
                false
            } else {
                currentSessionId = sessionId
                true
            }
        }
        if (!shouldAttach) return

        dspScope.launch {
            synchronized(dspLock) {
                if (currentSessionId == sessionId) {
                    // Release any legacy HAL effects so pcmDspProcessor remains the single
                    // bit-accurate 32-bit float DSP stage without double EQ/bass/reverb stacking.
                    releaseLegacyEffectsLocked()
                    applyCurrentDspState()
                }
            }
        }
    }

    fun updateDspState(newState: ObsidianDspState) {
        if (restorePending) userModifiedBeforeRestore = true
        synchronized(dspLock) {
            _dspState.value = newState
            applyCurrentDspState()
        }
        scheduleGlobalPersist()
    }

    /**
     * Restores the full engine state persisted by [scheduleGlobalPersist] (parametric
     * bands, tube/convolver/dynamics params, …). Without this, everything beyond the
     * settings-side subset reset to defaults on every app restart. Call once from
     * Application.onCreate before any player/processor creation.
     */
    fun initGlobalPersistence(context: Context) {
        val appCtx = context.applicationContext ?: context
        persistContext = appCtx
        restorePending = true
        // Off-main: the first SharedPreferences access can block until the
        // file loads, and decode parses ~120 fields — neither belongs on
        // Application.onCreate. If the user touched DSP before the restore
        // lands, their change wins and the restore is skipped.
        dspScope.launch {
            try {
                val raw = runCatching {
                    appCtx.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
                        .getString(GLOBAL_STATE_KEY, null)
                }.getOrNull() ?: return@launch
                val decoded = runCatching { DspDeviceProfileManager.decodeState(raw) }.getOrNull()
                    ?: return@launch
                if (!userModifiedBeforeRestore) {
                    updateDspState(decoded)
                }
            } finally {
                restorePending = false
            }
        }
    }

    private fun scheduleGlobalPersist() {
        val ctx = persistContext ?: return
        persistJob?.cancel()
        persistJob = dspScope.launch {
            kotlinx.coroutines.delay(350L)
            runCatching {
                val json = DspDeviceProfileManager.encodeState(_dspState.value)
                ctx.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
                    .edit().putString(GLOBAL_STATE_KEY, json).apply()
            }
        }
    }

    fun updateState(transform: (ObsidianDspState) -> ObsidianDspState) {
        if (restorePending) userModifiedBeforeRestore = true
        synchronized(dspLock) {
            val updated = transform(_dspState.value)
            _dspState.value = updated
            applyCurrentDspState()
        }
        scheduleGlobalPersist()
    }

    private fun applyCurrentDspState() {
        val state = _dspState.value
        try {
            pcmDspProcessor.updateStateAndBands(state, state.eqBandMode)
        } catch (e: Throwable) {
            Log.w(TAG, "Exception applying Obsidian DSP settings: ${e.message}")
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianDspEngine.applyCurrentDspState")
        }
        for (proc in registeredProcessors) {
            try {
                proc.updateStateAndBands(state, state.eqBandMode)
            } catch (e: Throwable) {
                Log.w(TAG, "Exception applying DSP state to deck processor: ${e.message}")
            }
        }
    }

    /**
     * Clean-chain starting point: master on, graphic/parametric EQ at unity, safety
     * limiter only — every character stage (bass/clarity/tube/analog-X/spectrum/
     * surround/reverb/convolver/dynamics/AGC/FET/protection/speaker) bypassed so
     * individual controls become clearly audible when enabled.
     */
    fun studioDefaultState(current: ObsidianDspState): ObsidianDspState = current.copy(
        isMasterEnabled = true,
        isDdcEnabled = false,
        isBassEnabled = false,
        bassGainDb = 0f,
        isClarityEnabled = false,
        clarityGainDb = 0f,
        isTubeEnabled = false,
        isAnalogXEnabled = false,
        isSpectrumExtensionEnabled = false,
        isConvolverEnabled = false,
        convolverWetPercent = 0f,
        isFieldSurroundEnabled = false,
        surroundWidthPercent = 100f,
        isDifferentialSurroundEnabled = false,
        isHeadphoneSurroundPlusEnabled = false,
        isReverbEnabled = false,
        isDynamicSystemEnabled = false,
        dynamicSystemXBassPercent = 0f,
        dynamicSystemXClarityPercent = 0f,
        isPlaybackGainEnabled = false,
        isFetCompressorEnabled = false,
        isAuditoryProtectionEnabled = false,
        isSpeakerOptimizationEnabled = false,
        isParametricEqEnabled = false,
        isEqEnabled = true,
        eqGains = List(current.eqBandMode.coerceAtLeast(10)) { 0f },
        preampGainDb = 0f,
        limiterThresholdDb = -1f,
        outputGainDb = 0f,
        channelPan = 0f
    )

    fun hasActiveProcessing(state: ObsidianDspState = _dspState.value): Boolean {
        if (!state.isMasterEnabled) return false
        val hasEqChange = state.isEqEnabled && (
            kotlin.math.abs(state.preampGainDb) > 0.05f ||
                state.eqGains.any { kotlin.math.abs(it) > 0.05f }
            )
        val hasParametricChange = state.isParametricEqEnabled && state.parametricBands.any {
            it.enabled && (kotlin.math.abs(it.gainDb) > 0.05f ||
                it.type == com.anuj.obsidian.data.model.ParametricFilterType.LOW_PASS ||
                it.type == com.anuj.obsidian.data.model.ParametricFilterType.HIGH_PASS)
        }
        return hasEqChange ||
            hasParametricChange ||
            state.isDdcEnabled ||
            state.isBassEnabled ||
            state.isClarityEnabled ||
            state.isTubeEnabled ||
            state.isConvolverEnabled ||
            state.isFieldSurroundEnabled ||
            state.isDynamicSystemEnabled ||
            state.isPlaybackGainEnabled ||
            state.isFetCompressorEnabled ||
            state.isSpectrumExtensionEnabled ||
            state.isDifferentialSurroundEnabled ||
            state.isHeadphoneSurroundPlusEnabled ||
            state.isReverbEnabled ||
            state.isAnalogXEnabled ||
            state.isAuditoryProtectionEnabled ||
            state.isSpeakerOptimizationEnabled ||
            kotlin.math.abs(state.outputGainDb) > 0.01f ||
            kotlin.math.abs(state.channelPan) > 0.005f ||
            state.dynamicSystemXBassPercent > 0.5f ||
            state.dynamicSystemXClarityPercent > 0.5f
    }

    fun detachAudioSession() {
        releaseAudioEffects()
    }

    private fun releaseLegacyEffectsLocked() {
        try { equalizer?.release() } catch (e: Throwable) { Log.d(TAG, "Equalizer release note: ${e.message}") }
        try { bassBoost?.release() } catch (e: Throwable) { Log.d(TAG, "BassBoost release note: ${e.message}") }
        try { virtualizer?.release() } catch (e: Throwable) { Log.d(TAG, "Virtualizer release note: ${e.message}") }
        try { environmentalReverb?.release() } catch (e: Throwable) { Log.d(TAG, "Reverb release note: ${e.message}") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try { dynamicsProcessingHelper?.release() } catch (e: Throwable) { Log.d(TAG, "DynamicsProcessing release note: ${e.message}") }
        }

        equalizer = null
        bassBoost = null
        virtualizer = null
        environmentalReverb = null
        dynamicsProcessingHelper = null
    }

    fun releaseAudioEffects() {
        synchronized(dspLock) {
            releaseLegacyEffectsLocked()
            currentSessionId = 0
        }
    }
}
