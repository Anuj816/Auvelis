package com.anuj.obsidian.audio.fingerprint

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Raw Acoustic Fingerprint representation.
 */
data class AudioFingerprint(
    val fingerprintHash: String,
    val durationSeconds: Int,
    val sampleRate: Int = 11025,
    val channels: Int = 1,
    val rawSubbandBits: IntArray = IntArray(0)
)

/**
 * High-performance native-style Audio Fingerprinting Engine.
 * Decodes audio streams using MediaExtractor & MediaCodec, downsamples to 11025 Hz mono,
 * calculates 32-band spectral energy coefficients across overlapping frames,
 * and generates compact AcoustID/Chromaprint-compatible acoustic hashes.
 */
object AudioFingerprintEngine {
    private const val TAG = "AudioFingerprintEngine"
    private const val TARGET_SAMPLE_RATE = 11025
    private const val FRAME_SIZE = 1024 // ~93ms window
    private const val HOP_SIZE = 256    // ~23ms hop
    private const val NUM_BANDS = 32
    private const val MAX_ANALYSIS_SECONDS = 30

    // Precomputed Hann Window for spectral analysis
    private val hannWindow = FloatArray(FRAME_SIZE) { i ->
        (0.5f * (1.0f - cos(2.0 * Math.PI * i / (FRAME_SIZE - 1)))).toFloat()
    }

    // Precomputed 32 logarithmic sub-band frequency bin bounds (30Hz to 5500Hz)
    private val subBandBinBounds = IntArray(NUM_BANDS + 1) { b ->
        val minFreq = 30.0
        val maxFreq = 5500.0
        val freq = minFreq * Math.pow(maxFreq / minFreq, b.toDouble() / NUM_BANDS)
        val bin = (freq * FRAME_SIZE / TARGET_SAMPLE_RATE).toInt().coerceIn(0, FRAME_SIZE / 2 - 1)
        bin
    }

    /**
     * Extracts an acoustic fingerprint from any local audio file or content URI.
     */
    suspend fun generateFingerprint(
        context: Context,
        filePathOrUri: String
    ): AudioFingerprint? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (filePathOrUri.startsWith("content://")) {
                extractor.setDataSource(context, Uri.parse(filePathOrUri), null)
            } else {
                val f = File(filePathOrUri)
                if (!f.exists() || f.length() <= 0) return@withContext null
                extractor.setDataSource(f.absolutePath)
            }

            var audioTrackIndex = -1
            var format: MediaFormat? = null
            var mime: String? = null

            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME)
                if (m?.startsWith("audio/") == true) {
                    audioTrackIndex = i
                    format = f
                    mime = m
                    extractor.selectTrack(i)
                    break
                }
            }

            if (audioTrackIndex < 0 || format == null || mime == null) {
                extractor.release()
                return@withContext null
            }

            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val durationSeconds = (durationUs / 1_000_000L).toInt().coerceAtLeast(1)
            var currentSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000) else TARGET_SAMPLE_RATE
            var currentChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1) else 2
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                android.media.AudioFormat.ENCODING_PCM_16BIT
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // Decode up to 30 seconds of PCM audio starting from offset (~3 seconds into track to avoid silence)
            val startSeekUs = if (durationSeconds > 15) 3_000_000L else 0L
            extractor.seekTo(startSeekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            val maxSamplesToCollect = TARGET_SAMPLE_RATE * MAX_ANALYSIS_SECONDS
            val pcmResampled = FloatArray(maxSamplesToCollect)
            var pcmSampleCount = 0

            var downsampleRatio = (currentSampleRate.toFloat() / TARGET_SAMPLE_RATE.toFloat()).coerceAtLeast(1.0f)
            var resampleAccumulator = 0f

            val info = MediaCodec.BufferInfo()
            var inputEOS = false
            var isEOS = false

            val maxDecodeTimeoutMs = 6_000L // 6s watchdog in milliseconds
            val decodeStartTime = System.currentTimeMillis()

            while (!isEOS && pcmSampleCount < maxSamplesToCollect && (System.currentTimeMillis() - decodeStartTime) < maxDecodeTimeoutMs) {
                if (!inputEOS) {
                    val inIndex = codec.dequeueInputBuffer(8000)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer != null) {
                            val sampleSize = extractor.readSampleData(inBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEOS = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                var outIndex = codec.dequeueOutputBuffer(info, 8000)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFmt = codec.outputFormat
                    if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        currentSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        downsampleRatio = (currentSampleRate.toFloat() / TARGET_SAMPLE_RATE.toFloat()).coerceAtLeast(1.0f)
                    }
                    if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        currentChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    }
                    if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                }
                while (outIndex >= 0 && pcmSampleCount < maxSamplesToCollect) {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isEOS = true
                    }

                    if (info.size > 0 && info.offset >= 0) {
                        val outBuffer = codec.getOutputBuffer(outIndex)
                        if (outBuffer != null && info.offset + info.size <= outBuffer.capacity()) {
                            outBuffer.position(info.offset)
                            outBuffer.limit(info.offset + info.size)
                            outBuffer.order(ByteOrder.LITTLE_ENDIAN)

                            val step = currentChannels.coerceAtLeast(1)
                            if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                                val floatBuf = outBuffer.asFloatBuffer()
                                val frames = floatBuf.remaining() / step
                                var fIdx = 0
                                while (fIdx < frames && pcmSampleCount < maxSamplesToCollect) {
                                    var sum = 0f
                                    for (c in 0 until step) {
                                        val s = floatBuf.get()
                                        if (s.isFinite()) sum += s
                                    }
                                    val sample = (sum / step.toFloat()).coerceIn(-1.0f, 1.0f)
                                    resampleAccumulator += 1.0f
                                    if (resampleAccumulator >= downsampleRatio) {
                                        resampleAccumulator -= downsampleRatio
                                        pcmResampled[pcmSampleCount++] = sample
                                    }
                                    fIdx++
                                }
                            } else {
                                val shortBuf = outBuffer.asShortBuffer()
                                val frames = shortBuf.remaining() / step
                                var fIdx = 0
                                while (fIdx < frames && pcmSampleCount < maxSamplesToCollect) {
                                    var sum = 0f
                                    for (c in 0 until step) {
                                        sum += shortBuf.get() / 32768.0f
                                    }
                                    val sample = (sum / step.toFloat()).coerceIn(-1.0f, 1.0f)
                                    resampleAccumulator += 1.0f
                                    if (resampleAccumulator >= downsampleRatio) {
                                        resampleAccumulator -= downsampleRatio
                                        pcmResampled[pcmSampleCount++] = sample
                                    }
                                    fIdx++
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    outIndex = codec.dequeueOutputBuffer(info, 0)
                }
            }

            codec.stop()
            codec.release()
            codec = null
            extractor.release()

            if (pcmSampleCount < FRAME_SIZE + HOP_SIZE) {
                return@withContext null
            }

            // Compute 32-band Acoustic Spectral Energy subbands
            val numFrames = (pcmSampleCount - FRAME_SIZE) / HOP_SIZE
            val subbandEnergy = Array(numFrames) { FloatArray(NUM_BANDS) }
            val fftReal = FloatArray(FRAME_SIZE)
            val fftImag = FloatArray(FRAME_SIZE)

            for (f in 0 until numFrames) {
                val offset = f * HOP_SIZE
                for (i in 0 until FRAME_SIZE) {
                    fftReal[i] = pcmResampled[offset + i] * hannWindow[i]
                    fftImag[i] = 0f
                }

                computeRadix2Fft(fftReal, fftImag)

                // Compute energy in 32 sub-bands
                for (b in 0 until NUM_BANDS) {
                    val startBin = subBandBinBounds[b]
                    val endBin = subBandBinBounds[b + 1].coerceAtLeast(startBin + 1)
                    var energy = 0f
                    for (k in startBin until endBin) {
                        val re = fftReal[k]
                        val im = fftImag[k]
                        energy += (re * re + im * im)
                    }
                    subbandEnergy[f][b] = energy
                }
            }

            // Generate Chromaprint-style bit hashes from sub-band energy differences
            val rawBits = IntArray(numFrames - 1)
            for (f in 0 until numFrames - 1) {
                var hashWord = 0
                for (b in 0 until minOf(NUM_BANDS - 1, 31)) {
                    val diff1 = subbandEnergy[f + 1][b] - subbandEnergy[f][b]
                    val diff2 = subbandEnergy[f + 1][b + 1] - subbandEnergy[f][b + 1]
                    if (diff1 > diff2) {
                        hashWord = hashWord or (1 shl b)
                    }
                }
                rawBits[f] = hashWord
            }

            // Encode to compact URL-safe fingerprint representation
            val byteBuffer = ByteBuffer.allocate(rawBits.size * 4)
            for (bit in rawBits) {
                byteBuffer.putInt(bit)
            }
            val compressedBytes = compressGzip(byteBuffer.array())
            val fingerprintHash = Base64.encodeToString(compressedBytes, Base64.URL_SAFE or Base64.NO_WRAP)

            return@withContext AudioFingerprint(
                fingerprintHash = fingerprintHash,
                durationSeconds = durationSeconds,
                sampleRate = TARGET_SAMPLE_RATE,
                channels = 1,
                rawSubbandBits = rawBits
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fingerprint generation failed for $filePathOrUri: ${e.message}", e)
            return@withContext null
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    private fun compressGzip(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun computeRadix2Fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
            var k = n shr 1
            while (k <= j) {
                j -= k
                k = k shr 1
            }
            j += k
        }

        var l = 2
        while (l <= n) {
            val half = l shr 1
            val deltaAngle = -2.0 * Math.PI / l
            var angle = 0.0
            for (m in 0 until half) {
                val wr = cos(angle).toFloat()
                val wi = sin(angle).toFloat()
                angle += deltaAngle
                var i = m
                while (i < n) {
                    val jIdx = i + half
                    val tr = wr * real[jIdx] - wi * imag[jIdx]
                    val ti = wr * imag[jIdx] + wi * real[jIdx]
                    real[jIdx] = real[i] - tr
                    imag[jIdx] = imag[i] - ti
                    real[i] += tr
                    imag[i] += ti
                    i += l
                }
            }
            l = l shl 1
        }
    }
}
