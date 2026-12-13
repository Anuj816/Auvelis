package com.anuj.obsidian.ui.dsp

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * Standard Time-Domain FIR Ring-Buffer Convolution Reverb Engine for User Impulse Responses (.wav).
 * 
 * Allows loading custom impulse response (.wav) files from device storage or bundled presets,
 * parsing raw PCM audio samples from the WAV header, and executing convolution processing.
 */
class ObsidianConvolutionEngine {
    private companion object {
        private const val TAG = "ObsidianConvolver"
        private const val MAX_IR_SAMPLES = 22050
        private const val MAX_IR_FILE_SIZE = 10 * 1024 * 1024L
        private const val HISTORY_SIZE = 32768 // Power of 2 for bitmask wrapping
        private const val HISTORY_MASK = HISTORY_SIZE - 1
        private const val MAX_SPARSE_TAPS = 48
        private val COMB_DELAYS_L = intArrayOf(1116, 1356, 1491, 1617)
        private val COMB_DELAYS_R = intArrayOf(1139, 1379, 1514, 1640)
        private const val INV_PCM16 = 1.0f / 32768.0f
        private const val INV_PCM24 = 1.0f / 8388608.0f
        private const val INV_PCM32 = 1.0f / 2147483648.0f
    }

    private var irL = FloatArray(0)
    private var irR = FloatArray(0)
    private var irLength = 0

    private class IrSnapshot(
        val tapOffsets: IntArray,
        val tapGainsL: FloatArray,
        val tapGainsR: FloatArray,
        val activeTapCount: Int,
        val combFeedback: Float,
        val tailMixGain: Float
    )

    @Volatile
    private var activeIrSnapshot = IrSnapshot(
        tapOffsets = IntArray(0),
        tapGainsL = FloatArray(0),
        tapGainsR = FloatArray(0),
        activeTapCount = 0,
        combFeedback = 0.72f,
        tailMixGain = 0.25f
    )
    private val commitLock = Any()
    private val irVersion = AtomicLong(0L)
    private var appliedIrVersion: Long = 0L

    // Fast calibrated diffuse late-tail comb resonators (owned exclusively by audio thread)
    private val historyL = FloatArray(HISTORY_SIZE)
    private val historyR = FloatArray(HISTORY_SIZE)
    private val combStateL = Array(4) { FloatArray(1700) }
    private val combStateR = Array(4) { FloatArray(1700) }
    private val combIdxL = IntArray(4)
    private val combIdxR = IntArray(4)
    private val combLpL = FloatArray(4)
    private val combLpR = FloatArray(4)
    private var writeIndex = 0
    private var smoothedWetRatio = 0.0f

    @Volatile
    var isLoaded = false
        private set

    fun reset() {
        historyL.fill(0f)
        historyR.fill(0f)
        for (i in 0 until 4) {
            combStateL[i].fill(0f)
            combStateR[i].fill(0f)
        }
        combIdxL.fill(0)
        combIdxR.fill(0)
        combLpL.fill(0f)
        combLpR.fill(0f)
        writeIndex = 0
        smoothedWetRatio = 0.0f
    }

    /**
     * Loads a user-supplied impulse response file (.wav) from path or content URI.
     */
    fun loadImpulseFromUri(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                parseWavStream(inputStream)
            } ?: false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load user IR from URI: ${e.message}", e)
            false
        }
    }

    /**
     * Loads an impulse response file from local file path.
     */
    fun loadImpulseFromFile(filePath: String): Boolean {
        return try {
            val file = java.io.File(filePath)
            if (!file.exists()) return false
            file.inputStream().use { inputStream ->
                parseWavStream(inputStream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load user IR from path: ${e.message}", e)
            false
        }
    }

    /**
     * Generates a synthetic acoustic room impulse response if no user WAV file is loaded.
     */
    fun generateSyntheticImpulse(decayTimeMs: Int = 800, sampleRate: Int = 44100) {
        val safeRate = sampleRate.coerceIn(8000, 192000)
        val numSamples = ((decayTimeMs / 1000.0f) * safeRate).toInt().coerceIn(1000, MAX_IR_SAMPLES)
        val l = FloatArray(numSamples)
        val r = FloatArray(numSamples)
        val random = java.util.Random(42)

        val decayFactor = -6.9078f / numSamples

        for (i in 0 until numSamples) {
            val envelope = kotlin.math.exp((decayFactor * i).toDouble()).toFloat()
            val noiseL = (random.nextFloat() * 2.0f - 1.0f) * envelope
            val noiseR = (random.nextFloat() * 2.0f - 1.0f) * envelope

            if (i == 0) {
                l[i] = 1.0f
                r[i] = 1.0f
            } else if (i < 800 && i % 120 == 0) {
                l[i] = noiseL * 0.8f
                r[i] = noiseR * 0.8f
            } else {
                l[i] = noiseL * 0.35f
                r[i] = noiseR * 0.35f
            }
        }

        commitImpulseResponse(l, r, numSamples)
    }

    private fun commitImpulseResponse(l: FloatArray, r: FloatArray, count: Int) {
        synchronized(commitLock) {
            irL = l
            irR = r
            irLength = count

            // Select up to MAX_SPARSE_TAPS representative peak taps across segments of the early IR
            val earlyWindow = count.coerceAtMost(8192)
            val step = (earlyWindow / MAX_SPARSE_TAPS).coerceAtLeast(1)
            val offsets = IntArray(MAX_SPARSE_TAPS)
            val gainsL = FloatArray(MAX_SPARSE_TAPS)
            val gainsR = FloatArray(MAX_SPARSE_TAPS)
            var tapCount = 0
            var idx = 0
            var totalEnergy = 0f

            while (idx < earlyWindow && tapCount < MAX_SPARSE_TAPS) {
                val segEnd = (idx + step).coerceAtMost(earlyWindow)
                var bestIdx = idx
                var bestMag = -1f
                var segEnergyL = 0f
                var segEnergyR = 0f

                for (s in idx until segEnd) {
                    val mL = kotlin.math.abs(l[s])
                    val mR = kotlin.math.abs(r[s])
                    segEnergyL += l[s]
                    segEnergyR += r[s]
                    val m = mL + mR
                    if (m > bestMag) {
                        bestMag = m
                        bestIdx = s
                    }
                }

                val normDiv = kotlin.math.sqrt(step.toFloat()).coerceAtLeast(1f)
                val gainL = (l[bestIdx] * 0.65f + (segEnergyL / normDiv) * 0.35f) / kotlin.math.sqrt(MAX_SPARSE_TAPS.toFloat())
                val gainR = (r[bestIdx] * 0.65f + (segEnergyR / normDiv) * 0.35f) / kotlin.math.sqrt(MAX_SPARSE_TAPS.toFloat())

                offsets[tapCount] = bestIdx
                gainsL[tapCount] = gainL
                gainsR[tapCount] = gainR
                totalEnergy += kotlin.math.abs(gainL) + kotlin.math.abs(gainR)
                tapCount++
                idx = segEnd
            }

            // Calibrate diffuse late tail decay from IR length & energy
            var lateEnergy = 0.0
            val tailStart = count / 4
            if (tailStart < count) {
                for (s in tailStart until count step 16) {
                    lateEnergy += (kotlin.math.abs(l[s]) + kotlin.math.abs(r[s])) * 0.5
                }
                lateEnergy /= ((count - tailStart) / 16.0).coerceAtLeast(1.0)
            }
            val lengthRatio = (count.toFloat() / MAX_IR_SAMPLES.toFloat()).coerceIn(0.05f, 1.0f)
            val newFeedback = (0.58f + lengthRatio * 0.24f + (lateEnergy.toFloat() * 0.15f)).coerceIn(0.55f, 0.85f)
            val newTailMix = if (totalEnergy > 0.001f) (0.20f + lateEnergy.toFloat() * 0.35f).coerceIn(0.12f, 0.45f) else 0.18f

            activeIrSnapshot = IrSnapshot(
                tapOffsets = offsets,
                tapGainsL = gainsL,
                tapGainsR = gainsR,
                activeTapCount = tapCount,
                combFeedback = newFeedback,
                tailMixGain = newTailMix
            )
            irVersion.incrementAndGet()
            isLoaded = true
        }
    }

    private fun parseWavStream(rawStream: InputStream): Boolean {
        val inputStream = if (rawStream is java.io.BufferedInputStream) {
            rawStream
        } else {
            java.io.BufferedInputStream(rawStream, 16384)
        }
        try {
            val riffHeader = ByteArray(12)
            var read = 0
            while (read < 12) {
                val c = inputStream.read(riffHeader, read, 12 - read)
                if (c < 0) return false
                read += c
            }

            val chunkId = String(riffHeader, 0, 4)
            val format = String(riffHeader, 8, 4)
            if (chunkId != "RIFF" || format != "WAVE") return false

            val riffSize = (
                ((riffHeader[7].toInt() and 0xFF) shl 24) or
                ((riffHeader[6].toInt() and 0xFF) shl 16) or
                ((riffHeader[5].toInt() and 0xFF) shl 8) or
                (riffHeader[4].toInt() and 0xFF)
            ).toLong() and 0xFFFFFFFFL

            if (riffSize > MAX_IR_FILE_SIZE) return false

            var audioFormat = 1
            var numChannels = 2
            var sampleRate = 44100
            var bitsPerSample = 16
            var foundFmt = false
            var foundData = false
            var dataSize = 0L

            var bytesConsumed = 12L

            while (!foundData && bytesConsumed < MAX_IR_FILE_SIZE) {
                val chunkHeader = ByteArray(8)
                var chRead = 0
                while (chRead < 8) {
                    val c = inputStream.read(chunkHeader, chRead, 8 - chRead)
                    if (c < 0) break
                    chRead += c
                }
                if (chRead < 8) break
                bytesConsumed += 8L

                val subchunkId = String(chunkHeader, 0, 4)
                val subchunkSize = (
                    ((chunkHeader[7].toInt() and 0xFF) shl 24) or
                    ((chunkHeader[6].toInt() and 0xFF) shl 16) or
                    ((chunkHeader[5].toInt() and 0xFF) shl 8) or
                    (chunkHeader[4].toInt() and 0xFF)
                ).toLong() and 0xFFFFFFFFL

                if (subchunkSize > MAX_IR_FILE_SIZE) return false
                val alignedChunkSize = subchunkSize + (subchunkSize and 1L)

                if (subchunkId == "fmt " && subchunkSize >= 16) {
                    val fmtData = ByteArray(subchunkSize.toInt())
                    var fRead = 0
                    while (fRead < fmtData.size) {
                        val c = inputStream.read(fmtData, fRead, fmtData.size - fRead)
                        if (c < 0) return false
                        fRead += c
                    }
                    bytesConsumed += alignedChunkSize

                    val fmtBuf = ByteBuffer.wrap(fmtData).order(ByteOrder.LITTLE_ENDIAN)
                    audioFormat = fmtBuf.getShort(0).toInt() and 0xFFFF
                    numChannels = fmtBuf.getShort(2).toInt() and 0xFFFF
                    sampleRate = fmtBuf.getInt(4)
                    bitsPerSample = fmtBuf.getShort(14).toInt() and 0xFFFF
                    foundFmt = true

                    if (audioFormat != 1 && audioFormat != 3 && audioFormat != 65534) return false
                    if (numChannels !in 1..8) return false
                    if (sampleRate !in 8000..384000) return false
                    if (bitsPerSample !in listOf(8, 16, 20, 24, 32)) return false
                } else if (subchunkId == "data") {
                    foundData = true
                    dataSize = subchunkSize
                } else {
                    var toSkip = alignedChunkSize
                    while (toSkip > 0) {
                        val skipped = inputStream.skip(toSkip)
                        if (skipped <= 0) {
                            if (inputStream.read() == -1) break
                            toSkip--
                        } else {
                            toSkip -= skipped
                        }
                    }
                    bytesConsumed += alignedChunkSize
                }
            }

            if (!foundFmt || !foundData || dataSize <= 0) return false

            val bytesPerSample = (bitsPerSample / 8)
            val bytesPerFrame = bytesPerSample * numChannels
            if (bytesPerFrame <= 0) return false

            val totalSamples = (dataSize / bytesPerFrame).toInt().coerceAtLeast(0)
            if (totalSamples <= 0) return false

            val count = totalSamples.coerceAtMost(MAX_IR_SAMPLES)
            val parsedL = FloatArray(count)
            val parsedR = FloatArray(count)

            val frameBuf = ByteArray(bytesPerFrame)
            val bb = ByteBuffer.wrap(frameBuf).order(ByteOrder.LITTLE_ENDIAN)

            for (i in 0 until count) {
                var fRead = 0
                while (fRead < bytesPerFrame) {
                    val c = inputStream.read(frameBuf, fRead, bytesPerFrame - fRead)
                    if (c < 0) break
                    fRead += c
                }
                if (fRead < bytesPerFrame) break

                var sL = 0f
                var sR = 0f
                when {
                    audioFormat == 3 && bitsPerSample == 32 -> {
                        var fL = bb.getFloat(0)
                        var fR = if (numChannels >= 2) bb.getFloat(4) else fL
                        if (!fL.isFinite()) fL = 0f
                        if (!fR.isFinite()) fR = 0f
                        sL = fL.coerceIn(-1.0f, 1.0f)
                        sR = fR.coerceIn(-1.0f, 1.0f)
                    }
                    audioFormat == 1 && bitsPerSample == 32 -> {
                        val iL = bb.getInt(0)
                        val iR = if (numChannels >= 2) bb.getInt(4) else iL
                        sL = (iL * INV_PCM32).coerceIn(-1.0f, 1.0f)
                        sR = (iR * INV_PCM32).coerceIn(-1.0f, 1.0f)
                    }
                    bitsPerSample == 24 -> {
                        val b0 = frameBuf[0].toInt() and 0xFF
                        val b1 = frameBuf[1].toInt() and 0xFF
                        val b2 = frameBuf[2].toInt()
                        var rawL = (b2 shl 16) or (b1 shl 8) or b0
                        if ((b2 and 0x80) != 0) rawL = rawL or 0xFF000000.toInt()
                        val sampleL = rawL * INV_PCM24

                        val sampleR = if (numChannels >= 2) {
                            val b3 = frameBuf[3].toInt() and 0xFF
                            val b4 = frameBuf[4].toInt() and 0xFF
                            val b5 = frameBuf[5].toInt()
                            var rawR = (b5 shl 16) or (b4 shl 8) or b3
                            if ((b5 and 0x80) != 0) rawR = rawR or 0xFF000000.toInt()
                            rawR * INV_PCM24
                        } else sampleL
                        sL = sampleL.coerceIn(-1.0f, 1.0f)
                        sR = sampleR.coerceIn(-1.0f, 1.0f)
                    }
                    bitsPerSample == 16 -> {
                        val s16L = bb.getShort(0) * INV_PCM16
                        sL = s16L
                        sR = if (numChannels >= 2) bb.getShort(2) * INV_PCM16 else s16L
                    }
                }

                parsedL[i] = sL
                parsedR[i] = sR
            }

            commitImpulseResponse(parsedL, parsedR, count)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing WAV stream: ${e.message}", e)
            return false
        }
    }

    private val tempOut = FloatArray(2)

    private var cachedAudioThreadIr: IrSnapshot = activeIrSnapshot
    private var cachedAudioThreadLoaded: Boolean = false

    /**
     * Call once per audio buffer on the audio thread to synchronize any newly loaded IR
     * snapshot and reset delay lines if the impulse changed. Avoids volatile/atomic reads per sample.
     */
    fun syncIrSnapshotForBuffer(): Boolean {
        val loaded = isLoaded
        cachedAudioThreadLoaded = loaded
        if (!loaded) return false
        val currentIrVer = irVersion.get()
        if (appliedIrVersion != currentIrVer) {
            cachedAudioThreadIr = activeIrSnapshot
            reset()
            appliedIrVersion = currentIrVer
        }
        return cachedAudioThreadIr.activeTapCount > 0
    }

    /**
     * Ultra-fast per-sample stereo convolution using the buffer-cached IR snapshot
     * (zero volatile/atomic barriers and zero divisions inside the audio inner loop).
     */
    fun processSampleFast(inL: Float, inR: Float, wetRatio: Float, outputArray: FloatArray) {
        val safeInL = if (inL.isFinite()) inL else 0.0f
        val safeInR = if (inR.isFinite()) inR else 0.0f
        val ir = cachedAudioThreadIr
        val taps = ir.activeTapCount
        if (!cachedAudioThreadLoaded || taps == 0 || wetRatio <= 0f) {
            outputArray[0] = safeInL
            outputArray[1] = safeInR
            return
        }

        val wet = wetRatio.coerceIn(0.0f, 1.0f)
        val dry = 1.0f - wet * 0.45f

        val histL = historyL
        val histR = historyR
        val wIdx = writeIndex
        histL[wIdx] = safeInL
        histR[wIdx] = safeInR

        var earlyL = 0.0f
        var earlyR = 0.0f
        val offsets = ir.tapOffsets
        val gainsL = ir.tapGainsL
        val gainsR = ir.tapGainsR
        for (t in 0 until taps) {
            val readIdx = (wIdx - offsets[t]) and HISTORY_MASK
            earlyL += histL[readIdx] * gainsL[t]
            earlyR += histR[readIdx] * gainsR[t]
        }
        writeIndex = (wIdx + 1) and HISTORY_MASK

        // 4-band damped Schroeder comb resonators for warm spatial tail
        var tailL = 0.0f
        var tailR = 0.0f
        val damp1 = 0.28f
        val damp2 = 0.72f
        val fb = ir.combFeedback

        val delaysL = COMB_DELAYS_L
        val delaysR = COMB_DELAYS_R
        val statesL = combStateL
        val statesR = combStateR
        val indicesL = combIdxL
        val indicesR = combIdxR
        val lpsL = combLpL
        val lpsR = combLpR

        for (c in 0 until 4) {
            val bufL = statesL[c]
            val bufR = statesR[c]
            val iL = indicesL[c]
            val iR = indicesR[c]

            val outL = bufL[iL]
            val outR = bufR[iR]
            tailL += outL
            tailR += outR

            val rawLpL = outL * damp2 + lpsL[c] * damp1
            val rawLpR = outR * damp2 + lpsR[c] * damp1
            val lpL = if (kotlin.math.abs(rawLpL) < 1e-18f) 0f else rawLpL
            val lpR = if (kotlin.math.abs(rawLpR) < 1e-18f) 0f else rawLpR
            lpsL[c] = lpL
            lpsR[c] = lpR

            val nextBufL = earlyL + lpL * fb
            val nextBufR = earlyR + lpR * fb
            bufL[iL] = if (kotlin.math.abs(nextBufL) < 1e-18f) 0f else nextBufL
            bufR[iR] = if (kotlin.math.abs(nextBufR) < 1e-18f) 0f else nextBufR

            var nextIL = iL + 1
            if (nextIL >= delaysL[c]) nextIL = 0
            indicesL[c] = nextIL

            var nextIR = iR + 1
            if (nextIR >= delaysR[c]) nextIR = 0
            indicesR[c] = nextIR
        }

        val tailScale = 0.25f * ir.tailMixGain
        val wetSigL = earlyL * 0.65f + tailL * tailScale
        val wetSigR = earlyR * 0.65f + tailR * tailScale

        val outMixL = safeInL * dry + wetSigL * wet
        val outMixR = safeInR * dry + wetSigR * wet
        if (!outMixL.isFinite() || !outMixR.isFinite()) {
            reset()
            outputArray[0] = safeInL.coerceIn(-1.0f, 1.0f)
            outputArray[1] = safeInR.coerceIn(-1.0f, 1.0f)
            return
        }

        outputArray[0] = outMixL.coerceIn(-1.0f, 1.0f)
        outputArray[1] = outMixR.coerceIn(-1.0f, 1.0f)
    }

    /**
     * Block-based stereo convolution that hoists IR snapshot, ring buffer references,
     * and comb resonator indices into local variables for the entire audio buffer.
     */
    fun processStereoBlock(left: FloatArray, right: FloatArray, frameCount: Int, wetRatio: Float) {
        val ir = cachedAudioThreadIr
        val taps = ir.activeTapCount
        if (!cachedAudioThreadLoaded || taps == 0 || wetRatio <= 0f || frameCount <= 0) {
            smoothedWetRatio = 0.0f
            return
        }

        val targetWet = wetRatio.coerceIn(0.0f, 1.0f)
        var curWet = if (smoothedWetRatio.isFinite()) smoothedWetRatio.coerceIn(0.0f, 1.0f) else targetWet
        val histL = historyL
        val histR = historyR
        var wIdx = writeIndex

        val offsets = ir.tapOffsets
        val gainsL = ir.tapGainsL
        val gainsR = ir.tapGainsR

        val damp1 = 0.28f
        val damp2 = 0.72f
        val fb = ir.combFeedback
        val tailScale = 0.25f * ir.tailMixGain

        val delaysL = COMB_DELAYS_L
        val delaysR = COMB_DELAYS_R
        val bufL0 = combStateL[0]; val bufL1 = combStateL[1]; val bufL2 = combStateL[2]; val bufL3 = combStateL[3]
        val bufR0 = combStateR[0]; val bufR1 = combStateR[1]; val bufR2 = combStateR[2]; val bufR3 = combStateR[3]
        var iL0 = combIdxL[0]; var iL1 = combIdxL[1]; var iL2 = combIdxL[2]; var iL3 = combIdxL[3]
        var iR0 = combIdxR[0]; var iR1 = combIdxR[1]; var iR2 = combIdxR[2]; var iR3 = combIdxR[3]
        var lpL0 = combLpL[0]; var lpL1 = combLpL[1]; var lpL2 = combLpL[2]; var lpL3 = combLpL[3]
        var lpR0 = combLpR[0]; var lpR1 = combLpR[1]; var lpR2 = combLpR[2]; var lpR3 = combLpR[3]
        val dL0 = delaysL[0]; val dL1 = delaysL[1]; val dL2 = delaysL[2]; val dL3 = delaysL[3]
        val dR0 = delaysR[0]; val dR1 = delaysR[1]; val dR2 = delaysR[2]; val dR3 = delaysR[3]

        var i = 0
        while (i < frameCount) {
            val rawL = left[i]
            val rawR = right[i]
            val safeInL = if (rawL.isFinite()) rawL else 0.0f
            val safeInR = if (rawR.isFinite()) rawR else 0.0f

            // Click-free 1-pole wet ratio envelope (~20ms fade-in when IR finishes loading mid-song)
            curWet += (targetWet - curWet) * 0.0025f
            val dry = 1.0f - curWet * 0.45f

            histL[wIdx] = safeInL
            histR[wIdx] = safeInR

            var earlyL = 0.0f
            var earlyR = 0.0f
            var t = 0
            while (t < taps) {
                val readIdx = (wIdx - offsets[t]) and HISTORY_MASK
                earlyL += histL[readIdx] * gainsL[t]
                earlyR += histR[readIdx] * gainsR[t]
                t++
            }
            wIdx = (wIdx + 1) and HISTORY_MASK

            // Unrolled 4-band damped Schroeder comb resonators (zero array-of-arrays deref)
            val oL0 = bufL0[iL0]; lpL0 = oL0 * damp2 + lpL0 * damp1; bufL0[iL0] = earlyL + lpL0 * fb
            if (++iL0 >= dL0) iL0 = 0
            val oL1 = bufL1[iL1]; lpL1 = oL1 * damp2 + lpL1 * damp1; bufL1[iL1] = earlyL + lpL1 * fb
            if (++iL1 >= dL1) iL1 = 0
            val oL2 = bufL2[iL2]; lpL2 = oL2 * damp2 + lpL2 * damp1; bufL2[iL2] = earlyL + lpL2 * fb
            if (++iL2 >= dL2) iL2 = 0
            val oL3 = bufL3[iL3]; lpL3 = oL3 * damp2 + lpL3 * damp1; bufL3[iL3] = earlyL + lpL3 * fb
            if (++iL3 >= dL3) iL3 = 0

            val oR0 = bufR0[iR0]; lpR0 = oR0 * damp2 + lpR0 * damp1; bufR0[iR0] = earlyR + lpR0 * fb
            if (++iR0 >= dR0) iR0 = 0
            val oR1 = bufR1[iR1]; lpR1 = oR1 * damp2 + lpR1 * damp1; bufR1[iR1] = earlyR + lpR1 * fb
            if (++iR1 >= dR1) iR1 = 0
            val oR2 = bufR2[iR2]; lpR2 = oR2 * damp2 + lpR2 * damp1; bufR2[iR2] = earlyR + lpR2 * fb
            if (++iR2 >= dR2) iR2 = 0
            val oR3 = bufR3[iR3]; lpR3 = oR3 * damp2 + lpR3 * damp1; bufR3[iR3] = earlyR + lpR3 * fb
            if (++iR3 >= dR3) iR3 = 0

            val tailL = oL0 + oL1 + oL2 + oL3
            val tailR = oR0 + oR1 + oR2 + oR3

            val outMixL = safeInL * dry + (earlyL * 0.65f + tailL * tailScale) * curWet
            val outMixR = safeInR * dry + (earlyR * 0.65f + tailR * tailScale) * curWet
            if (!outMixL.isFinite() || !outMixR.isFinite()) {
                reset()
                left[i] = safeInL.coerceIn(-1.0f, 1.0f)
                right[i] = safeInR.coerceIn(-1.0f, 1.0f)
                return
            }

            // Preserve floating-point headroom (up to ±4.0f) for Stage 8 Soft-Knee Peak Limiter
            // instead of hard-clipping at ±1.0f which produces digital square-wave crackles
            left[i] = outMixL.coerceIn(-4.0f, 4.0f)
            right[i] = outMixR.coerceIn(-4.0f, 4.0f)
            i++
        }

        smoothedWetRatio = curWet
        writeIndex = wIdx
        combIdxL[0] = iL0; combIdxL[1] = iL1; combIdxL[2] = iL2; combIdxL[3] = iL3
        combIdxR[0] = iR0; combIdxR[1] = iR1; combIdxR[2] = iR2; combIdxR[3] = iR3
        combLpL[0] = if (kotlin.math.abs(lpL0) < 1e-18f) 0f else lpL0
        combLpL[1] = if (kotlin.math.abs(lpL1) < 1e-18f) 0f else lpL1
        combLpL[2] = if (kotlin.math.abs(lpL2) < 1e-18f) 0f else lpL2
        combLpL[3] = if (kotlin.math.abs(lpL3) < 1e-18f) 0f else lpL3
        combLpR[0] = if (kotlin.math.abs(lpR0) < 1e-18f) 0f else lpR0
        combLpR[1] = if (kotlin.math.abs(lpR1) < 1e-18f) 0f else lpR1
        combLpR[2] = if (kotlin.math.abs(lpR2) < 1e-18f) 0f else lpR2
        combLpR[3] = if (kotlin.math.abs(lpR3) < 1e-18f) 0f else lpR3
    }

    /**
     * Process stereo sample input (inL, inR) in real time using sparse early-reflection FIR
     * plus damped Schroeder comb diffuse tail (<60 ops/sample, zero allocations).
     */
    fun processToBuffer(inL: Float, inR: Float, wetPercent: Float, outputArray: FloatArray) {
        if (!syncIrSnapshotForBuffer() || wetPercent <= 0f) {
            outputArray[0] = if (inL.isFinite()) inL else 0.0f
            outputArray[1] = if (inR.isFinite()) inR else 0.0f
            return
        }
        processSampleFast(inL, inR, wetPercent * 0.01f, outputArray)
    }

    /**
     * Process stereo sample input (inL, inR) with convolution and wet/dry mix.
     */
    fun process(inL: Float, inR: Float, wetPercent: Float): Pair<Float, Float> {
        processToBuffer(inL, inR, wetPercent, tempOut)
        return Pair(tempOut[0], tempOut[1])
    }
}
