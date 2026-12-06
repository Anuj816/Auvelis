package com.anuj.obsidian.audio.dj

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Real-time 3-band Linkwitz-Riley-style crossover EQ + Trim + RMS/Peak VU meter
 * implemented on Media3's [BaseAudioProcessor].
 *
 * Supports PCM 16-bit, PCM 24-bit (3-byte packed & 24-bit in 32-bit), PCM 32-bit,
 * and PCM 32-bit float formats so hi-res local FLAC/WAV files never throw
 * [AudioProcessor.UnhandledAudioFormatException].
 *
 * Bands:
 * - Low:  < 250 Hz
 * - Mid:  250 Hz .. 4000 Hz (phase-inverted band for LR2 flat unity sum)
 * - High: > 4000 Hz
 */
@UnstableApi
class DjThreeBandEqProcessor : BaseAudioProcessor() {

    @Volatile var lowKill: Boolean = false
    @Volatile var midKill: Boolean = false
    @Volatile var highKill: Boolean = false

    @Volatile var lowGain: Float = 1.0f
    @Volatile var midGain: Float = 1.0f
    @Volatile var highGain: Float = 1.0f
    @Volatile var trimGain: Float = 1.0f

    @Volatile var currentVuLevel: Float = 0.0f
        private set

    private var sampleRate: Int = 44100
    private var channelCount: Int = 2
    private var encoding: Int = C.ENCODING_PCM_16BIT

    // Crossover coefficients (per-channel 2-pole cascaded RC for 12dB/oct slope)
    private var alphaLow: Float = 0.03f
    private var alphaHp250: Float = 0.96f
    private var alphaMidLp: Float = 0.36f
    private var alphaHigh: Float = 0.35f

    private var lp1 = FloatArray(8)
    private var lp2 = FloatArray(8)
    private var hp1 = FloatArray(8)
    private var hp1Prev = FloatArray(8)
    private var hp2 = FloatArray(8)
    private var hp2Prev = FloatArray(8)
    private var midLp1 = FloatArray(8)
    private var midLp2 = FloatArray(8)
    private var highHp1 = FloatArray(8)
    private var highHp1Prev = FloatArray(8)
    private var highHp2 = FloatArray(8)
    private var highHp2Prev = FloatArray(8)

    private var smoothLow = 1.0f
    private var smoothMid = 1.0f
    private var smoothHigh = 1.0f
    private var smoothTrim = 1.0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT &&
            enc != C.ENCODING_PCM_24BIT &&
            enc != C.ENCODING_PCM_32BIT &&
            enc != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        channelCount = inputAudioFormat.channelCount.coerceIn(1, 8)
        encoding = enc

        val dt = 1.0f / sampleRate.toFloat()
        val rcLow = (1.0f / (2.0 * PI * 250.0)).toFloat()
        alphaLow = (dt / (rcLow + dt)).coerceIn(0.001f, 0.99f)
        alphaHp250 = (rcLow / (rcLow + dt)).coerceIn(0.01f, 0.999f)

        val rcHigh = (1.0f / (2.0 * PI * 4000.0)).toFloat()
        alphaHigh = (rcHigh / (rcHigh + dt)).coerceIn(0.01f, 0.99f)
        alphaMidLp = (dt / (rcHigh + dt)).coerceIn(0.01f, 0.99f)

        ensureFilterArrays(channelCount)
        return inputAudioFormat
    }

    private fun ensureFilterArrays(channels: Int) {
        if (lp1.size < channels) {
            lp1 = FloatArray(channels)
            lp2 = FloatArray(channels)
            hp1 = FloatArray(channels)
            hp1Prev = FloatArray(channels)
            hp2 = FloatArray(channels)
            hp2Prev = FloatArray(channels)
            midLp1 = FloatArray(channels)
            midLp2 = FloatArray(channels)
            highHp1 = FloatArray(channels)
            highHp1Prev = FloatArray(channels)
            highHp2 = FloatArray(channels)
            highHp2Prev = FloatArray(channels)
        }
    }

    @Deprecated("Deprecated in BaseAudioProcessor")
    override fun onFlush() {
        clearFilterBuffers()
    }

    private fun clearFilterBuffers() {
        lp1.fill(0f)
        lp2.fill(0f)
        hp1.fill(0f)
        hp1Prev.fill(0f)
        hp2.fill(0f)
        hp2Prev.fill(0f)
        midLp1.fill(0f)
        midLp2.fill(0f)
        highHp1.fill(0f)
        highHp1Prev.fill(0f)
        highHp2.fill(0f)
        highHp2Prev.fill(0f)
        smoothLow = if (lowKill) 0.0f else lowGain.coerceIn(0f, 2f)
        smoothMid = if (midKill) 0.0f else midGain.coerceIn(0f, 2f)
        smoothHigh = if (highKill) 0.0f else highGain.coerceIn(0f, 2f)
        smoothTrim = trimGain.coerceIn(0.0f, 2.0f)
        currentVuLevel = 0f
    }

    override fun onReset() {
        clearFilterBuffers()
        smoothLow = 1.0f
        smoothMid = 1.0f
        smoothHigh = 1.0f
        smoothTrim = 1.0f
    }

    fun setKills(low: Boolean, mid: Boolean, high: Boolean) {
        lowKill = low
        midKill = mid
        highKill = high
    }

    fun setBandGains(low: Float, mid: Float, high: Float) {
        lowGain = low.coerceIn(0f, 2.0f)
        midGain = mid.coerceIn(0f, 2.0f)
        highGain = high.coerceIn(0f, 2.0f)
    }

    private companion object {
        private const val INV_PCM16 = 1.0f / 32768.0f
        private const val INV_PCM24 = 1.0f / 8388608.0f
        private const val INV_PCM32 = 1.0f / 2147483648.0f
        private const val SOFT_KNEE_START = 0.90f
        private const val SOFT_KNEE_HEADROOM = 0.085f
        private const val INV_SOFT_KNEE_HEADROOM = 1.0f / SOFT_KNEE_HEADROOM
    }

    private var wasBypassed = false

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0 || channelCount <= 0) return

        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_24BIT -> 3
            else -> 2
        }
        val bytesPerFrame = bytesPerSample * channelCount
        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) return

        val processableBytes = frameCount * bytesPerFrame
        val totalSamples = frameCount * channelCount

        val outputBuffer = replaceOutputBuffer(processableBytes)
        val endian = inputBuffer.order()
        outputBuffer.order(endian)

        val targetLow = if (lowKill) 0.0f else lowGain.coerceIn(0f, 2f)
        val targetMid = if (midKill) 0.0f else midGain.coerceIn(0f, 2f)
        val targetHigh = if (highKill) 0.0f else highGain.coerceIn(0f, 2f)
        val targetTrim = trimGain.coerceIn(0.0f, 2.0f)

        val isNeutralFlat = !lowKill && !midKill && !highKill &&
            abs(targetLow - 1.0f) < 0.002f &&
            abs(targetMid - 1.0f) < 0.002f &&
            abs(targetHigh - 1.0f) < 0.002f &&
            abs(targetTrim - 1.0f) < 0.002f &&
            abs(smoothLow - 1.0f) < 0.002f &&
            abs(smoothMid - 1.0f) < 0.002f &&
            abs(smoothHigh - 1.0f) < 0.002f &&
            abs(smoothTrim - 1.0f) < 0.002f

        var sumSq = 0.0f
        var sampleCounter = 0

        if (isNeutralFlat) {
            if (!wasBypassed) {
                lp1.fill(0f); lp2.fill(0f)
                hp1.fill(0f); hp1Prev.fill(0f); hp2.fill(0f); hp2Prev.fill(0f)
                midLp1.fill(0f); midLp2.fill(0f)
                highHp1.fill(0f); highHp1Prev.fill(0f); highHp2.fill(0f); highHp2Prev.fill(0f)
                smoothLow = 1.0f; smoothMid = 1.0f; smoothHigh = 1.0f; smoothTrim = 1.0f
                wasBypassed = true
            }
            // Zero-DSP bypass: compute VU RMS directly while passing bit-exact samples through
            when (encoding) {
                C.ENCODING_PCM_FLOAT -> {
                    for (i in 0 until totalSamples) {
                        val x = inputBuffer.getFloat()
                        val safeX = if (x.isFinite()) x else 0f
                        sumSq += safeX * safeX
                        sampleCounter++
                        outputBuffer.putFloat(safeX)
                    }
                }
                C.ENCODING_PCM_24BIT -> {
                    val isLittleEndian = endian == ByteOrder.LITTLE_ENDIAN
                    for (i in 0 until totalSamples) {
                        val b0 = inputBuffer.get()
                        val b1 = inputBuffer.get()
                        val b2 = inputBuffer.get()
                        outputBuffer.put(b0)
                        outputBuffer.put(b1)
                        outputBuffer.put(b2)
                        val i0 = b0.toInt() and 0xFF
                        val i1 = b1.toInt() and 0xFF
                        val i2 = b2.toInt() and 0xFF
                        val raw24 = if (isLittleEndian) {
                            ((i2 shl 24) or (i1 shl 16) or (i0 shl 8)) shr 8
                        } else {
                            ((i0 shl 24) or (i1 shl 16) or (i2 shl 8)) shr 8
                        }
                        val x = raw24 * INV_PCM24
                        sumSq += x * x
                        sampleCounter++
                    }
                }
                C.ENCODING_PCM_32BIT -> {
                    for (i in 0 until totalSamples) {
                        val raw = inputBuffer.getInt()
                        val x = raw.toFloat() * INV_PCM32
                        sumSq += x * x
                        sampleCounter++
                        outputBuffer.putInt(raw)
                    }
                }
                else -> {
                    for (i in 0 until totalSamples) {
                        val raw = inputBuffer.getShort()
                        val x = raw * INV_PCM16
                        sumSq += x * x
                        sampleCounter++
                        outputBuffer.putShort(raw)
                    }
                }
            }
        } else {
            wasBypassed = false
            val chCount = channelCount
            val aLow = alphaLow
            val aHp250 = alphaHp250
            val aMidLp = alphaMidLp
            val aHigh = alphaHigh
            var frameCh = 0

            when (encoding) {
                C.ENCODING_PCM_FLOAT -> {
                    for (i in 0 until totalSamples) {
                        val x = inputBuffer.getFloat()
                        if (frameCh == 0) {
                            smoothLow += 0.02f * (targetLow - smoothLow)
                            smoothMid += 0.02f * (targetMid - smoothMid)
                            smoothHigh += 0.02f * (targetHigh - smoothHigh)
                            smoothTrim += 0.02f * (targetTrim - smoothTrim)
                        }
                        val out = processSample(x, frameCh, aLow, aHp250, aMidLp, aHigh)
                        sumSq += out * out
                        sampleCounter++
                        outputBuffer.putFloat(out)
                        if (++frameCh >= chCount) frameCh = 0
                    }
                }
                C.ENCODING_PCM_24BIT -> {
                    val isLittleEndian = endian == ByteOrder.LITTLE_ENDIAN
                    for (i in 0 until totalSamples) {
                        val b0 = inputBuffer.get().toInt() and 0xFF
                        val b1 = inputBuffer.get().toInt() and 0xFF
                        val b2 = inputBuffer.get().toInt() and 0xFF
                        val raw24 = if (isLittleEndian) {
                            ((b2 shl 24) or (b1 shl 16) or (b0 shl 8)) shr 8
                        } else {
                            ((b0 shl 24) or (b1 shl 16) or (b2 shl 8)) shr 8
                        }
                        val x = raw24 * INV_PCM24
                        if (frameCh == 0) {
                            smoothLow += 0.02f * (targetLow - smoothLow)
                            smoothMid += 0.02f * (targetMid - smoothMid)
                            smoothHigh += 0.02f * (targetHigh - smoothHigh)
                            smoothTrim += 0.02f * (targetTrim - smoothTrim)
                        }
                        val out = processSample(x, frameCh, aLow, aHp250, aMidLp, aHigh)
                        sumSq += out * out
                        sampleCounter++
                        val outInt = (out * 8388607.0f).toInt().coerceIn(-8388608, 8388607)
                        if (isLittleEndian) {
                            outputBuffer.put((outInt and 0xFF).toByte())
                            outputBuffer.put(((outInt ushr 8) and 0xFF).toByte())
                            outputBuffer.put(((outInt ushr 16) and 0xFF).toByte())
                        } else {
                            outputBuffer.put(((outInt ushr 16) and 0xFF).toByte())
                            outputBuffer.put(((outInt ushr 8) and 0xFF).toByte())
                            outputBuffer.put((outInt and 0xFF).toByte())
                        }
                        if (++frameCh >= chCount) frameCh = 0
                    }
                }
                C.ENCODING_PCM_32BIT -> {
                    for (i in 0 until totalSamples) {
                        val x = inputBuffer.getInt().toFloat() * INV_PCM32
                        if (frameCh == 0) {
                            smoothLow += 0.02f * (targetLow - smoothLow)
                            smoothMid += 0.02f * (targetMid - smoothMid)
                            smoothHigh += 0.02f * (targetHigh - smoothHigh)
                            smoothTrim += 0.02f * (targetTrim - smoothTrim)
                        }
                        val out = processSample(x, frameCh, aLow, aHp250, aMidLp, aHigh)
                        sumSq += out * out
                        sampleCounter++
                        val outInt = (out * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                        outputBuffer.putInt(outInt)
                        if (++frameCh >= chCount) frameCh = 0
                    }
                }
                else -> {
                    // ENCODING_PCM_16BIT
                    for (i in 0 until totalSamples) {
                        val x = inputBuffer.getShort() * INV_PCM16
                        if (frameCh == 0) {
                            smoothLow += 0.02f * (targetLow - smoothLow)
                            smoothMid += 0.02f * (targetMid - smoothMid)
                            smoothHigh += 0.02f * (targetHigh - smoothHigh)
                            smoothTrim += 0.02f * (targetTrim - smoothTrim)
                        }
                        val out = processSample(x, frameCh, aLow, aHp250, aMidLp, aHigh)
                        sumSq += out * out
                        sampleCounter++
                        val scaled = (out * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
                        outputBuffer.putShort(scaled)
                        if (++frameCh >= chCount) frameCh = 0
                    }
                }
            }
        }

        if (sampleCounter > 0) {
            val rms = sqrt((sumSq / sampleCounter.toFloat()).coerceAtLeast(0f))
            val normalizedVu = (rms * 1.65f).coerceIn(0.0f, 1.0f)
            currentVuLevel = if (!normalizedVu.isFinite()) {
                0f
            } else if (normalizedVu >= currentVuLevel) {
                normalizedVu
            } else {
                (currentVuLevel * 0.84f + normalizedVu * 0.16f).coerceIn(0.0f, 1.0f)
            }
        }

        outputBuffer.flip()
    }

    private fun flushDenormal(v: Float): Float = if (abs(v) < 1e-18f || !v.isFinite()) 0f else v

    private fun processSample(
        rawX: Float,
        ch: Int,
        aLow: Float,
        aHp250: Float,
        aMidLp: Float,
        aHigh: Float
    ): Float {
        val x = if (rawX.isFinite()) rawX.coerceIn(-4.0f, 4.0f) else 0f

        // Low band: 2-pole LP at 250 Hz
        val l1 = flushDenormal(lp1[ch] + aLow * (x - lp1[ch]))
        lp1[ch] = l1
        val low = flushDenormal(lp2[ch] + aLow * (l1 - lp2[ch]))
        lp2[ch] = low

        // Mid+High carrier: 2-pole HP at 250 Hz
        val u1 = flushDenormal(aHp250 * (hp1[ch] + x - hp1Prev[ch]))
        hp1Prev[ch] = x
        hp1[ch] = u1
        val above250 = flushDenormal(aHp250 * (hp2[ch] + u1 - hp2Prev[ch]))
        hp2Prev[ch] = u1
        hp2[ch] = above250

        // Mid band: 2-pole LP at 4000 Hz on >250 Hz carrier (inverted polarity for LR2 flat sum)
        val m1 = flushDenormal(midLp1[ch] + aMidLp * (above250 - midLp1[ch]))
        midLp1[ch] = m1
        val mid = flushDenormal(midLp2[ch] + aMidLp * (m1 - midLp2[ch]))
        midLp2[ch] = mid

        // High band: 2-pole HP at 4000 Hz on >250 Hz carrier
        val h1 = flushDenormal(aHigh * (highHp1[ch] + above250 - highHp1Prev[ch]))
        highHp1Prev[ch] = above250
        highHp1[ch] = h1
        val high = flushDenormal(aHigh * (highHp2[ch] + h1 - highHp2Prev[ch]))
        highHp2Prev[ch] = h1
        highHp2[ch] = high

        val mixed = ((low * smoothLow) - (mid * smoothMid) + (high * smoothHigh)) * smoothTrim
        val limited = softLimit(mixed)
        return if (limited.isFinite()) limited else 0f
    }

    /**
     * C1-continuous soft-knee limiter (zero step discontinuity at knee boundary,
     * eliminating audible clicks/crackles on boosted DJ EQ peaks).
     */
    private fun softLimit(x: Float): Float {
        if (!x.isFinite()) return 0f
        val ax = abs(x)
        if (ax <= SOFT_KNEE_START) return x
        val excess = (ax - SOFT_KNEE_START) * INV_SOFT_KNEE_HEADROOM
        val compressed = if (excess >= 3.0f) {
            1.0f
        } else {
            val e2 = excess * excess
            (excess * (27.0f + e2)) / (27.0f + 9.0f * e2)
        }
        val mag = (SOFT_KNEE_START + SOFT_KNEE_HEADROOM * compressed).coerceAtMost(0.995f)
        return if (x >= 0f) mag else -mag
    }
}
