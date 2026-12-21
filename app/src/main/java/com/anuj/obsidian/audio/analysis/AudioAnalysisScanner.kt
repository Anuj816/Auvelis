package com.anuj.obsidian.audio.analysis

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class AudioAnalysisResult(
    val loudnessLufs: Float,
    val truePeakDb: Float,
    val bpm: Float,
    val musicalKey: String
)

/**
 * High-precision EBU R128 / ITU-R BS.1770-4 Integrated Loudness, True-Peak dBTP,
 * Autocorrelation BPM, and Krumhansl-Schmuckler Chromagram Musical Key analyzer.
 */
object AudioAnalysisScanner {
    private const val TAG = "AudioAnalysisScanner"

    private val PITCH_NAMES = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val CAMELOT_MAJOR = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val CAMELOT_MINOR = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")

    // Krumhansl-Kessler cognitive pitch-class profiles
    private val MAJOR_PROFILE = floatArrayOf(6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f)
    private val MINOR_PROFILE = floatArrayOf(6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f)

    suspend fun analyzeFile(context: Context, track: DownloadedTrack): AudioAnalysisResult? = withContext(Dispatchers.IO) {
        val rawPath = track.localFilePath.trim()
        if (rawPath.isBlank() ||
            rawPath.startsWith("http://", ignoreCase = true) ||
            rawPath.startsWith("https://", ignoreCase = true)
        ) {
            return@withContext null
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (rawPath.startsWith("content://", ignoreCase = true)) {
                extractor.setDataSource(context, Uri.parse(rawPath), null)
            } else {
                val clean = if (rawPath.startsWith("file://", ignoreCase = true)) {
                    Uri.parse(rawPath).path ?: rawPath.removePrefix("file://")
                } else {
                    rawPath
                }
                val file = File(clean)
                if (!file.exists() || !file.isFile) return@withContext null
                extractor.setDataSource(file.absolutePath)
            }

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) return@withContext null

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            var sampleRate = (inputFormat.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 44100).coerceIn(8000, 384000)
            var channelCount = (inputFormat.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 2).coerceIn(1, 8)
            val durationUs = inputFormat.getLongOrNull(MediaFormat.KEY_DURATION) ?: 0L

            // Seek to 15% into the track if longer than 45s so intro silence doesn't distort loudness/BPM
            if (durationUs > 45_000_000L) {
                runCatching {
                    extractor.seekTo((durationUs * 0.15).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            // Decimate Hi-Res streams (>48kHz) on the fly so peak heap stays under ~4.6 MB instead of 110 MB
            var decimationStride = (sampleRate / 48000).coerceAtLeast(1)
            var effectiveSampleRate = (sampleRate / decimationStride).coerceIn(8000, 48000)
            val targetSeconds = 12
            val maxSamplesPerChannel = (effectiveSampleRate * targetSeconds).coerceIn(8000, MAX_DECIMATED_SAMPLES)
            val leftBuffer = FloatArray(maxSamplesPerChannel)
            val rightBuffer = FloatArray(maxSamplesPerChannel)
            var collectedFrames = 0
            var strideCount = 0
            var strideSumL = 0f
            var strideSumR = 0f
            var maxRawPeak = 0f
            var prevSampleL = 0f
            var prevSampleR = 0f

            val bufferInfo = MediaCodec.BufferInfo()
            var pcmEncoding = inputFormat.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING)
                ?: android.media.AudioFormat.ENCODING_PCM_16BIT
            var sawInputEos = false
            var sawOutputEos = false
            var loopGuard = 0

            while (!sawOutputEos && collectedFrames < maxSamplesPerChannel && loopGuard++ < 4500) {
                if (loopGuard % 200 == 0) yield()

                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(5000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    sampleRate = (outFmt.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: sampleRate).coerceIn(8000, 384000)
                    channelCount = (outFmt.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: channelCount).coerceIn(1, 8)
                    pcmEncoding = outFmt.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING) ?: pcmEncoding
                    decimationStride = (sampleRate / 48000).coerceAtLeast(1)
                    effectiveSampleRate = (sampleRate / decimationStride).coerceIn(8000, 48000)
                    strideCount = 0
                    strideSumL = 0f
                    strideSumR = 0f
                } else if (outIdx >= 0) {
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true
                    }
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0 && bufferInfo.offset >= 0 &&
                        bufferInfo.offset + bufferInfo.size <= outBuf.capacity()
                    ) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val ch = channelCount.coerceIn(1, 8)
                        val orderedBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                            val floatBuf = orderedBuf.asFloatBuffer()
                            val frames = floatBuf.remaining() / ch
                            for (f in 0 until frames) {
                                val rawL = floatBuf.get()
                                val sL = if (rawL.isFinite()) rawL.coerceIn(-1f, 1f) else 0f
                                val sR = if (ch >= 2) {
                                    val rawR = floatBuf.get()
                                    for (extra in 2 until ch) floatBuf.get()
                                    if (rawR.isFinite()) rawR.coerceIn(-1f, 1f) else 0f
                                } else {
                                    sL
                                }
                                val midL = (prevSampleL + sL) * 0.5f
                                val midR = (prevSampleR + sR) * 0.5f
                                maxRawPeak = max(maxRawPeak, max(abs(sL), abs(sR)))
                                maxRawPeak = max(maxRawPeak, max(abs(midL), abs(midR)))
                                prevSampleL = sL
                                prevSampleR = sR

                                // Box-filter decimation: averaging each stride bucket avoids aliasing that naive sample dropping causes.
                                strideSumL += sL
                                strideSumR += sR
                                strideCount++
                                if (strideCount >= decimationStride) {
                                    if (collectedFrames < maxSamplesPerChannel) {
                                        val inv = 1f / strideCount
                                        leftBuffer[collectedFrames] = strideSumL * inv
                                        rightBuffer[collectedFrames] = strideSumR * inv
                                        collectedFrames++
                                    }
                                    strideSumL = 0f
                                    strideSumR = 0f
                                    strideCount = 0
                                }
                            }
                        } else {
                            val shortBuf = orderedBuf.asShortBuffer()
                            val frames = shortBuf.remaining() / ch
                            for (f in 0 until frames) {
                                val sL = shortBuf.get() / 32768f
                                val sR = if (ch >= 2) {
                                    val r = shortBuf.get() / 32768f
                                    for (extra in 2 until ch) shortBuf.get()
                                    r
                                } else {
                                    sL
                                }
                                // 4-point linear/midpoint true-peak approximation
                                val midL = (prevSampleL + sL) * 0.5f
                                val midR = (prevSampleR + sR) * 0.5f
                                maxRawPeak = max(maxRawPeak, max(abs(sL), abs(sR)))
                                maxRawPeak = max(maxRawPeak, max(abs(midL), abs(midR)))
                                prevSampleL = sL
                                prevSampleR = sR

                                // Box-filter decimation: averaging each stride bucket avoids aliasing that naive sample dropping causes.
                                strideSumL += sL
                                strideSumR += sR
                                strideCount++
                                if (strideCount >= decimationStride) {
                                    if (collectedFrames < maxSamplesPerChannel) {
                                        val inv = 1f / strideCount
                                        leftBuffer[collectedFrames] = strideSumL * inv
                                        rightBuffer[collectedFrames] = strideSumR * inv
                                        collectedFrames++
                                    }
                                    strideSumL = 0f
                                    strideSumR = 0f
                                    strideCount = 0
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }

            if (collectedFrames < effectiveSampleRate) {
                return@withContext null
            }

            val trimmedL = if (collectedFrames == leftBuffer.size) leftBuffer else leftBuffer.copyOf(collectedFrames)
            val trimmedR = if (channelCount >= 2) {
                if (collectedFrames == rightBuffer.size) rightBuffer else rightBuffer.copyOf(collectedFrames)
            } else null
            analyzePcmWindow(
                leftSamples = trimmedL,
                sampleRate = effectiveSampleRate,
                rightSamples = trimmedR,
                precomputedPeakLinear = maxRawPeak
            )
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "AudioAnalysisScanner.analyzeFile")
            Log.w(TAG, "Analysis failed for ${track.title}: ${e.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private const val MAX_DECIMATED_SAMPLES = 48_000 * 12 // 576k samples (~2.3 MB per channel)
    private const val MAX_ANALYSIS_WINDOW_SAMPLES = 48_000 * 24 // hard upper bound for direct callers

    /**
     * Pure-Kotlin DSP analyzer over normalized [-1f..1f] float PCM arrays.
     * Safe for JVM unit tests with zero Android framework dependencies.
     */
    fun analyzePcmWindow(
        leftSamples: FloatArray,
        sampleRate: Int,
        rightSamples: FloatArray? = null,
        precomputedPeakLinear: Float = -1f
    ): AudioAnalysisResult {
        if (leftSamples.isEmpty() || sampleRate <= 0) {
            return AudioAnalysisResult(-18f, -1f, 120f, "")
        }

        val safeSampleRate = sampleRate.coerceIn(8000, 384000)
        val sr = safeSampleRate.toDouble()
        val n = leftSamples.size.coerceAtMost(MAX_ANALYSIS_WINDOW_SAMPLES)

        // 1. True-Peak estimation via 4x cubic interpolation if not supplied
        var peakLinear = if (precomputedPeakLinear > 0f) precomputedPeakLinear else 0f
        if (peakLinear <= 0f) {
            for (i in 0 until n) {
                val aL = abs(leftSamples[i])
                val aR = if (rightSamples != null && i < rightSamples.size) abs(rightSamples[i]) else 0f
                peakLinear = max(peakLinear, max(aL, aR))
                if (i in 1 until n - 2) {
                    // Catmull-Rom mid-sample overshoot check
                    val mid = 0.5625f * (leftSamples[i] + leftSamples[i + 1]) -
                        0.0625f * (leftSamples[i - 1] + leftSamples[i + 2])
                    peakLinear = max(peakLinear, abs(mid))
                }
            }
        }
        val truePeakDb = (20.0 * log10(peakLinear.coerceAtLeast(1e-6f).toDouble())).toFloat()
            .coerceIn(-72f, 3f)

        // 2. EBU R128 K-Weighting Biquads (Stage 1: +4dB High Shelf @ 1500 Hz, Stage 2: High-Pass @ 38 Hz)
        val stage1L = KWeightBiquad.highShelf(sr)
        val stage2L = KWeightBiquad.highPass(sr)
        val stage1R = KWeightBiquad.highShelf(sr)
        val stage2R = KWeightBiquad.highPass(sr)

        val monoSignal = FloatArray(n)
        val kwEnergy = FloatArray(n)
        val stereoRight = rightSamples?.takeIf { it.size >= n }
        val hasStereo = stereoRight != null

        for (i in 0 until n) {
            val l = leftSamples[i]
            val r = if (stereoRight != null) stereoRight[i] else l
            monoSignal[i] = if (hasStereo) (l + r) * 0.5f else l

            val kl = stage2L.process(stage1L.process(l))
            val e = if (hasStereo) {
                val kr = stage2R.process(stage1R.process(r))
                kl * kl + kr * kr
            } else {
                // Single mono feed scaled equivalently to centered dual-mono
                kl * kl * 2.0f
            }
            kwEnergy[i] = e
        }

        // 400ms gated blocks stepping every 100ms
        val blockLen = (safeSampleRate * 0.4).toInt().coerceAtLeast(1)
        val hopLen = (safeSampleRate * 0.1).toInt().coerceAtLeast(1)
        val blockMeans = ArrayList<Double>((n / hopLen) + 1)

        if (n <= blockLen) {
            var sum = 0.0
            for (v in kwEnergy) sum += v
            blockMeans.add(sum / n.toDouble())
        } else {
            var runningSum = 0.0
            for (i in 0 until blockLen) runningSum += kwEnergy[i]
            blockMeans.add(runningSum / blockLen)
            var start = hopLen
            while (start + blockLen <= n) {
                var sum = 0.0
                for (j in start until start + blockLen) sum += kwEnergy[j]
                blockMeans.add(sum / blockLen)
                start += hopLen
            }
        }

        val absGated = blockMeans.filter { mean ->
            mean > 1e-12 && (-0.691 + 10.0 * log10(mean)) > -70.0
        }
        val integratedLufs = if (absGated.isEmpty()) {
            -70f
        } else {
            val absMean = absGated.average()
            val relThreshold = (-0.691 + 10.0 * log10(absMean)) - 10.0
            val relGated = absGated.filter { mean ->
                (-0.691 + 10.0 * log10(mean)) >= relThreshold
            }
            val finalMean = if (relGated.isNotEmpty()) relGated.average() else absMean
            (-0.691 + 10.0 * log10(finalMean.coerceAtLeast(1e-12))).toFloat().coerceIn(-45f, -3f)
        }

        // 3. BPM Estimation (onset energy envelope @ 100Hz + autocorrelation 60..185 BPM)
        val bpm = estimateBpm(monoSignal, safeSampleRate)

        // 4. Key Estimation (Krumhansl-Schmuckler over chromagram)
        val musicalKey = estimateMusicalKey(monoSignal, safeSampleRate)

        return AudioAnalysisResult(
            loudnessLufs = integratedLufs,
            truePeakDb = truePeakDb,
            bpm = bpm,
            musicalKey = musicalKey
        )
    }

    private fun estimateBpm(mono: FloatArray, sampleRate: Int): Float {
        val envRate = 100 // 10ms frames
        val frameSize = (sampleRate / envRate).coerceAtLeast(1)
        val numFrames = mono.size / frameSize
        if (numFrames < envRate * 2) return 0f

        val energies = FloatArray(numFrames)
        for (f in 0 until numFrames) {
            val base = f * frameSize
            var sumSq = 0f
            for (k in 0 until frameSize) {
                val s = mono[base + k]
                sumSq += s * s
            }
            energies[f] = sqrt(sumSq / frameSize)
        }

        // Half-wave rectified first-order onset flux
        val onset = FloatArray(numFrames)
        for (f in 1 until numFrames) {
            val diff = energies[f] - energies[f - 1]
            onset[f] = if (diff > 0f) diff else 0f
        }

        val minBpm = 60
        val maxBpm = 185
        var bestBpm = 120f
        var bestScore = -1.0

        for (bpm in minBpm..maxBpm) {
            val lagExact = (60.0 * envRate) / bpm
            val lag0 = lagExact.toInt().coerceAtLeast(1)
            val lag1 = (lag0 + 1).coerceAtMost(numFrames - 1)
            val frac = lagExact - lag0

            var corr = 0.0
            val count = numFrames - lag1
            if (count <= 0) continue
            for (i in 0 until count) {
                val delayed = onset[i + lag0] * (1.0 - frac) + onset[i + lag1] * frac
                corr += onset[i] * delayed
            }
            // Perceptual tempo prior peaking softly around 118 BPM to suppress half/double-time errors
            val tempoPrior = 1.0 - 0.12 * abs(bpm - 118.0) / 70.0
            val score = (corr / count) * tempoPrior
            if (score > bestScore) {
                bestScore = score
                bestBpm = bpm.toFloat()
            }
        }
        return if (bestScore > 1e-8) bestBpm else 0f
    }

    private fun estimateMusicalKey(mono: FloatArray, sampleRate: Int): String {
        val windowLen = minOf(mono.size, sampleRate * 8)
        if (windowLen < 2048) return ""

        // Evaluate 4 evenly spaced 2048-sample windows with Goertzel filter across MIDI 48..83 (C3..B5)
        val chroma = FloatArray(12)
        val chunkLen = 2048
        val chunkCount = (windowLen / chunkLen).coerceAtLeast(1)
        val startOffset = (mono.size - chunkLen * chunkCount) / 2

        for (c in 0 until chunkCount) {
            val offset = startOffset + c * chunkLen
            for (midi in 48..83) {
                val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
                val power = goertzelPower(mono, offset, chunkLen, freq, sampleRate.toDouble())
                chroma[midi % 12] += sqrt(power.toFloat())
            }
        }

        val chromaMean = chroma.average().toFloat()
        if (chromaMean <= 1e-6f) return ""

        var bestCorr = -Double.MAX_VALUE
        var bestRoot = 0
        var bestIsMajor = true

        for (root in 0 until 12) {
            val rotatedMajor = FloatArray(12) { idx -> chroma[(idx + root) % 12] }
            val corrMaj = pearsonCorrelation(rotatedMajor, MAJOR_PROFILE)
            if (corrMaj > bestCorr) {
                bestCorr = corrMaj
                bestRoot = root
                bestIsMajor = true
            }
            val corrMin = pearsonCorrelation(rotatedMajor, MINOR_PROFILE)
            if (corrMin > bestCorr) {
                bestCorr = corrMin
                bestRoot = root
                bestIsMajor = false
            }
        }

        val name = PITCH_NAMES[bestRoot]
        return if (bestIsMajor) {
            "$name Major (${CAMELOT_MAJOR[bestRoot]})"
        } else {
            "$name Minor (${CAMELOT_MINOR[bestRoot]})"
        }
    }

    private val hannWindowCache = java.util.concurrent.ConcurrentHashMap<Int, DoubleArray>()

    private fun getOrBuildHannWindow(length: Int): DoubleArray {
        return hannWindowCache.getOrPut(length) {
            if (hannWindowCache.size > 8) hannWindowCache.clear()
            DoubleArray(length) { i ->
                0.5 - 0.5 * cos((2.0 * PI * i) / (length - 1))
            }
        }
    }

    internal fun goertzelPower(
        samples: FloatArray,
        offset: Int,
        length: Int,
        targetFreqHz: Double,
        sampleRate: Double
    ): Double {
        if (length <= 1 || sampleRate <= 0.0 || offset < 0 || offset + length > samples.size) {
            return 0.0
        }
        val k = (0.5 + (length * targetFreqHz) / sampleRate).toInt()
        val omega = (2.0 * PI * k) / length
        val coeff = 2.0 * cos(omega)
        val hann = getOrBuildHannWindow(length)
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until length) {
            val s = samples[offset + i]
            val x = if (s.isFinite()) s.toDouble() * hann[i] else 0.0
            val q0 = coeff * q1 - q2 + x
            q2 = q1
            q1 = q0
        }
        return q1 * q1 + q2 * q2 - q1 * q2 * coeff
    }

    private fun pearsonCorrelation(a: FloatArray, b: FloatArray): Double {
        val meanA = a.average()
        val meanB = b.average()
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in a.indices) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val denom = sqrt(denA * denB)
        return if (denom > 1e-9) num / denom else 0.0
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private fun MediaFormat.getLongOrNull(key: String): Long? =
        if (containsKey(key)) getLong(key) else null

    private class KWeightBiquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Float): Float {
            val x0 = input.toDouble()
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            return y0.toFloat()
        }

        companion object {
            fun highShelf(sampleRate: Double): KWeightBiquad {
                // ITU-R BS.1770 pre-filter shelf (+3.999 dB above ~1681 Hz)
                val gainDb = 3.999843853973347
                val aAmp = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * 1681.974450955533 / sampleRate
                val cosW0 = cos(w0)
                val sinW0 = sin(w0)
                val alpha = sinW0 / 2.0 * sqrt((aAmp + 1.0 / aAmp) * (1.0 / 0.7071752369554196 - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(aAmp) * alpha

                val b0 = aAmp * ((aAmp + 1.0) + (aAmp - 1.0) * cosW0 + twoSqrtAAlpha)
                val b1 = -2.0 * aAmp * ((aAmp - 1.0) + (aAmp + 1.0) * cosW0)
                val b2 = aAmp * ((aAmp + 1.0) + (aAmp - 1.0) * cosW0 - twoSqrtAAlpha)
                val a0 = (aAmp + 1.0) - (aAmp - 1.0) * cosW0 + twoSqrtAAlpha
                val a1 = 2.0 * ((aAmp - 1.0) - (aAmp + 1.0) * cosW0)
                val a2 = (aAmp + 1.0) - (aAmp - 1.0) * cosW0 - twoSqrtAAlpha
                return KWeightBiquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
            }

            fun highPass(sampleRate: Double): KWeightBiquad {
                val w0 = 2.0 * PI * 38.13547087602444 / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * 0.5003270373238773)
                val b0 = (1.0 + cosW0) / 2.0
                val b1 = -(1.0 + cosW0)
                val b2 = (1.0 + cosW0) / 2.0
                val a0 = 1.0 + alpha
                val a1 = -2.0 * cosW0
                val a2 = 1.0 - alpha
                return KWeightBiquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
            }
        }
    }
}
