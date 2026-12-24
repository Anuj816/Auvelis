package com.anuj.obsidian.audio.dualdeck

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.util.Collections
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ObsidianTrackAnalysis(
    val trackId: Long,
    val estimatedBpm: Float,
    val beatIntervalMs: Long,
    val integratedLufs: Float,
    val peakLinear: Float,
    val introCueMs: Long,
    val outroCueMs: Long,
    val dynamicRangeDb: Float,
    val isFromDecodedPcm: Boolean = true,
    val analyzedAtMs: Long = System.currentTimeMillis()
)

/**
 * Native Kotlin audio analyzer for the Obsidian Dual-Deck Playback Engine.
 * Runs exclusively on [Dispatchers.IO] / background threads to inspect PCM energy envelopes,
 * EBU R128 loudness (LUFS), onset tempo (BPM), and mix-in / mix-out cue points without
 * touching the main UI thread or holding full decoded tracks in memory.
 */
object ObsidianAudioAnalyzer {
    private const val TAG = "ObsidianAudioAnalyzer"
    private const val MAX_CACHE_SIZE = 512

    private val cacheLock = Any()
    private val analysisCache: MutableMap<String, ObsidianTrackAnalysis> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ObsidianTrackAnalysis>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ObsidianTrackAnalysis>?): Boolean {
                return size > MAX_CACHE_SIZE
            }
        }
    )

    fun getCached(track: DownloadedTrack): ObsidianTrackAnalysis? {
        val key = buildCacheKey(track)
        return synchronized(cacheLock) { analysisCache[key] }
    }

    fun clearCache() {
        synchronized(cacheLock) { analysisCache.clear() }
    }

    suspend fun analyzeTrackAsync(
        context: Context,
        track: DownloadedTrack,
        uri: Uri,
        allowConcurrentCodecDecode: Boolean = false
    ): ObsidianTrackAnalysis = withContext(Dispatchers.IO) {
        val key = buildCacheKey(track)
        synchronized(cacheLock) {
            analysisCache[key]?.let { return@withContext it }
        }

        val scheme = uri.scheme?.lowercase().orEmpty()
        val durationMs = (track.durationSeconds.coerceAtLeast(0)) * 1000L

        // Never open a second hardware/software MediaCodec decoder while ExoPlayer is actively playing
        // (or on remote streams), preventing codec contention, mid-song audio crackling, and 2MB PCM heap spikes.
        if (!allowConcurrentCodecDecode || scheme == "http" || scheme == "https") {
            val lightweight = buildMetadataFallbackAnalysis(track, durationMs)
            if (scheme == "http" || scheme == "https") {
                synchronized(cacheLock) { analysisCache[key] = lightweight }
            }
            return@withContext lightweight
        }

        val decoded = decodeIntroOutroAnalysis(context, track.id, uri, durationMs)
        val result = decoded ?: buildMetadataFallbackAnalysis(track, durationMs)
        synchronized(cacheLock) { analysisCache[key] = result }
        result
    }

    private fun buildMetadataFallbackAnalysis(
        track: DownloadedTrack,
        durationMs: Long
    ): ObsidianTrackAnalysis {
        val knownBpm = track.bpm?.takeIf { it in 60f..200f } ?: 120f
        val beatIntervalMs = (60_000f / knownBpm).toLong().coerceIn(300L, 1000L)
        val knownLufs = track.loudnessLufs?.takeIf { it.isFinite() && it in -60f..0f } ?: -14.0f
        return ObsidianTrackAnalysis(
            trackId = track.id,
            estimatedBpm = knownBpm,
            beatIntervalMs = beatIntervalMs,
            integratedLufs = knownLufs,
            peakLinear = 0.92f,
            introCueMs = 0L,
            outroCueMs = max(0L, durationMs - 6000L),
            dynamicRangeDb = 9.0f,
            isFromDecodedPcm = false
        )
    }

    private fun decodeIntroOutroAnalysis(
        context: Context,
        trackId: Long,
        uri: Uri,
        knownDurationMs: Long
    ): ObsidianTrackAnalysis? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme == "content") {
                extractor.setDataSource(context, uri, null)
            } else {
                val path = uri.path ?: uri.toString()
                extractor.setDataSource(path)
            }

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                knownDurationMs * 1000L
            }
            val totalDurMs = (durationUs / 1000L).coerceAtLeast(knownDurationMs)

            var sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44100
            var channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 2
            var pcmEncoding = if (audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            // Decode up to ~10 seconds from the intro region (max ~882,000 mono-equivalent samples)
            val introStartUs = if (durationUs > 28_000_000L) 6_000_000L else 0L
            if (introStartUs > 0L) {
                extractor.seekTo(introStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            val collected = FloatArray(minOf(480_000, max(44_100, sampleRate * 10)))
            var collectedCount = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var codecIterations = 0

            while (!outputDone && collectedCount < collected.size && codecIterations < 450) {
                codecIterations++
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(4000L)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            val readSize = extractor.readSampleData(inBuf, 0)
                            if (readSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, readSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 4000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && info.size > 0 && info.offset >= 0 &&
                            info.offset + info.size <= outBuf.capacity()
                        ) {
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val frameStride = channels.coerceAtLeast(1)
                            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                val fb = outBuf.asFloatBuffer()
                                var i = 0
                                while (i + frameStride <= fb.remaining() && collectedCount < collected.size) {
                                    var sum = 0f
                                    var finiteCount = 0
                                    for (c in 0 until frameStride) {
                                        val v = fb.get(i + c)
                                        if (v.isFinite()) {
                                            sum += v
                                            finiteCount++
                                        }
                                    }
                                    val avg = if (finiteCount > 0) sum / finiteCount else 0f
                                    collected[collectedCount++] = avg.coerceIn(-2f, 2f)
                                    i += frameStride
                                }
                            } else {
                                val sb = outBuf.asShortBuffer()
                                var i = 0
                                while (i + frameStride <= sb.remaining() && collectedCount < collected.size) {
                                    var sum = 0f
                                    for (c in 0 until frameStride) sum += (sb.get(i + c) / 32768f)
                                    collected[collectedCount++] = (sum / frameStride).coerceIn(-1f, 1f)
                                    i += frameStride
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (collectedCount < sampleRate / 4) {
                return null
            }
            val monoSlice = if (collectedCount == collected.size) collected else collected.copyOf(collectedCount)
            analyzePcmWindow(
                samples = monoSlice,
                sampleRate = sampleRate,
                channels = 1,
                trackDurationMs = totalDurMs,
                trackId = trackId,
                startOffsetMs = introStartUs / 1000L
            )
        } catch (t: Throwable) {
            Log.d(TAG, "Decode analysis fallback for track $trackId: ${t.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Pure signal-processing analyzer for a PCM window. Exposed publicly for deterministic
     * unit testing and real-time buffer diagnostics.
     */
    fun analyzePcmWindow(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
        trackDurationMs: Long,
        trackId: Long,
        startOffsetMs: Long = 0L
    ): ObsidianTrackAnalysis {
        if (samples.isEmpty() || sampleRate <= 0) {
            return defaultFallbackAnalysis(trackId, trackDurationMs, isFromDecodedPcm = false)
        }
        val ch = channels.coerceAtLeast(1)
        val totalFrames = samples.size / ch
        if (totalFrames <= 0) {
            return defaultFallbackAnalysis(trackId, trackDurationMs, isFromDecodedPcm = false)
        }

        // Compute mono downmix on fly + global RMS & Peak
        var sumSq = 0.0
        var peakLinear = 0f
        val hopFrames = (sampleRate * 0.02f).roundToInt().coerceAtLeast(64) // 20ms hop
        val frameCount = (totalFrames / hopFrames).coerceAtLeast(1)
        val rmsFrames = FloatArray(frameCount)

        for (f in 0 until frameCount) {
            val startFrame = f * hopFrames
            val endFrame = minOf(totalFrames, startFrame + hopFrames)
            var frameSq = 0.0
            var count = 0
            for (i in startFrame until endFrame) {
                val baseIdx = i * ch
                var mono = 0f
                for (c in 0 until ch) {
                    mono += samples[baseIdx + c]
                }
                mono /= ch.toFloat()
                val absVal = abs(mono)
                if (absVal > peakLinear) peakLinear = absVal
                val sq = (mono * mono).toDouble()
                sumSq += sq
                frameSq += sq
                count++
            }
            rmsFrames[f] = if (count > 0) sqrt(frameSq / count).toFloat() else 0f
        }

        val meanSquare = (sumSq / totalFrames.coerceAtLeast(1)).coerceAtLeast(1e-10)
        val globalRms = sqrt(meanSquare).toFloat().coerceAtLeast(1e-5f)
        val integratedLufs = (-0.691 + 10.0 * log10(meanSquare)).toFloat().coerceIn(-60f, 0f)
        val dynamicRangeDb = if (peakLinear > 1e-5f) {
            (20f * log10(peakLinear / globalRms)).coerceIn(0f, 36f)
        } else 0f

        // Positive half-wave rectified energy flux onset curve
        val onset = FloatArray(frameCount)
        for (i in 1 until frameCount) {
            onset[i] = (rmsFrames[i] - rmsFrames[i - 1]).coerceAtLeast(0f)
        }

        // Autocorrelation over 68..176 BPM
        val estimatedBpm = estimateBpmFromOnsetEnvelope(onset, hopDurationSec = hopFrames.toFloat() / sampleRate.toFloat())
        val beatIntervalMs = (60_000f / estimatedBpm).toLong().coerceIn(300L, 1000L)

        // Detect intro cue (first frame rising above -28 dB relative to peak or 0.18 * globalRms)
        val silenceThreshold = max(0.015f, globalRms * 0.20f)
        val introFrame = rmsFrames.indexOfFirst { it >= silenceThreshold }.coerceAtLeast(0)
        val introCueMs = (startOffsetMs.coerceAtLeast(0L) + ((introFrame * hopFrames * 1000L) / sampleRate))
            .coerceAtMost(8000L)

        // Default outro cue: trim silent tail or prepare last 6 seconds
        val safeDurMs = if (trackDurationMs > 0L) trackDurationMs else (totalFrames * 1000L) / sampleRate
        val outroCueMs = max(0L, safeDurMs - 6000L)

        return ObsidianTrackAnalysis(
            trackId = trackId,
            estimatedBpm = estimatedBpm,
            beatIntervalMs = beatIntervalMs,
            integratedLufs = integratedLufs,
            peakLinear = peakLinear.coerceIn(0f, 1.5f),
            introCueMs = introCueMs,
            outroCueMs = outroCueMs,
            dynamicRangeDb = dynamicRangeDb,
            isFromDecodedPcm = true
        )
    }

    private fun estimateBpmFromOnsetEnvelope(onset: FloatArray, hopDurationSec: Float): Float {
        if (onset.size < 40 || hopDurationSec <= 0f) return 120f
        val minLag = ((60f / 176f) / hopDurationSec).roundToInt().coerceAtLeast(1)
        val maxLag = ((60f / 68f) / hopDurationSec).roundToInt().coerceAtMost(onset.size / 2)
        if (maxLag <= minLag) return 120f

        var bestLag = -1
        var bestScore = 0.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val upper = onset.size - lag
            for (i in 0 until upper) {
                corr += onset[i].toDouble() * onset[i + lag].toDouble()
            }
            val normalized = corr / upper.coerceAtLeast(1)
            if (normalized > bestScore) {
                bestScore = normalized
                bestLag = lag
            }
        }
        if (bestLag <= 0 || bestScore <= 1e-7) return 120f
        var rawBpm = 60f / (bestLag * hopDurationSec)
        while (rawBpm < 75f) rawBpm *= 2f
        while (rawBpm > 168f) rawBpm /= 2f
        return rawBpm.coerceIn(68f, 176f)
    }

    fun defaultFallbackAnalysis(
        trackId: Long,
        durationMs: Long,
        isFromDecodedPcm: Boolean = false
    ): ObsidianTrackAnalysis {
        return ObsidianTrackAnalysis(
            trackId = trackId,
            estimatedBpm = 120f,
            beatIntervalMs = 500L,
            integratedLufs = -14.0f,
            peakLinear = 0.92f,
            introCueMs = 0L,
            outroCueMs = max(0L, durationMs - 6000L),
            dynamicRangeDb = 9.0f,
            isFromDecodedPcm = isFromDecodedPcm
        )
    }

    private fun buildCacheKey(track: DownloadedTrack): String {
        return "${track.id}_${track.localFilePath.hashCode()}"
    }
}
