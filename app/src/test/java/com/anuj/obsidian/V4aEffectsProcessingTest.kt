package com.anuj.obsidian

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end proof that every V4A FX card actually reaches the PCM processor:
 * enabling one effect must measurably change the buffer, while the same state with only
 * that effect switched off must stay bit-exact on the processor's neutral bypass path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class V4aEffectsProcessingTest {

    private val sampleRate = 48_000

    // Long enough for every delay-based stage (Differential Surround 18 ms = 864 samples, Haas 14 ms)
    // to produce output inside the first buffer.
    private val frameCount = 2048

    /** Master on, every module off: the processor must take its bit-transparent bypass path. */
    private fun neutralState() = ObsidianDspState(
        isMasterEnabled = true,
        isDdcEnabled = false,
        isEqEnabled = false,
        eqGains = List(10) { 0f },
        isParametricEqEnabled = false,
        isBassEnabled = false,
        isClarityEnabled = false,
        isTubeEnabled = false,
        isConvolverEnabled = false,
        isFieldSurroundEnabled = false,
        isDynamicSystemEnabled = false,
        limiterThresholdDb = 0f
    )

    private fun leftSample(i: Int): Float {
        val t = i.toDouble() / sampleRate
        return (0.040 * sin(2 * PI * 60.0 * t) +
            0.030 * sin(2 * PI * 1000.0 * t) +
            0.040 * sin(2 * PI * 8000.0 * t)).toFloat()
    }

    private fun rightSample(i: Int): Float {
        val t = i.toDouble() / sampleRate
        return (0.040 * sin(2 * PI * 80.0 * t) +
            0.030 * sin(2 * PI * 1500.0 * t) +
            0.040 * sin(2 * PI * 6000.0 * t)).toFloat()
    }

    private fun buildInput(encoding: Int): ByteBuffer {
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_24BIT -> 3
            else -> 2
        }
        val buffer = ByteBuffer.allocateDirect(frameCount * 2 * bytesPerSample).order(ByteOrder.nativeOrder())
        val littleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        for (i in 0 until frameCount) {
            putSample(buffer, leftSample(i), encoding, littleEndian)
            putSample(buffer, rightSample(i), encoding, littleEndian)
        }
        buffer.flip()
        return buffer
    }

    private fun putSample(buffer: ByteBuffer, value: Float, encoding: Int, littleEndian: Boolean) {
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> buffer.putFloat(value)
            C.ENCODING_PCM_32BIT -> buffer.putInt((value.toDouble() * Int.MAX_VALUE).toInt())
            C.ENCODING_PCM_24BIT -> {
                val s = (value * 8388607f).toInt()
                if (littleEndian) {
                    buffer.put((s and 0xFF).toByte())
                    buffer.put((s shr 8 and 0xFF).toByte())
                    buffer.put((s shr 16 and 0xFF).toByte())
                } else {
                    buffer.put((s shr 16 and 0xFF).toByte())
                    buffer.put((s shr 8 and 0xFF).toByte())
                    buffer.put((s and 0xFF).toByte())
                }
            }
            else -> buffer.putShort((value * 32767f).toInt().toShort())
        }
    }

    private fun processBytes(state: ObsidianDspState, encoding: Int = C.ENCODING_PCM_FLOAT): ByteArray {
        val processor = ObsidianPcmDspAudioProcessor()
        processor.updateState(state)
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, encoding))
        processor.flush()
        processor.queueInput(buildInput(encoding))
        val output = processor.output
        return ByteArray(output.remaining()).also { output.get(it) }
    }

    private fun processSamples(state: ObsidianDspState): FloatArray {
        val bytes = processBytes(state)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        return FloatArray(bytes.size / 4) { buffer.getFloat() }
    }

    private data class EffectCase(
        val name: String,
        val enabled: (ObsidianDspState) -> ObsidianDspState,
        val disabled: (ObsidianDspState) -> ObsidianDspState
    )

    @Test
    fun `every V4A effect changes the PCM when enabled and is bit-exact bypass when disabled`() {
        val bypass = processSamples(neutralState())
        val cases = listOf(
            EffectCase(
                "PLAYBACK GAIN CONTROL (AGC)",
                enabled = {
                    it.copy(
                        isPlaybackGainEnabled = true,
                        playbackGainStrength = "Aggressive",
                        playbackGainMaxMult = 4f,
                        playbackGainMaxOutputDb = -0.5f
                    )
                },
                disabled = { it.copy(isPlaybackGainEnabled = false) }
            ),
            EffectCase(
                "FET COMPRESSOR",
                enabled = {
                    it.copy(
                        isFetCompressorEnabled = true,
                        fetThresholdDb = -24f,
                        fetRatio = 6f,
                        fetKneeDb = 6f,
                        fetAttackMs = 5f,
                        fetReleaseMs = 120f,
                        fetGainDb = 3f,
                        fetAutoGain = true
                    )
                },
                disabled = { it.copy(isFetCompressorEnabled = false) }
            ),
            EffectCase(
                "SPECTRUM EXTENSION",
                enabled = { it.copy(isSpectrumExtensionEnabled = true, spectrumExtensionPercent = 100f) },
                disabled = { it.copy(isSpectrumExtensionEnabled = false) }
            ),
            EffectCase(
                "FIELD SURROUND IMAGE",
                enabled = {
                    it.copy(
                        isFieldSurroundEnabled = true,
                        fieldSurroundMode = "Extreme",
                        fieldMidImagePercent = 100f,
                        surroundWidthPercent = 160f
                    )
                },
                disabled = { it.copy(isFieldSurroundEnabled = false) }
            ),
            EffectCase(
                "DIFFERENTIAL SURROUND",
                enabled = {
                    it.copy(
                        isDifferentialSurroundEnabled = true,
                        differentialSurroundDelayMs = 18f,
                        differentialSurroundLevelPercent = 100f
                    )
                },
                disabled = { it.copy(isDifferentialSurroundEnabled = false) }
            ),
            EffectCase(
                "HEADPHONE SURROUND+",
                enabled = { it.copy(isHeadphoneSurroundPlusEnabled = true, headphoneSurroundPlusLevel = 3) },
                disabled = { it.copy(isHeadphoneSurroundPlusEnabled = false) }
            ),
            EffectCase(
                "REVERBERATION",
                enabled = {
                    it.copy(
                        isReverbEnabled = true,
                        reverbRoomSizePercent = 80f,
                        reverbSoundFieldPercent = 70f,
                        reverbDampingPercent = 30f,
                        reverbWetPercent = 60f,
                        reverbDryPercent = 70f
                    )
                },
                disabled = { it.copy(isReverbEnabled = false) }
            ),
            EffectCase(
                "DYNAMIC SYSTEM+ (XBASS)",
                enabled = { it.copy(isDynamicSystemEnabled = true, dynamicSystemXBassPercent = 100f) },
                disabled = { it.copy(isDynamicSystemEnabled = false) }
            ),
            EffectCase(
                "DYNAMIC SYSTEM+ (XCLARITY)",
                enabled = { it.copy(isDynamicSystemEnabled = true, dynamicSystemXClarityPercent = 100f) },
                disabled = { it.copy(isDynamicSystemEnabled = false) }
            ),
            EffectCase(
                "ANALOG-X",
                enabled = {
                    it.copy(
                        isAnalogXEnabled = true,
                        analogXMode = "FET Drive",
                        analogXLevelPercent = 80f,
                        analogXTonePercent = 40f
                    )
                },
                disabled = { it.copy(isAnalogXEnabled = false) }
            ),
            EffectCase(
                "AUDITORY SYSTEM PROTECTION",
                enabled = { it.copy(isAuditoryProtectionEnabled = true, auditoryProtectionLevel = "Aggressive") },
                disabled = { it.copy(isAuditoryProtectionEnabled = false) }
            ),
            EffectCase(
                "SPEAKER OPTIMIZATION",
                enabled = { it.copy(isSpeakerOptimizationEnabled = true) },
                disabled = { it.copy(isSpeakerOptimizationEnabled = false) }
            ),
            EffectCase(
                "MASTER OUTPUT GAIN",
                enabled = { it.copy(outputGainDb = 6f) },
                disabled = { it.copy(outputGainDb = 0f) }
            ),
            EffectCase(
                "MASTER CHANNEL PAN",
                enabled = { it.copy(channelPan = 0.8f) },
                disabled = { it.copy(channelPan = 0f) }
            )
        )

        for (case in cases) {
            val onState = case.enabled(neutralState())
            val on = processSamples(onState)
            val maxDiff = on.indices.maxOf { abs(on[it] - bypass[it]) }
            assertTrue(
                "${case.name} must measurably change the PCM buffer when enabled (maxDiff=$maxDiff)",
                maxDiff > 1e-3f
            )
            val off = processSamples(case.disabled(onState))
            assertArrayEquals(
                "${case.name} must be bit-exact neutral bypass when disabled",
                bypass,
                off,
                0f
            )
        }
    }

    @Test
    fun `Analog-X processes float 16 24 and 32-bit PCM and stays bit-exact when disabled`() {
        val analogX = neutralState().copy(
            isAnalogXEnabled = true,
            analogXMode = "FET Drive",
            analogXLevelPercent = 80f,
            analogXTonePercent = 40f
        )
        for (encoding in listOf(
            C.ENCODING_PCM_FLOAT,
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT
        )) {
            val bypassBytes = processBytes(neutralState(), encoding)
            val disabledBytes = processBytes(analogX.copy(isAnalogXEnabled = false), encoding)
            assertArrayEquals(
                "Disabled Analog-X must stay bit-exact for encoding $encoding",
                bypassBytes,
                disabledBytes
            )
            val effectBytes = processBytes(analogX, encoding)
            assertFalse(
                "Analog-X must modify audio for encoding $encoding",
                bypassBytes.contentEquals(effectBytes)
            )
        }
    }
}
