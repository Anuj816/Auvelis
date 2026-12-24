package com.anuj.obsidian.audio.diagnostics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import com.anuj.obsidian.audio.usb.UsbDacInfo
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

internal object AndroidNativeAudioProbeExecutor : NativeAudioProbeExecutor {

    override fun captureSnapshot(
        context: Context,
        lowLatencyPipelineEnabled: Boolean
    ): AudioLatencySnapshot {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nativeSampleRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()?.coerceIn(8000, 384000) ?: 48000
        val halFrames = am?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
            ?.toIntOrNull()?.coerceIn(64, 4096) ?: 256
        val halPeriodMs = ((halFrames.toFloat() / nativeSampleRate.toFloat()) * 1000f * 10f).roundToInt() / 10f
        val sysLatencyMs = querySystemOutputLatencyMs(am)
        val dacInfo: UsbDacInfo = UsbDacOutputManager.dacInfo.value

        val observedUnderruns = maxOf(
            dacInfo.audioUnderrunCount,
            AudioLatencyDiagnosticEngine.getObservedUnderrunCount()
        )
        val bufferCfg = AudioBufferConfigEvaluator.evaluate(context, observedUnderruns)

        return AudioLatencySnapshot(
            outputDeviceName = dacInfo.deviceName.ifBlank { dacInfo.classification.label },
            routeClassification = dacInfo.classification,
            nativeSampleRateHz = nativeSampleRate,
            halFramesPerBuffer = halFrames,
            halPeriodLatencyMs = halPeriodMs,
            systemOutputLatencyMs = sysLatencyMs,
            activeSinkSampleRateHz = if (dacInfo.actualSinkSampleRateHz > 0) dacInfo.actualSinkSampleRateHz else nativeSampleRate,
            activeSinkBitDepthLabel = dacInfo.currentStreamBitDepth.ifBlank { "16-bit" },
            configuredExoMinBufferMs = bufferCfg.minPcmBufferMs,
            configuredExoMaxBufferMs = bufferCfg.maxPcmBufferMs,
            lowLatencyPipelineEnabled = lowLatencyPipelineEnabled,
            isApi34BitPerfectActive = dacInfo.isApi34BitPerfectMixerActive,
            observedUnderruns = observedUnderruns
        )
    }

    override suspend fun probeProfile(
        context: Context,
        profile: BufferTestProfile,
        snapshot: AudioLatencySnapshot
    ): BufferBenchmarkResult = withContext(Dispatchers.IO) {
        val channelMask = AudioFormat.CHANNEL_OUT_STEREO
        val channelCount = 2
        val bytesPerSample = when (profile.encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            else -> 2
        }
        val frameSizeBytes = channelCount * bytesPerSample

        val minBytes = runCatching {
            AudioTrack.getMinBufferSize(profile.sampleRateHz, channelMask, profile.encoding)
        }.getOrDefault(AudioTrack.ERROR_BAD_VALUE)

        if (minBytes <= 0) {
            return@withContext BufferBenchmarkResult(
                profileId = profile.id,
                label = profile.label,
                sampleRateHz = profile.sampleRateHz,
                encodingLabel = profile.encodingLabel,
                isHighResolution = profile.isHighResolution,
                minHalBufferFrames = 0,
                requestedBufferFrames = profile.requestedBufferFrames,
                allocatedBufferFrames = 0,
                bufferPeriodMs = 0f,
                measuredOutputLatencyMs = 0f,
                halCreateLatencyMs = 0f,
                avgWriteTimeMs = 0f,
                maxWriteTimeMs = 0f,
                writeJitterMs = 0f,
                dspFrameBudgetMs = 0f,
                realtimeDeadlineMs = 0f,
                underrunDelta = 0,
                status = BufferProbeStatus.UNSUPPORTED,
                bottleneckNote = "AudioTrack.getMinBufferSize rejected ${profile.sampleRateHz / 1000} kHz ${profile.encodingLabel} (code $minBytes)"
            )
        }

        val minHalFrames = max(1, minBytes / frameSizeBytes)
        val requestedBytes = profile.requestedBufferFrames * frameSizeBytes
        val bufferBytes = max(minBytes, requestedBytes).let { raw ->
            val remainder = raw % frameSizeBytes
            if (remainder == 0) raw else raw + (frameSizeBytes - remainder)
        }

        val prevPriority = Process.getThreadPriority(Process.myTid())
        var track: AudioTrack? = null
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }

            val createStartNs = System.nanoTime()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(profile.sampleRateHz)
                .setEncoding(profile.encoding)
                .setChannelMask(channelMask)
                .build()
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(
                    if (profile.lowLatencyMode) {
                        AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
                    } else {
                        AudioTrack.PERFORMANCE_MODE_NONE
                    }
                )
            }
            track = builder.build()
            val createElapsedMs = (System.nanoTime() - createStartNs) / 1_000_000f

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                return@withContext BufferBenchmarkResult(
                    profileId = profile.id,
                    label = profile.label,
                    sampleRateHz = profile.sampleRateHz,
                    encodingLabel = profile.encodingLabel,
                    isHighResolution = profile.isHighResolution,
                    minHalBufferFrames = minHalFrames,
                    requestedBufferFrames = profile.requestedBufferFrames,
                    allocatedBufferFrames = 0,
                    bufferPeriodMs = 0f,
                    measuredOutputLatencyMs = 0f,
                    halCreateLatencyMs = createElapsedMs,
                    avgWriteTimeMs = 0f,
                    maxWriteTimeMs = 0f,
                    writeJitterMs = 0f,
                    dspFrameBudgetMs = 0f,
                    realtimeDeadlineMs = 0f,
                    underrunDelta = 0,
                    status = BufferProbeStatus.UNSUPPORTED,
                    bottleneckNote = "AudioTrack failed native initialization for ${profile.sampleRateHz / 1000} kHz ${profile.encodingLabel}"
                )
            }

            // Route to active USB DAC when connected so probe reflects real external hardware path
            UsbDacOutputManager.applyDirectRouting(track)
            track.setVolume(0f)

            val allocatedFrames = track.bufferSizeInFrames.coerceAtLeast(minHalFrames)
            val bufferPeriodMs = (allocatedFrames.toFloat() * 1000f) / profile.sampleRateHz.toFloat()
            val chunkFrames = minOf(allocatedFrames, max(256, profile.requestedBufferFrames / 2)).coerceIn(256, 4096)
            val deadlineMs = (chunkFrames.toFloat() * 1000f) / profile.sampleRateHz.toFloat()

            val silentBytes = ByteArray(chunkFrames * frameSizeBytes)
            val underrunsBefore = track.underrunCount

            track.play()

            val writeDurationsMs = mutableListOf<Float>()
            var totalWrittenFrames = 0L
            val timestamp = AudioTimestamp()
            var measuredLatencyMs: Float? = null

            // 1 prime chunk + 3 timed chunks to exercise native AudioFlinger ring buffer
            val iterations = 4
            for (iter in 0 until iterations) {
                val writeStartNs = System.nanoTime()
                val writtenBytes = track.write(silentBytes, 0, silentBytes.size, AudioTrack.WRITE_BLOCKING)
                val writeElapsedMs = (System.nanoTime() - writeStartNs) / 1_000_000f
                if (writtenBytes > 0) {
                    totalWrittenFrames += (writtenBytes / frameSizeBytes)
                    if (iter > 0) {
                        writeDurationsMs += writeElapsedMs
                    }
                }
                if (iter >= 1 && track.getTimestamp(timestamp)) {
                    val queuedFrames = (totalWrittenFrames - timestamp.framePosition).coerceAtLeast(0L)
                    val frameDelayMs = (queuedFrames * 1000.0) / profile.sampleRateHz.toDouble()
                    val ageMs = ((System.nanoTime() - timestamp.nanoTime) / 1_000_000.0).coerceIn(0.0, 250.0)
                    val total = (frameDelayMs + ageMs).toFloat()
                    if (total.isFinite() && total > 0f && total < 2000f) {
                        measuredLatencyMs = total
                    }
                }
            }

            val underrunsAfter = track.underrunCount
            val underrunDelta = (underrunsAfter - underrunsBefore).coerceAtLeast(0)

            val finalLatencyMs = measuredLatencyMs ?: run {
                val headPos = track.playbackHeadPosition.toLong().coerceAtLeast(0L)
                val queuedFrames = (totalWrittenFrames - headPos).coerceIn(0L, allocatedFrames.toLong() * 2L)
                val queueMs = (queuedFrames.toFloat() * 1000f) / profile.sampleRateHz.toFloat()
                val baseSystemMs = snapshot.systemOutputLatencyMs ?: snapshot.halPeriodLatencyMs
                (queueMs + baseSystemMs).coerceAtLeast(bufferPeriodMs)
            }

            val avgWriteMs = if (writeDurationsMs.isNotEmpty()) writeDurationsMs.average().toFloat() else 0f
            val maxWriteMs = writeDurationsMs.maxOrNull() ?: 0f
            val minWriteMs = writeDurationsMs.minOrNull() ?: 0f
            val jitterMs = (maxWriteMs - minWriteMs).coerceAtLeast(0f)

            val dspCostMs = measureFloat32DspBudgetMs(
                sampleRateHz = profile.sampleRateHz,
                targetBufferFrames = allocatedFrames
            )

            val bottleneckReason = when {
                underrunDelta > 0 ->
                    "Native AudioTrack reported $underrunDelta underrun(s) at ${profile.sampleRateHz / 1000} kHz"
                maxWriteMs > deadlineMs * 0.90f && writeDurationsMs.size >= 2 ->
                    "Blocking write spike (${AudioLatencyDiagnosticEngine.round1(maxWriteMs)} ms >= ${AudioLatencyDiagnosticEngine.round1(deadlineMs)} ms deadline)"
                dspCostMs > bufferPeriodMs * 0.50f ->
                    "Float32 DSP processing (${AudioLatencyDiagnosticEngine.round2(dspCostMs)} ms) exceeds 50% of real-time period"
                profile.lowLatencyMode && allocatedFrames > profile.requestedBufferFrames * 1.75f ->
                    "HAL upscaled fast buffer to ${allocatedFrames}f (requested ${profile.requestedBufferFrames}f)"
                else -> null
            }

            val status = if (bottleneckReason != null) BufferProbeStatus.BOTTLENECK else BufferProbeStatus.OPTIMAL

            return@withContext BufferBenchmarkResult(
                profileId = profile.id,
                label = profile.label,
                sampleRateHz = profile.sampleRateHz,
                encodingLabel = profile.encodingLabel,
                isHighResolution = profile.isHighResolution,
                minHalBufferFrames = minHalFrames,
                requestedBufferFrames = profile.requestedBufferFrames,
                allocatedBufferFrames = allocatedFrames,
                bufferPeriodMs = bufferPeriodMs,
                measuredOutputLatencyMs = finalLatencyMs,
                halCreateLatencyMs = createElapsedMs,
                avgWriteTimeMs = avgWriteMs,
                maxWriteTimeMs = maxWriteMs,
                writeJitterMs = jitterMs,
                dspFrameBudgetMs = dspCostMs,
                realtimeDeadlineMs = deadlineMs,
                underrunDelta = underrunDelta,
                status = status,
                bottleneckNote = bottleneckReason
            )
        } catch (t: Throwable) {
            return@withContext BufferBenchmarkResult(
                profileId = profile.id,
                label = profile.label,
                sampleRateHz = profile.sampleRateHz,
                encodingLabel = profile.encodingLabel,
                isHighResolution = profile.isHighResolution,
                minHalBufferFrames = minHalFrames,
                requestedBufferFrames = profile.requestedBufferFrames,
                allocatedBufferFrames = 0,
                bufferPeriodMs = 0f,
                measuredOutputLatencyMs = 0f,
                halCreateLatencyMs = 0f,
                avgWriteTimeMs = 0f,
                maxWriteTimeMs = 0f,
                writeJitterMs = 0f,
                dspFrameBudgetMs = 0f,
                realtimeDeadlineMs = 0f,
                underrunDelta = 0,
                status = BufferProbeStatus.UNSUPPORTED,
                bottleneckNote = t.message ?: "AudioTrack exception"
            )
        } finally {
            // Separate guards: pause/flush on an uninitialized track throws, and must not
            // skip release() (native leak per failed profile).
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.release() }
            runCatching { Process.setThreadPriority(prevPriority) }
        }
    }

    private fun querySystemOutputLatencyMs(am: AudioManager?): Float? {
        if (am == null) return null
        return runCatching {
            val method = AudioManager::class.java.getMethod("getOutputLatency", Int::class.javaPrimitiveType)
            val result = (method.invoke(am, AudioManager.STREAM_MUSIC) as? Int) ?: return@runCatching null
            if (result in 1..2000) result.toFloat() else null
        }.getOrNull()
    }

    /**
     * Measures real Float32 stereo DSP CPU budget through 5 cascaded RBJ biquad stages
     * for the probed buffer frame count, ensuring zero allocation in the audio inner loop.
     */
    private fun measureFloat32DspBudgetMs(sampleRateHz: Int, targetBufferFrames: Int): Float {
        val sampleFrames = targetBufferFrames.coerceIn(256, 4096)
        val filters = Array(5) { idx ->
            ObsidianBiquadFilter().apply {
                configure(
                    type = ObsidianBiquadFilter.Type.PEAKING,
                    centerFreqHz = 62.5f * (1 shl idx),
                    sampleRate = sampleRateHz.toFloat(),
                    gainDb = 2.5f,
                    q = 1.4f
                )
            }
        }
        val bufL = FloatArray(sampleFrames) { if (it % 2 == 0) 0.25f else -0.25f }
        val bufR = FloatArray(sampleFrames) { if (it % 2 == 0) -0.25f else 0.25f }

        val startNs = System.nanoTime()
        for (i in 0 until sampleFrames) {
            var l = bufL[i]
            var r = bufR[i]
            for (f in filters) {
                l = f.processLeft(l)
                r = f.processRight(r)
            }
            bufL[i] = l
            bufR[i] = r
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
        val scaleFactor = targetBufferFrames.toFloat() / sampleFrames.toFloat()
        return (elapsedMs * scaleFactor).coerceAtLeast(0.01f)
    }
}
