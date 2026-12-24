package com.anuj.obsidian.ui.dsp

import com.anuj.obsidian.data.model.OBSIDIAN_DDC_PROFILES
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricFilterType
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Lock-free DSP hot-path runtime metrics collected without allocations or logging on the audio thread.
 */
data class DspRealtimeTelemetry(
    val processedBuffers: Long = 0L,
    val lastExecUs: Long = 0L,
    val maxExecUs: Long = 0L,
    val avgExecUs: Long = 0L,
    val lastBudgetUs: Long = 0L,
    val budgetOverrunCount: Long = 0L,
    val isNeutralBypass: Boolean = true
)

internal const val DSP_FET_CURVE_STEPS = 1024
internal val DSP_EMPTY_FLOAT_ARRAY = FloatArray(0)

/**
 * Immutable precompiled DSP configuration snapshot published atomically to the audio thread.
 */
internal class CompiledDspSnapshot(
    val version: Long,
    val sampleRate: Int,
    val eqBandCount: Int,
    val isMasterEnabled: Boolean,
    val isEffectivelyNeutral: Boolean,
    val activeEqCount: Int,
    val activeEqIndices: IntArray,
    val eqCoeffs: Array<ObsidianBiquadFilter.Coeffs>,
    val activeParametricCount: Int,
    val parametricCoeffs: Array<ObsidianBiquadFilter.Coeffs>,
    val compLowCoeffs: ObsidianBiquadFilter.Coeffs,
    val compMidCoeffs: ObsidianBiquadFilter.Coeffs,
    val compHighCoeffs: ObsidianBiquadFilter.Coeffs,
    val bassLpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val bassHpfHarmonicsCoeffs: ObsidianBiquadFilter.Coeffs,
    val exciterHpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val exciterBpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val crossfeedLpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val applyPreamp: Boolean,
    val preampScale: Float,
    val applyTube: Boolean,
    val tubeDriveMult: Float,
    val tubeDry: Float,
    val tubeWetNorm: Float,
    val applyBass: Boolean,
    val bassGain: Float,
    val applyClarity: Boolean,
    val exciterGain: Float,
    val applySurround: Boolean,
    val applyCrossfeed: Boolean,
    val widthScale: Float,
    val widthNorm: Float,
    val applyDynSystem: Boolean,
    val applyBassProt: Boolean,
    val bassDynThresh: Float,
    val limiterCeil: Float,
    val limiterKneeStart: Float,
    val limiterKneeSpan: Float,
    val invLimiterKnee: Float,
    val convolverRequested: Boolean,
    val convolverWetRatio: Float,
    // Playback Gain Control (AGC)
    val applyAgc: Boolean,
    val agcTargetRms: Float,
    val agcMaxGain: Float,
    val agcMaxOutput: Float,
    val agcAttackCoef: Float,
    val agcReleaseCoef: Float,
    // FET Compressor
    val applyFet: Boolean,
    val fetLut: FloatArray,
    val fetAttackCoef: Float,
    val fetReleaseCoef: Float,
    // Tube/Analog-X
    val applyAnalogX: Boolean,
    val analogXDrive: Float,
    val analogXWet: Float,
    val analogXBias: Float,
    val analogXNorm: Float,
    val analogXBiasTanh: Float,
    val analogXToneCoeffs: ObsidianBiquadFilter.Coeffs,
    // Spectrum Extension
    val applySpectrumExt: Boolean,
    val spectrumExtGain: Float,
    val specExtHpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val specExtBpfCoeffs: ObsidianBiquadFilter.Coeffs,
    // Field Surround extras
    val midImageScale: Float,
    val haasDelaySamples: Int,
    // Differential Surround
    val applyDiffSurround: Boolean,
    val diffSurroundDelay: Int,
    val diffSurroundLevel: Float,
    // Headphone Surround+
    val applyHsPlus: Boolean,
    val hsPlusDelay: Int,
    val hsPlusMix: Float,
    val hsPlusLpfCoeffs: ObsidianBiquadFilter.Coeffs,
    // Algorithmic Reverb
    val applyReverb: Boolean,
    val reverbFeedback: Float,
    val reverbDamp: Float,
    val reverbWet1: Float,
    val reverbWet2: Float,
    val reverbDry: Float,
    val reverbCombL: IntArray,
    val reverbCombR: IntArray,
    val reverbAllpassL: IntArray,
    val reverbAllpassR: IntArray,
    // Dynamic System XBass / XClarity
    val applyXBassShelf: Boolean,
    val xBassShelfCoeffs: ObsidianBiquadFilter.Coeffs,
    val applyXClarityShelf: Boolean,
    val xClarityShelfCoeffs: ObsidianBiquadFilter.Coeffs,
    // Auditory System Protection
    val applyProtection: Boolean,
    val protectionMix: Float,
    val protectionDelay: Int,
    val protectionLpfCoeffs: ObsidianBiquadFilter.Coeffs,
    // Speaker Optimization
    val applySpeakerOpt: Boolean,
    val speakerHpfCoeffs: ObsidianBiquadFilter.Coeffs,
    val speakerPresenceCoeffs: ObsidianBiquadFilter.Coeffs,
    val speakerAirCoeffs: ObsidianBiquadFilter.Coeffs,
    // Master Output Gain & Channel Pan
    val applyOutputGain: Boolean,
    val outputGainL: Float,
    val outputGainR: Float,
    // Mono scratch mirroring
    val needStereoScratch: Boolean
)

/** One stage of the DSP signal chain, in processor execution order. */
enum class DspSection(val label: String) {
    PREAMP("Preamp"),
    EQ("EQ"),
    PARAMETRIC("Parametric"),
    AGC("AGC"),
    FET("FET Comp"),
    TUBE("Tube"),
    ANALOG_X("Analog-X"),
    BASS("Bass"),
    CLARITY("Clarity"),
    SPECTRUM("Spectrum"),
    SURROUND("Surround"),
    CROSSFEED("Crossfeed"),
    DIFF_SURROUND("Diff. Surround"),
    HS_PLUS("Surround+"),
    REVERB("Reverb"),
    CONVOLVER("Convolver"),
    DYNSYS("Dynamics"),
    SPEAKER("Speaker"),
    PROTECTION("Protection"),
    OUTPUT("Output")
}

/** Sections this snapshot will actually process (compiler gates, mirrored for UI truth). */
internal fun CompiledDspSnapshot.activeDspSections(): Set<DspSection> {
    if (!isMasterEnabled || isEffectivelyNeutral) return emptySet()
    return buildSet {
        if (applyPreamp || preampScale != 1f) add(DspSection.PREAMP)
        if (activeEqCount > 0) add(DspSection.EQ)
        if (activeParametricCount > 0) add(DspSection.PARAMETRIC)
        if (applyAgc) add(DspSection.AGC)
        if (applyFet) add(DspSection.FET)
        if (applyTube) add(DspSection.TUBE)
        if (applyAnalogX) add(DspSection.ANALOG_X)
        if (applyBass) add(DspSection.BASS)
        if (applyClarity) add(DspSection.CLARITY)
        if (applySpectrumExt) add(DspSection.SPECTRUM)
        if (applySurround) add(DspSection.SURROUND)
        if (applyCrossfeed) add(DspSection.CROSSFEED)
        if (applyDiffSurround && diffSurroundLevel > 0.005f) add(DspSection.DIFF_SURROUND)
        if (applyHsPlus) add(DspSection.HS_PLUS)
        if (applyReverb) add(DspSection.REVERB)
        if (convolverRequested) add(DspSection.CONVOLVER)
        if (applyDynSystem || applyXBassShelf || applyXClarityShelf) add(DspSection.DYNSYS)
        if (applySpeakerOpt) add(DspSection.SPEAKER)
        if (applyProtection) add(DspSection.PROTECTION)
        if (applyOutputGain) add(DspSection.OUTPUT)
    }
}

/**
 * Off-audio-thread DSP snapshot compiler. Computes all trigonometric biquad coefficients,
 * compressor curves and scalar stage parameters into an immutable [CompiledDspSnapshot] so
 * ExoPlayer's real-time audio thread performs zero trig/log math and zero allocations.
 */
internal object ObsidianDspSnapshotCompiler {
    private const val REVERB_BASE_COMB_1 = 1116
    private const val REVERB_BASE_COMB_2 = 1188
    private const val REVERB_BASE_COMB_3 = 1277
    private const val REVERB_BASE_COMB_4 = 1356
    private const val REVERB_BASE_ALLPASS_1 = 556
    private const val REVERB_BASE_ALLPASS_2 = 441
    private const val REVERB_STEREO_SPREAD = 23
    private const val REVERB_MAX_SCALE = 6.0f // covers up to 264 kHz safety cap

    private val DDC_FREQS = floatArrayOf(31.25f, 62.5f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private val DDC_INV_LOG_SPAN = FloatArray(DDC_FREQS.size - 1) { k ->
        1.0f / ln(DDC_FREQS[k + 1] / DDC_FREQS[k])
    }
    private val FREQS_10 = floatArrayOf(31.25f, 62.5f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private val FREQS_15 = floatArrayOf(
        25f, 40f, 63f, 100f, 160f, 250f, 400f, 630f,
        1000f, 1600f, 2500f, 4000f, 6300f, 10000f, 16000f
    )
    private val FREQS_25 = floatArrayOf(
        20f, 28f, 40f, 56f, 80f, 112f, 160f, 224f, 315f, 450f,
        630f, 900f, 1250f, 1800f, 2500f, 3550f, 5000f, 7100f,
        10000f, 12500f, 14000f, 16000f, 18000f, 20000f, 22000f
    )
    private val FREQS_31 = floatArrayOf(
        20f, 25f, 31.5f, 40f, 50f, 63f, 80f, 100f, 125f, 160f, 200f, 250f,
        315f, 400f, 500f, 630f, 800f, 1000f, 1250f, 1600f, 2000f, 2500f,
        3150f, 4000f, 5000f, 6300f, 8000f, 10000f, 12500f, 16000f, 20000f
    )
    private val DDC_PROFILE_MAP = OBSIDIAN_DDC_PROFILES.associateBy { it.id }

    fun normalizeBandCount(bands: Int): Int = when (bands) {
        15 -> 15
        25 -> 25
        31 -> 31
        else -> 10
    }

    private fun centerFreqsFor(bands: Int): FloatArray = when (bands) {
        15 -> FREQS_15
        25 -> FREQS_25
        31 -> FREQS_31
        else -> FREQS_10
    }

    private fun interpolate10BandToFreq(gains10: List<Float>, freqHz: Float): Float {
        if (gains10.isEmpty()) return 0f
        val count = minOf(gains10.size, DDC_FREQS.size)
        if (freqHz <= DDC_FREQS[0]) return gains10[0]
        if (freqHz >= DDC_FREQS[count - 1]) return gains10[count - 1]
        for (k in 0 until count - 1) {
            val f0 = DDC_FREQS[k]
            val f1 = DDC_FREQS[k + 1]
            if (freqHz in f0..f1) {
                val t = ln(freqHz / f0) * DDC_INV_LOG_SPAN[k]
                return gains10[k] + (gains10[k + 1] - gains10[k]) * t
            }
        }
        return 0f
    }

    private fun safe(value: Float, fallback: Float = 0f): Float = if (value.isFinite()) value else fallback

    private fun scaledReverbLength(base: Int, scale: Float, spread: Int): Int {
        val len = ((base + spread) * scale).toInt().coerceIn(8, (base + spread) * REVERB_MAX_SCALE.toInt())
        return len
    }

    fun compile(
        state: ObsidianDspState,
        bandCount: Int,
        srInt: Int,
        version: Long
    ): CompiledDspSnapshot {
        val safeSrInt = srInt.coerceAtLeast(8000)
        val sr = safeSrInt.toFloat()
        val centerFreqs = centerFreqsFor(bandCount)

        val ddcProfile = if (state.isDdcEnabled) DDC_PROFILE_MAP[state.selectedDdcId] else null
        val ddcGains = ddcProfile?.eqCorrection ?: emptyList()

        val safeEqBands = minOf(bandCount, centerFreqs.size, 31)
        val eqCoeffs = Array(31) { ObsidianBiquadFilter.BYPASS_COEFFS }
        val activeIndices = IntArray(31)
        var nonZeroBands = 0
        for (i in 0 until safeEqBands) {
            val freq = centerFreqs[i]
            val userGain = if (state.isEqEnabled && i < state.eqGains.size) state.eqGains[i] else 0.0f
            val ddcGain = if (ddcGains.isNotEmpty()) interpolate10BandToFreq(ddcGains, freq) else 0.0f
            val totalGain = (safe(userGain) + safe(ddcGain)).coerceIn(-15.0f, 15.0f)
            if (abs(totalGain) > 0.01f) {
                val c = ObsidianBiquadFilter.computeCoeffs(
                    type = ObsidianBiquadFilter.Type.PEAKING,
                    centerFreqHz = freq,
                    sampleRate = sr,
                    gainDb = totalGain,
                    q = 1.4f
                )
                eqCoeffs[i] = c
                if (c.isEnabled) {
                    activeIndices[nonZeroBands++] = i
                }
            }
        }

        val paramCoeffs = Array(24) { ObsidianBiquadFilter.BYPASS_COEFFS }
        var paramCount = 0
        if (state.isParametricEqEnabled && state.parametricBands.isNotEmpty()) {
            val maxParam = minOf(state.parametricBands.size, 24)
            for (p in 0 until maxParam) {
                val band = state.parametricBands[p]
                if (!band.enabled) continue
                val isPass = band.type == ParametricFilterType.LOW_PASS || band.type == ParametricFilterType.HIGH_PASS
                if (!isPass && abs(band.gainDb) <= 0.01f) continue
                val biquadType = when (band.type) {
                    ParametricFilterType.PEAKING -> ObsidianBiquadFilter.Type.PEAKING
                    ParametricFilterType.LOW_SHELF -> ObsidianBiquadFilter.Type.LOW_SHELF
                    ParametricFilterType.HIGH_SHELF -> ObsidianBiquadFilter.Type.HIGH_SHELF
                    ParametricFilterType.LOW_PASS -> ObsidianBiquadFilter.Type.LOW_PASS
                    ParametricFilterType.HIGH_PASS -> ObsidianBiquadFilter.Type.HIGH_PASS
                }
                val maxPeqFreq = (sr * 0.48f).coerceAtLeast(15f)
                val safeFreq = if (band.freqHz.isFinite()) band.freqHz.coerceIn(15f, maxPeqFreq) else 1000f
                val safeGain = if (band.gainDb.isFinite()) band.gainDb.coerceIn(-24f, 24f) else 0f
                val safeQ = if (band.q.isFinite()) band.q.coerceIn(0.1f, 20f) else 1.0f
                val c = ObsidianBiquadFilter.computeCoeffs(
                    type = biquadType,
                    centerFreqHz = safeFreq,
                    sampleRate = sr,
                    gainDb = safeGain,
                    q = safeQ
                )
                if (c.isEnabled) {
                    paramCoeffs[paramCount++] = c
                }
            }
        }

        val safePreampDb = safe(state.preampGainDb).coerceIn(-24.0f, 24.0f)
        val applyPreamp = abs(safePreampDb) > 0.01f
        val preampScale = if (applyPreamp) 10.0f.pow(safePreampDb / 20.0f) else 1.0f

        // --- Playback Gain Control (AGC) ---
        val applyAgc = state.isPlaybackGainEnabled && state.isMasterEnabled
        val agcTargetRms = when (state.playbackGainStrength) {
            "Slight" -> 0.10f
            "Aggressive" -> 0.19f
            "Extreme" -> 0.24f
            else -> 0.14f
        }
        val agcMaxGain = safe(state.playbackGainMaxMult, 4.0f).coerceIn(1.0f, 10.0f)
        val agcMaxOutput = 10.0f.pow(safe(state.playbackGainMaxOutputDb, -1.0f).coerceIn(-24.0f, 0.0f) / 20.0f).coerceIn(0.05f, 1.0f)
        val agcAttackCoef = (1.0 - exp(-1.0 / (sr * 0.008))).toFloat()
        val agcReleaseCoef = (1.0 - exp(-1.0 / (sr * 0.30))).toFloat()

        // --- FET Compressor (soft-knee, stereo-linked, LUT) ---
        val applyFet = state.isFetCompressorEnabled && state.isMasterEnabled
        val fetLut: FloatArray
        if (applyFet) {
            val thrDb = safe(state.fetThresholdDb, -18f).coerceIn(-60f, 0f)
            val ratio = safe(state.fetRatio, 4f).coerceIn(1f, 20f)
            val kneeDb = safe(state.fetKneeDb, 6f).coerceIn(0f, 12f)
            val gainDb = safe(state.fetGainDb, 0f).coerceIn(-12f, 12f)
            val slope = 1f / ratio - 1f
            val makeupDb = if (state.fetAutoGain) (-thrDb * (1f - 1f / ratio) * 0.6f).coerceIn(0f, 18f) else 0f
            fetLut = FloatArray(DSP_FET_CURVE_STEPS + 1)
            for (step in 0..DSP_FET_CURVE_STEPS) {
                val amp = step.toFloat() / DSP_FET_CURVE_STEPS.toFloat()
                val levelDb = if (amp <= 0.001f) -60f else (20.0 * log10(amp.toDouble())).toFloat().coerceAtLeast(-60f)
                val over = levelDb - thrDb
                val grDb = when {
                    kneeDb <= 0.01f -> if (over > 0f) slope * over else 0f
                    2f * over < -kneeDb -> 0f
                    2f * abs(over) <= kneeDb -> slope * (over + kneeDb * 0.5f) * (over + kneeDb * 0.5f) / (2f * kneeDb)
                    else -> slope * over
                }
                val totalDb = (grDb + makeupDb + gainDb).coerceIn(-24f, 18f)
                fetLut[step] = 10.0f.pow(totalDb / 20.0f).coerceIn(0.01f, 8.0f)
            }
        } else {
            fetLut = DSP_EMPTY_FLOAT_ARRAY
        }
        val fetAttackCoef = (1.0 - exp(-1.0 / (sr * (safe(state.fetAttackMs, 12f).coerceIn(0.1f, 100f) * 0.001f)))).toFloat()
        val fetReleaseCoef = (1.0 - exp(-1.0 / (sr * (safe(state.fetReleaseMs, 180f).coerceIn(20f, 1000f) * 0.001f)))).toFloat()

        val safeTubeDrivePct = safe(state.tubeDrivePercent)
        val applyTube = state.isTubeEnabled
        val tubeDrive = (safeTubeDrivePct / 100.0f).coerceIn(0.0f, 1.0f)
        val tubeDriveMult = 1.0f + tubeDrive * 2.5f
        val tubeWet = tubeDrive * 0.7f
        val tubeDry = 1.0f - tubeWet
        val tubeWetNorm = (1.0f / (1.0f + tubeDrive * 0.5f)) * tubeWet

        // --- Analog-X ---
        val applyAnalogX = state.isAnalogXEnabled
        val analogXLevel = safe(state.analogXLevelPercent, 40f).coerceIn(0f, 100f) / 100f
        val analogXDrive: Float
        val analogXWet: Float
        val analogXBias: Float
        when (state.analogXMode) {
            "FET Drive" -> {
                analogXDrive = 2.9f
                analogXWet = 0.30f + analogXLevel * 0.42f
                analogXBias = 0.0f
            }
            "Vintage Tape" -> {
                analogXDrive = 1.45f
                analogXWet = 0.45f + analogXLevel * 0.45f
                analogXBias = 0.16f
            }
            else -> {
                analogXDrive = 1.9f
                analogXWet = 0.35f + analogXLevel * 0.45f
                analogXBias = 0.10f
            }
        }
        val analogXNorm = if (applyAnalogX) (1.0f / tanh(analogXDrive.toDouble()).toFloat()).coerceIn(0.2f, 2.0f) else 1f
        val analogXBiasTanh = if (applyAnalogX) tanh(analogXBias.toDouble()).toFloat() else 0f
        val safeTonePct = safe(state.analogXTonePercent, 0f).coerceIn(-50f, 50f)
        val analogXToneCoeffs = if (applyAnalogX && abs(safeTonePct) > 0.5f) {
            ObsidianBiquadFilter.computeCoeffs(
                type = ObsidianBiquadFilter.Type.HIGH_SHELF,
                centerFreqHz = 3200f,
                sampleRate = sr,
                gainDb = (safeTonePct / 50f * 6f).coerceIn(-6f, 6f),
                q = 0.707f
            )
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        val safeBassGainDb = safe(state.bassGainDb)
        val applyBass = state.isBassEnabled && safeBassGainDb > 0.1f
        val bassGain = (safeBassGainDb / 18.0f).coerceIn(0.0f, 1.0f) * 0.5f

        val safeClarityGainDb = safe(state.clarityGainDb)
        val applyClarity = state.isClarityEnabled && safeClarityGainDb > 0.1f
        val exciterGain = (safeClarityGainDb / 14.0f).coerceIn(0.0f, 1.0f) * 0.4f

        // --- Spectrum Extension ---
        val spectrumPct = safe(state.spectrumExtensionPercent, 50f).coerceIn(0f, 100f)
        val applySpectrumExt = state.isSpectrumExtensionEnabled && spectrumPct > 0.5f
        val spectrumExtGain = (spectrumPct / 100f) * 0.32f
        val specExtHpfCoeffs = if (applySpectrumExt) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_PASS, 4200f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val specExtBpfCoeffs = if (applySpectrumExt) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.BAND_PASS, 9500f, sr, q = 0.9f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        // --- Field Surround / Haas ---
        val safeHaasDelayMs = safe(state.haasDelayMs)
        val applySurround = state.isFieldSurroundEnabled
        val applyCrossfeed = applySurround && safeHaasDelayMs > 1.0f
        val haasDelaySamples = (sr * safeHaasDelayMs.coerceIn(0f, 40f) / 1000f).toInt().coerceIn(1, 8191)
        val safeSurroundWidthPct = safe(state.surroundWidthPercent, 100.0f)
        val fieldExtreme = state.fieldSurroundMode == "Extreme"
        val widthScale = ((safeSurroundWidthPct / 100.0f) * if (fieldExtreme) 1.3f else 1f).coerceIn(0.0f, 2.4f)
        val widthNorm = if (widthScale > 1.0f) 1.0f / (1.0f + (widthScale - 1.0f) * 0.35f) else 1.0f
        val safeMidPct = safe(state.fieldMidImagePercent, 50f).coerceIn(0f, 100f)
        val midImageScale = ((0.4f + safeMidPct / 100f * 1.2f) * if (fieldExtreme) 0.9f else 1f).coerceIn(0.2f, 2.0f)

        // --- Differential Surround ---
        val applyDiffSurround = state.isDifferentialSurroundEnabled
        val diffDelayMs = safe(state.differentialSurroundDelayMs, 18f).coerceIn(5f, 35f)
        val diffSurroundDelay = (sr * diffDelayMs / 1000f).toInt().coerceIn(1, 8191)
        val diffSurroundLevel = (safe(state.differentialSurroundLevelPercent, 50f).coerceIn(0f, 100f) / 100f) * 0.55f
        val diffEffective = applyDiffSurround && diffSurroundLevel > 0.005f

        // --- Headphone Surround+ ---
        val applyHsPlus = state.isHeadphoneSurroundPlusEnabled
        val hsLevel = state.headphoneSurroundPlusLevel.coerceIn(1, 3)
        val hsPlusMix = when (hsLevel) { 1 -> 0.10f; 3 -> 0.26f; else -> 0.18f }
        val hsDelayMs = when (hsLevel) { 1 -> 0.18f; 3 -> 0.46f; else -> 0.32f }
        val hsPlusDelay = (sr * hsDelayMs / 1000f).toInt().coerceIn(1, 511)
        val hsPlusLpfCoeffs = if (applyHsPlus) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_PASS, when (hsLevel) { 1 -> 2600f; 3 -> 1800f; else -> 2200f }, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        // --- Algorithmic Reverb ---
        val reverbWet = (safe(state.reverbWetPercent, 18f).coerceIn(0f, 100f) / 100f) * 0.9f
        val reverbDry = safe(state.reverbDryPercent, 85f).coerceIn(0f, 100f) / 100f
        val applyReverb = state.isReverbEnabled && (reverbWet > 0.001f || abs(reverbDry - 1f) > 0.005f)
        val reverbRoom = safe(state.reverbRoomSizePercent, 45f).coerceIn(0f, 100f) / 100f
        val reverbFeedback = (0.70f + reverbRoom * 0.26f).coerceIn(0.5f, 0.96f)
        val reverbDamp = (safe(state.reverbDampingPercent, 35f).coerceIn(0f, 100f) / 100f) * 0.6f
        val reverbWidth = safe(state.reverbSoundFieldPercent, 50f).coerceIn(0f, 100f) / 100f
        val reverbWet1 = reverbWet * (reverbWidth * 0.5f + 0.5f)
        val reverbWet2 = reverbWet * ((1f - reverbWidth) * 0.5f)
        val reverbScale = (sr / 44100f).coerceIn(0.25f, REVERB_MAX_SCALE)
        val combL = intArrayOf(
            scaledReverbLength(REVERB_BASE_COMB_1, reverbScale, 0),
            scaledReverbLength(REVERB_BASE_COMB_2, reverbScale, 0),
            scaledReverbLength(REVERB_BASE_COMB_3, reverbScale, 0),
            scaledReverbLength(REVERB_BASE_COMB_4, reverbScale, 0)
        )
        val combR = intArrayOf(
            scaledReverbLength(REVERB_BASE_COMB_1, reverbScale, REVERB_STEREO_SPREAD),
            scaledReverbLength(REVERB_BASE_COMB_2, reverbScale, REVERB_STEREO_SPREAD),
            scaledReverbLength(REVERB_BASE_COMB_3, reverbScale, REVERB_STEREO_SPREAD),
            scaledReverbLength(REVERB_BASE_COMB_4, reverbScale, REVERB_STEREO_SPREAD)
        )
        val apL = intArrayOf(
            scaledReverbLength(REVERB_BASE_ALLPASS_1, reverbScale, 0),
            scaledReverbLength(REVERB_BASE_ALLPASS_2, reverbScale, 0)
        )
        val apR = intArrayOf(
            scaledReverbLength(REVERB_BASE_ALLPASS_1, reverbScale, REVERB_STEREO_SPREAD),
            scaledReverbLength(REVERB_BASE_ALLPASS_2, reverbScale, REVERB_STEREO_SPREAD)
        )

        val applyDynSystem = state.isDynamicSystemEnabled
        val applyBassProt = applyDynSystem && state.dynamicBassProtection
        val bassDynThresh = if (applyBass) 0.42f else 0.56f
        val xBassPct = safe(state.dynamicSystemXBassPercent, 0f).coerceIn(0f, 100f)
        val xClarityPct = safe(state.dynamicSystemXClarityPercent, 0f).coerceIn(0f, 100f)
        val applyXBassShelf = applyDynSystem && xBassPct > 0.5f
        val applyXClarityShelf = applyDynSystem && xClarityPct > 0.5f
        val xBassShelfCoeffs = if (applyXBassShelf) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_SHELF, 90f, sr, gainDb = xBassPct / 100f * 7f, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val xClarityShelfCoeffs = if (applyXClarityShelf) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_SHELF, 6500f, sr, gainDb = xClarityPct / 100f * 6f, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        val applySpeakerOpt = state.isSpeakerOptimizationEnabled
        val speakerHpfCoeffs = if (applySpeakerOpt) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_PASS, 130f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val speakerPresenceCoeffs = if (applySpeakerOpt) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.PEAKING, 2400f, sr, gainDb = 2.6f, q = 1.1f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val speakerAirCoeffs = if (applySpeakerOpt) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_SHELF, 8000f, sr, gainDb = 1.6f, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        // --- Auditory System Protection (Cure crossfeed) ---
        val applyProtection = state.isAuditoryProtectionEnabled
        val protectionMix = when (state.auditoryProtectionLevel) {
            "Slight" -> 0.10f
            "Aggressive" -> 0.24f
            else -> 0.16f
        }
        val protectionDelayMs = when (state.auditoryProtectionLevel) {
            "Slight" -> 0.22f
            "Aggressive" -> 0.45f
            else -> 0.32f
        }
        val protectionDelay = (sr * protectionDelayMs / 1000f).toInt().coerceIn(0, 255)
        val protectionLpfCoeffs = if (applyProtection) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_PASS, 1700f, sr, q = 0.55f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        // --- Master Output Gain & Channel Pan ---
        val safeOutDb = safe(state.outputGainDb, 0f).coerceIn(-12f, 12f)
        val safePan = safe(state.channelPan, 0f).coerceIn(-1f, 1f)
        val outputGain = 10.0f.pow(safeOutDb / 20.0f)
        val outputGainL = (outputGain * (1f - maxOf(0f, safePan))).coerceIn(0f, 4f)
        val outputGainR = (outputGain * (1f + minOf(0f, safePan))).coerceIn(0f, 4f)
        val applyOutputGain = abs(safeOutDb) > 0.01f || abs(safePan) > 0.005f

        val safeLimiterDb = safe(state.limiterThresholdDb, -0.5f)
        val limiterCeil = 10.0f.pow(safeLimiterDb.coerceIn(-6.0f, 0.0f) / 20.0f).coerceAtMost(0.985f)
        val limiterKneeStart = limiterCeil * 0.86f
        val limiterKneeSpan = (limiterCeil - limiterKneeStart).coerceAtLeast(0.02f)
        val invLimiterKnee = 1.0f / limiterKneeSpan

        val safeConvolverWetPct = safe(state.convolverWetPercent)
        val convolverRequested = state.isConvolverEnabled && safeConvolverWetPct > 0.1f
        val convolverWetRatio = (safeConvolverWetPct * 0.01f).coerceIn(0.0f, 1.0f)

        val neutral = !state.isMasterEnabled || (
            !applyPreamp &&
                nonZeroBands == 0 &&
                paramCount == 0 &&
                !applyTube &&
                !applyBass &&
                !applyClarity &&
                !applySurround &&
                !applyDynSystem &&
                !applyAgc &&
                !applyFet &&
                !applyAnalogX &&
                !applySpectrumExt &&
                !diffEffective &&
                !applyHsPlus &&
                !applyReverb &&
                !applyProtection &&
                !applySpeakerOpt &&
                !applyOutputGain &&
                safeLimiterDb >= -0.05f &&
                !convolverRequested
            )

        val compLowC = if (applyDynSystem) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_PASS, 250f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val compMidC = if (applyDynSystem) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.BAND_PASS, 1000f, sr, q = 0.5f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val compHighC = if (applyDynSystem) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_PASS, 4000f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val bassLpfC = if (applyBass) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_PASS, state.bassFrequencyHz.toFloat(), sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val bassHpfC = if (applyBass) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_PASS, 120f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val exciterHpfC = if (applyClarity) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.HIGH_PASS, 3000f, sr, q = 0.707f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val exciterBpfC = if (applyClarity) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.BAND_PASS, 8000f, sr, q = 0.8f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS
        val crossfeedC = if (applyCrossfeed) {
            ObsidianBiquadFilter.computeCoeffs(ObsidianBiquadFilter.Type.LOW_PASS, 700f, sr, q = 0.5f)
        } else ObsidianBiquadFilter.BYPASS_COEFFS

        val needStereoScratch = convolverRequested || applyDynSystem || applyReverb || applyHsPlus ||
            diffEffective || applyCrossfeed || applySurround || applyProtection || applyXBassShelf || applyXClarityShelf ||
            applyOutputGain || applyTube || applyAnalogX || applyAgc || applyFet || applySpeakerOpt

        return CompiledDspSnapshot(
            version = version,
            sampleRate = safeSrInt,
            eqBandCount = bandCount,
            isMasterEnabled = state.isMasterEnabled,
            isEffectivelyNeutral = neutral,
            activeEqCount = nonZeroBands,
            activeEqIndices = activeIndices,
            eqCoeffs = eqCoeffs,
            activeParametricCount = paramCount,
            parametricCoeffs = paramCoeffs,
            compLowCoeffs = compLowC,
            compMidCoeffs = compMidC,
            compHighCoeffs = compHighC,
            bassLpfCoeffs = bassLpfC,
            bassHpfHarmonicsCoeffs = bassHpfC,
            exciterHpfCoeffs = exciterHpfC,
            exciterBpfCoeffs = exciterBpfC,
            crossfeedLpfCoeffs = crossfeedC,
            applyPreamp = applyPreamp,
            preampScale = preampScale,
            applyTube = applyTube,
            tubeDriveMult = tubeDriveMult,
            tubeDry = tubeDry,
            tubeWetNorm = tubeWetNorm,
            applyBass = applyBass,
            bassGain = bassGain,
            applyClarity = applyClarity,
            exciterGain = exciterGain,
            applySurround = applySurround,
            applyCrossfeed = applyCrossfeed,
            widthScale = widthScale,
            widthNorm = widthNorm,
            applyDynSystem = applyDynSystem,
            applyBassProt = applyBassProt,
            bassDynThresh = bassDynThresh,
            limiterCeil = limiterCeil,
            limiterKneeStart = limiterKneeStart,
            limiterKneeSpan = limiterKneeSpan,
            invLimiterKnee = invLimiterKnee,
            convolverRequested = convolverRequested,
            convolverWetRatio = convolverWetRatio,
            applyAgc = applyAgc,
            agcTargetRms = agcTargetRms,
            agcMaxGain = agcMaxGain,
            agcMaxOutput = agcMaxOutput,
            agcAttackCoef = agcAttackCoef,
            agcReleaseCoef = agcReleaseCoef,
            applyFet = applyFet,
            fetLut = fetLut,
            fetAttackCoef = fetAttackCoef,
            fetReleaseCoef = fetReleaseCoef,
            applyAnalogX = applyAnalogX,
            analogXDrive = analogXDrive,
            analogXWet = analogXWet,
            analogXBias = analogXBias,
            analogXNorm = analogXNorm,
            analogXBiasTanh = analogXBiasTanh,
            analogXToneCoeffs = analogXToneCoeffs,
            applySpectrumExt = applySpectrumExt,
            spectrumExtGain = spectrumExtGain,
            specExtHpfCoeffs = specExtHpfCoeffs,
            specExtBpfCoeffs = specExtBpfCoeffs,
            midImageScale = midImageScale,
            haasDelaySamples = haasDelaySamples,
            applyDiffSurround = diffEffective,
            diffSurroundDelay = diffSurroundDelay,
            diffSurroundLevel = diffSurroundLevel,
            applyHsPlus = applyHsPlus,
            hsPlusDelay = hsPlusDelay,
            hsPlusMix = hsPlusMix,
            hsPlusLpfCoeffs = hsPlusLpfCoeffs,
            applyReverb = applyReverb,
            reverbFeedback = reverbFeedback,
            reverbDamp = reverbDamp,
            reverbWet1 = reverbWet1,
            reverbWet2 = reverbWet2,
            reverbDry = reverbDry,
            reverbCombL = combL,
            reverbCombR = combR,
            reverbAllpassL = apL,
            reverbAllpassR = apR,
            applyXBassShelf = applyXBassShelf,
            xBassShelfCoeffs = xBassShelfCoeffs,
            applyXClarityShelf = applyXClarityShelf,
            xClarityShelfCoeffs = xClarityShelfCoeffs,
            applyProtection = applyProtection,
            protectionMix = protectionMix,
            protectionDelay = protectionDelay,
            protectionLpfCoeffs = protectionLpfCoeffs,
            applySpeakerOpt = applySpeakerOpt,
            speakerHpfCoeffs = speakerHpfCoeffs,
            speakerPresenceCoeffs = speakerPresenceCoeffs,
            speakerAirCoeffs = speakerAirCoeffs,
            applyOutputGain = applyOutputGain,
            outputGainL = outputGainL,
            outputGainR = outputGainR,
            needStereoScratch = needStereoScratch
        )
    }
}
