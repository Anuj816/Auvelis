package com.anuj.obsidian.ui.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin 64-bit double-precision Direct Form II Transposed Biquad Filter.
 * Eliminates floating-point quantization noise and phase drift at low sub-bass frequencies.
 * Supports off-audio-thread immutable coefficient precomputation via [Coeffs] so the real-time
 * audio thread never executes trigonometric or logarithmic math.
 */
class ObsidianBiquadFilter {

    enum class Type {
        PEAKING,
        LOW_SHELF,
        HIGH_SHELF,
        LOW_PASS,
        HIGH_PASS,
        BAND_PASS
    }

    /**
     * Immutable precomputed biquad coefficients suitable for lock-free snapshot publication.
     */
    data class Coeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
        val isEnabled: Boolean
    )

    private var b0: Double = 1.0
    private var b1: Double = 0.0
    private var b2: Double = 0.0
    private var a1: Double = 0.0
    private var a2: Double = 0.0

    // Stereo delay lines (Left & Right)
    private var z1L: Double = 0.0
    private var z2L: Double = 0.0
    private var z1R: Double = 0.0
    private var z2R: Double = 0.0

    var isEnabled: Boolean = true

    fun reset() {
        z1L = 0.0
        z2L = 0.0
        z1R = 0.0
        z2R = 0.0
    }

    /**
     * Applies precomputed coefficients on the audio thread in O(1) with zero trig,
     * preserving existing delay lines for click-free live EQ changes.
     */
    fun applyCoeffs(coeffs: Coeffs) {
        if (!coeffs.isEnabled) {
            setBypass()
            return
        }
        if (!isEnabled) {
            reset()
        }
        b0 = coeffs.b0
        b1 = coeffs.b1
        b2 = coeffs.b2
        a1 = coeffs.a1
        a2 = coeffs.a2
        isEnabled = true
    }

    fun setBypass() {
        b0 = 1.0
        b1 = 0.0
        b2 = 0.0
        a1 = 0.0
        a2 = 0.0
        reset()
        isEnabled = false
    }

    fun configure(
        type: Type,
        centerFreqHz: Float,
        sampleRate: Float,
        gainDb: Float = 0.0f,
        q: Float = 0.707f
    ) {
        val coeffs = computeCoeffs(
            type = type,
            centerFreqHz = centerFreqHz,
            sampleRate = sampleRate,
            gainDb = gainDb,
            q = q
        )
        applyCoeffs(coeffs)
    }

    /**
     * Register-pinned stereo block processor.
     * Hoists coefficients and delay lines into local stack variables for the entire buffer
     * and flushes subnormal/non-finite states once per block instead of 4 branches per sample.
     */
    fun processStereoBlock(left: FloatArray, right: FloatArray, frameCount: Int) {
        if (!isEnabled || frameCount <= 0) return
        val lb0 = b0
        val lb1 = b1
        val lb2 = b2
        val la1 = a1
        val la2 = a2
        var lz1L = z1L
        var lz2L = z2L
        var lz1R = z1R
        var lz2R = z2R

        var i = 0
        while (i < frameCount) {
            val inL = left[i].toDouble()
            val outL = lb0 * inL + lz1L
            lz1L = lb1 * inL - la1 * outL + lz2L
            lz2L = lb2 * inL - la2 * outL
            left[i] = outL.toFloat()

            val inR = right[i].toDouble()
            val outR = lb0 * inR + lz1R
            lz1R = lb1 * inR - la1 * outR + lz2R
            lz2R = lb2 * inR - la2 * outR
            right[i] = outR.toFloat()

            i++
        }

        z1L = if (!lz1L.isFinite() || abs(lz1L) < 1e-24) 0.0 else lz1L
        z2L = if (!lz2L.isFinite() || abs(lz2L) < 1e-24) 0.0 else lz2L
        z1R = if (!lz1R.isFinite() || abs(lz1R) < 1e-24) 0.0 else lz1R
        z2R = if (!lz2R.isFinite() || abs(lz2R) < 1e-24) 0.0 else lz2R
    }

    /**
     * Register-pinned mono block processor (Left channel state).
     */
    fun processMonoBlock(mono: FloatArray, frameCount: Int) {
        if (!isEnabled || frameCount <= 0) return
        val lb0 = b0
        val lb1 = b1
        val lb2 = b2
        val la1 = a1
        val la2 = a2
        var lz1L = z1L
        var lz2L = z2L

        var i = 0
        while (i < frameCount) {
            val inL = mono[i].toDouble()
            val outL = lb0 * inL + lz1L
            lz1L = lb1 * inL - la1 * outL + lz2L
            lz2L = lb2 * inL - la2 * outL
            mono[i] = outL.toFloat()
            i++
        }

        z1L = if (!lz1L.isFinite() || abs(lz1L) < 1e-24) 0.0 else lz1L
        z2L = if (!lz2L.isFinite() || abs(lz2L) < 1e-24) 0.0 else lz2L
    }

    /**
     * Fast hot-path Left processor for pre-filtered active bands on already finite-sanitized samples.
     */
    fun processLeftActive(x: Float): Float {
        val input = x.toDouble()
        val out = b0 * input + z1L
        val nextZ1 = b1 * input - a1 * out + z2L
        val nextZ2 = b2 * input - a2 * out
        z1L = if (abs(nextZ1) < 1e-24) 0.0 else nextZ1
        z2L = if (abs(nextZ2) < 1e-24) 0.0 else nextZ2
        return out.toFloat()
    }

    /**
     * Fast hot-path Right processor for pre-filtered active bands on already finite-sanitized samples.
     */
    fun processRightActive(x: Float): Float {
        val input = x.toDouble()
        val out = b0 * input + z1R
        val nextZ1 = b1 * input - a1 * out + z2R
        val nextZ2 = b2 * input - a2 * out
        z1R = if (abs(nextZ1) < 1e-24) 0.0 else nextZ1
        z2R = if (abs(nextZ2) < 1e-24) 0.0 else nextZ2
        return out.toFloat()
    }

    fun processLeft(x: Float): Float {
        if (!isEnabled) return x
        val input = if (x.isFinite()) x.toDouble() else 0.0
        val out = b0 * input + z1L
        val nextZ1 = b1 * input - a1 * out + z2L
        val nextZ2 = b2 * input - a2 * out
        z1L = if (abs(nextZ1) < 1e-24) 0.0 else nextZ1
        z2L = if (abs(nextZ2) < 1e-24) 0.0 else nextZ2
        return out.toFloat()
    }

    fun processRight(x: Float): Float {
        if (!isEnabled) return x
        val input = if (x.isFinite()) x.toDouble() else 0.0
        val out = b0 * input + z1R
        val nextZ1 = b1 * input - a1 * out + z2R
        val nextZ2 = b2 * input - a2 * out
        z1R = if (abs(nextZ1) < 1e-24) 0.0 else nextZ1
        z2R = if (abs(nextZ2) < 1e-24) 0.0 else nextZ2
        return out.toFloat()
    }

    companion object {
        val BYPASS_COEFFS = Coeffs(1.0, 0.0, 0.0, 0.0, 0.0, false)

        fun computeCoeffs(
            type: Type,
            centerFreqHz: Float,
            sampleRate: Float,
            gainDb: Float = 0.0f,
            q: Float = 0.707f
        ): Coeffs {
            if (!sampleRate.isFinite() || sampleRate <= 0f || !centerFreqHz.isFinite()) {
                return BYPASS_COEFFS
            }
            val sr = sampleRate.toDouble()
            val maxFreq = sr * 0.48
            if (maxFreq <= 15.0) {
                return BYPASS_COEFFS
            }
            val safeFreq = centerFreqHz.toDouble().coerceIn(15.0, maxFreq)
            val safeGain = if (gainDb.isFinite()) gainDb.toDouble().coerceIn(-24.0, 24.0) else 0.0
            val safeQ = if (q.isFinite()) q.toDouble().coerceIn(0.1, 20.0) else 0.707

            val omega = 2.0 * PI * safeFreq / sr
            val sinW = sin(omega)
            val cosW = cos(omega)

            return when (type) {
                Type.PEAKING -> {
                    if (abs(safeGain) <= 0.01) return BYPASS_COEFFS
                    val a = 10.0.pow(safeGain / 40.0)
                    val alpha = sinW / (2.0 * safeQ)
                    normalize(
                        rawB0 = 1.0 + alpha * a,
                        rawB1 = -2.0 * cosW,
                        rawB2 = 1.0 - alpha * a,
                        rawA0 = 1.0 + alpha / a,
                        rawA1 = -2.0 * cosW,
                        rawA2 = 1.0 - alpha / a
                    )
                }
                Type.LOW_SHELF -> {
                    if (abs(safeGain) <= 0.01) return BYPASS_COEFFS
                    val a = 10.0.pow(safeGain / 40.0)
                    val alpha = sinW / (2.0 * safeQ)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    normalize(
                        rawB0 = a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha),
                        rawB1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW),
                        rawB2 = a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha),
                        rawA0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha,
                        rawA1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW),
                        rawA2 = (a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha
                    )
                }
                Type.HIGH_SHELF -> {
                    if (abs(safeGain) <= 0.01) return BYPASS_COEFFS
                    val a = 10.0.pow(safeGain / 40.0)
                    val alpha = sinW / (2.0 * safeQ)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    normalize(
                        rawB0 = a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha),
                        rawB1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW),
                        rawB2 = a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha),
                        rawA0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha,
                        rawA1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW),
                        rawA2 = (a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha
                    )
                }
                Type.LOW_PASS -> {
                    val alpha = sinW / (2.0 * safeQ)
                    normalize(
                        rawB0 = (1.0 - cosW) / 2.0,
                        rawB1 = 1.0 - cosW,
                        rawB2 = (1.0 - cosW) / 2.0,
                        rawA0 = 1.0 + alpha,
                        rawA1 = -2.0 * cosW,
                        rawA2 = 1.0 - alpha
                    )
                }
                Type.HIGH_PASS -> {
                    val alpha = sinW / (2.0 * safeQ)
                    normalize(
                        rawB0 = (1.0 + cosW) / 2.0,
                        rawB1 = -(1.0 + cosW),
                        rawB2 = (1.0 + cosW) / 2.0,
                        rawA0 = 1.0 + alpha,
                        rawA1 = -2.0 * cosW,
                        rawA2 = 1.0 - alpha
                    )
                }
                Type.BAND_PASS -> {
                    val alpha = sinW / (2.0 * safeQ)
                    normalize(
                        rawB0 = alpha,
                        rawB1 = 0.0,
                        rawB2 = -alpha,
                        rawA0 = 1.0 + alpha,
                        rawA1 = -2.0 * cosW,
                        rawA2 = 1.0 - alpha
                    )
                }
            }
        }

        private fun normalize(
            rawB0: Double,
            rawB1: Double,
            rawB2: Double,
            rawA0: Double,
            rawA1: Double,
            rawA2: Double
        ): Coeffs {
            if (abs(rawA0) < 1e-12 || !rawA0.isFinite()) return BYPASS_COEFFS
            val invA0 = 1.0 / rawA0
            val b0 = rawB0 * invA0
            val b1 = rawB1 * invA0
            val b2 = rawB2 * invA0
            val a1 = rawA1 * invA0
            val a2 = rawA2 * invA0
            if (!b0.isFinite() || !b1.isFinite() || !b2.isFinite() || !a1.isFinite() || !a2.isFinite()) {
                return BYPASS_COEFFS
            }
            return Coeffs(b0, b1, b2, a1, a2, true)
        }
    }
}
