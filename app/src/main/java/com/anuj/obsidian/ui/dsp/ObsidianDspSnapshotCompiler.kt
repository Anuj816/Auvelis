package com.anuj.obsidian.ui.dsp

import com.anuj.obsidian.data.model.OBSIDIAN_DDC_PROFILES
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricFilterType
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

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
    val convolverWetRatio: Float
)

/**
 * Off-audio-thread DSP snapshot compiler. Computes all trigonometric biquad coefficients
 * and scalar stage parameters into an immutable [CompiledDspSnapshot] so ExoPlayer's
 * real-time audio thread performs zero trig/log math and zero allocations.
 */
internal object ObsidianDspSnapshotCompiler {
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
            val totalGain = (userGain + ddcGain).coerceIn(-15.0f, 15.0f)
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

        val safePreampDb = if (state.preampGainDb.isFinite()) state.preampGainDb.coerceIn(-24.0f, 24.0f) else 0.0f
        val applyPreamp = abs(safePreampDb) > 0.01f
        val preampScale = if (applyPreamp) 10.0f.pow(safePreampDb / 20.0f) else 1.0f

        val safeTubeDrivePct = if (state.tubeDrivePercent.isFinite()) state.tubeDrivePercent else 0.0f
        val applyTube = state.isTubeEnabled
        val tubeDrive = (safeTubeDrivePct / 100.0f).coerceIn(0.0f, 1.0f)
        val tubeDriveMult = 1.0f + tubeDrive * 2.5f
        val tubeWet = tubeDrive * 0.7f
        val tubeDry = 1.0f - tubeWet
        val tubeWetNorm = (1.0f / (1.0f + tubeDrive * 0.5f)) * tubeWet

        val safeBassGainDb = if (state.bassGainDb.isFinite()) state.bassGainDb else 0.0f
        val applyBass = state.isBassEnabled && safeBassGainDb > 0.1f
        val bassGain = (safeBassGainDb / 18.0f).coerceIn(0.0f, 1.0f) * 0.5f

        val safeClarityGainDb = if (state.clarityGainDb.isFinite()) state.clarityGainDb else 0.0f
        val applyClarity = state.isClarityEnabled && safeClarityGainDb > 0.1f
        val exciterGain = (safeClarityGainDb / 14.0f).coerceIn(0.0f, 1.0f) * 0.4f

        val safeHaasDelayMs = if (state.haasDelayMs.isFinite()) state.haasDelayMs else 0.0f
        val applySurround = state.isFieldSurroundEnabled
        val applyCrossfeed = applySurround && safeHaasDelayMs > 1.0f
        val safeSurroundWidthPct = if (state.surroundWidthPercent.isFinite()) state.surroundWidthPercent else 100.0f
        val widthScale = (safeSurroundWidthPct / 100.0f).coerceIn(0.0f, 2.0f)
        val widthNorm = if (widthScale > 1.0f) 1.0f / (1.0f + (widthScale - 1.0f) * 0.35f) else 1.0f

        val applyDynSystem = state.isDynamicSystemEnabled
        val applyBassProt = applyDynSystem && state.dynamicBassProtection
        val bassDynThresh = if (applyBass) 0.42f else 0.56f

        val safeLimiterDb = if (state.limiterThresholdDb.isFinite()) state.limiterThresholdDb else -0.5f
        val limiterCeil = 10.0f.pow(safeLimiterDb.coerceIn(-6.0f, 0.0f) / 20.0f).coerceAtMost(0.985f)
        val limiterKneeStart = limiterCeil * 0.86f
        val limiterKneeSpan = (limiterCeil - limiterKneeStart).coerceAtLeast(0.02f)
        val invLimiterKnee = 1.0f / limiterKneeSpan

        val safeConvolverWetPct = if (state.convolverWetPercent.isFinite()) state.convolverWetPercent else 0.0f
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
            convolverWetRatio = convolverWetRatio
        )
    }
}
