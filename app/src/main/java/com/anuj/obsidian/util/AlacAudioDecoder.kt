package com.anuj.obsidian.util

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * Structured outcome of an ALAC decode operation, carrying full audio format telemetry on success
 * or an explicit diagnostic reason on failure.
 */
sealed class AlacDecodeResult {
    data class Success(
        val wavFile: File,
        val sampleRate: Int,
        val channels: Int,
        val sourceBitDepth: Int,
        val outputBitDepth: Int,
        val totalFrames: Long,
        val decoderUsed: String,
        val fromCache: Boolean
    ) : AlacDecodeResult()

    data class Failure(
        val reason: String,
        val isNotAlac: Boolean = false,
        val cause: Throwable? = null
    ) : AlacDecodeResult()
}

/**
 * Production ALAC (Apple Lossless Audio Codec) detection, inspection, and lossless PCM/WAV
 * decoding pipeline.
 *
 * Pipeline architecture:
 * 1. Strict container-level identification via [AlacContainerParser] (ISO-BMFF `stsd -> alac`
 *    and Apple CAF `desc == 'alac'` + `kuki`). Never relies on raw `"alac"` byte scans,
 *    `.m4a` extension assumptions, or `csd-0` size heuristics.
 * 2. Optional Android `MediaCodec` (`audio/alac`) fast-path for MP4/M4A when available AND
 *    verified to preserve the source sample rate, channel count, and bit depth without
 *    downsampling, downmixing, or silent 24-bit -> 16-bit truncation, with strict EOS validation.
 * 3. Proven Apple Open Source ALAC Reference Decoder (Apache License 2.0):
 *    - Primary: Native C/C++ `libobsidian_alac.so` via [AlacNativeDecoder] JNI bridge.
 *    - Fallback / JVM: Bit-identical Kotlin port [AppleAlacReferenceDecoder].
 * 4. Atomic `.tmp` -> `.wav` caching in `cacheDir/alac_pcm` with per-source single-flight
 *    deduplication, source-modification invalidation, and structural WAV verification.
 */
object AlacAudioDecoder {
    private const val TAG = "AlacAudioDecoder"
    private const val CACHE_SUBDIR = "alac_pcm"
    private const val CACHE_SCHEMA_VERSION = "v3"
    private const val MAX_CACHE_BYTES = 256L * 1024L * 1024L // 256 MB LRU budget
    private const val MAX_WAV_DATA_BYTES = 0xFFFF_FF00L // 32-bit RIFF/WAVE data chunk ceiling
    private const val PCM_24BIT_PACKED_ENCODING = 21 // AudioFormat.ENCODING_PCM_24BIT_PACKED (API 31)
    private const val PCM_32BIT_ENCODING = 22 // AudioFormat.ENCODING_PCM_32BIT (API 31)
    private const val MAX_MEDIACODEC_EMPTY_RETRIES = 400
    private const val MAX_DIAGNOSTIC_ENTRIES = 64

    private val DEFINITELY_NON_ALAC_FORMATS = setOf(
        "FLAC", "MP3", "WAV", "OGG", "OPUS", "WEBM", "AAC", "AIFF", "AIF", "DSF", "DFF", "WMA", "APE"
    )

    private class LockEntry {
        val lock = ReentrantLock()
        val refCount = AtomicInteger(0)
    }

    private val inFlightLocks = ConcurrentHashMap<String, LockEntry>()
    private val lastFailureDiagnostics = ConcurrentHashMap<String, String>()

    @Volatile
    private var cachedSystemAlacCodecAvailable: Boolean? = null

    fun isDefinitelyNonAlacFormat(format: String?): Boolean {
        val normalized = format?.trim()?.uppercase() ?: return false
        return normalized in DEFINITELY_NON_ALAC_FORMATS
    }

    fun getLastFailureDiagnostic(sourcePath: String): String? {
        if (sourcePath.isBlank()) return null
        return lastFailureDiagnostics[sourcePath.trim()]
    }

    fun clearLastFailureDiagnostic(sourcePath: String) {
        if (sourcePath.isBlank()) return
        lastFailureDiagnostics.remove(sourcePath.trim())
    }

    private fun recordFailureDiagnostic(sourcePath: String, reason: String) {
        val key = sourcePath.trim()
        if (key.isEmpty()) return
        if (lastFailureDiagnostics.size >= MAX_DIAGNOSTIC_ENTRIES) {
            lastFailureDiagnostics.clear()
        }
        lastFailureDiagnostics[key] = reason
    }

    /**
     * Inspects a local file path, `file://` URI, or SAF/MediaStore `content://` URI using strict
     * container parsing (MP4/M4A/MOV `stsd->alac` and CAF `desc=='alac'`).
     */
    fun inspectAlacFile(context: Context, filePathOrUri: String): AlacInspectResult {
        if (filePathOrUri.isBlank()) {
            return AlacInspectResult.Invalid("Empty audio source path")
        }
        if (filePathOrUri.startsWith("http://", ignoreCase = true) ||
            filePathOrUri.startsWith("https://", ignoreCase = true)
        ) {
            return AlacInspectResult.NotAlac()
        }
        return AlacContainerParser.inspect(context, filePathOrUri)
    }

    /**
     * Strictly determines whether [filePathOrUri] contains a valid ALAC audio track.
     * Returns `false` for AAC `.m4a` files (even if metadata/lyrics contain the text `"alac"`),
     * LPCM `.caf` files, and corrupt/truncated files.
     */
    fun isAlacFile(context: Context, filePathOrUri: String): Boolean {
        return inspectAlacFile(context, filePathOrUri) is AlacInspectResult.Alac
    }

    /**
     * Extracts and validates the canonical 24-byte `ALACSpecificConfig` from an MP4/M4A/MOV or
     * CAF ALAC file/URI using real container atom/chunk parsing.
     */
    fun extractAlacCookie(context: Context, sourcePath: String): ByteArray? {
        val res = inspectAlacFile(context, sourcePath)
        return (res as? AlacInspectResult.Alac)?.info?.config?.rawCookie?.copyOf()
    }

    /**
     * Checks whether the Android device exposes a system `MediaCodec` decoder for `audio/alac`.
     */
    fun isSystemAlacCodecAvailable(): Boolean {
        cachedSystemAlacCodecAvailable?.let { return it }
        val available = try {
            val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
            codecList.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("audio/alac", ignoreCase = true) }
            }
        } catch (_: Throwable) {
            false
        }
        cachedSystemAlacCodecAvailable = available
        return available
    }

    /**
     * Backward-compatible convenience entry point returning the decoded lossless WAV [File],
     * or `null` on failure (with full diagnostic stored in [getLastFailureDiagnostic]).
     */
    fun decodeAlacToWav(context: Context, sourcePath: String): File? {
        return when (val result = decodeAlacWithDiagnostics(context, sourcePath)) {
            is AlacDecodeResult.Success -> result.wavFile
            is AlacDecodeResult.Failure -> null
        }
    }

    /**
     * Decodes an ALAC source (local file, `file://`, or SAF/MediaStore `content://` URI) to a
     * verified, lossless WAV file preserving the exact source sample rate, channel layout, and
     * bit depth (16/20->24/24/32-bit).
     *
     * Thread-safe and cancellation-aware: concurrent calls for the same source coalesce behind
     * a per-source lock and share the atomically committed WAV cache entry.
     */
    fun decodeAlacWithDiagnostics(
        context: Context,
        sourcePath: String,
        allowMediaCodec: Boolean = true,
        preferNative: Boolean = true,
        isCancelled: () -> Boolean = { false }
    ): AlacDecodeResult {
        val trimmed = sourcePath.trim()
        if (trimmed.isBlank()) {
            return AlacDecodeResult.Failure("Empty ALAC source path").also {
                recordFailureDiagnostic(trimmed, it.reason)
            }
        }
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            return AlacDecodeResult.Failure("ALAC decode cancelled")
        }

        // 1. Open source & perform strict container inspection
        val source = AlacContainerParser.openSource(context, trimmed)
        if (source == null) {
            val msg = "Unable to open ALAC audio source"
            recordFailureDiagnostic(trimmed, msg)
            return AlacDecodeResult.Failure(msg)
        }

        val inspectResult = try {
            AlacContainerParser.inspect(source)
        } catch (ce: CancellationException) {
            source.close()
            throw ce
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) {
                source.close()
                throw t
            }
            source.close()
            val msg = "Failed to inspect ALAC container: ${t.message ?: t.javaClass.simpleName}"
            recordFailureDiagnostic(trimmed, msg)
            return AlacDecodeResult.Failure(msg, cause = t)
        }

        val trackInfo = when (inspectResult) {
            is AlacInspectResult.Alac -> inspectResult.info
            is AlacInspectResult.NotAlac -> {
                source.close()
                val codecDesc = inspectResult.detectedCodec?.let { " (codec: $it)" }.orEmpty()
                val msg = "Audio source is not ALAC$codecDesc"
                return AlacDecodeResult.Failure(msg, isNotAlac = true)
            }

            is AlacInspectResult.Invalid -> {
                source.close()
                recordFailureDiagnostic(trimmed, inspectResult.reason)
                return AlacDecodeResult.Failure(inspectResult.reason)
            }
        }

        val config = trackInfo.config
        val cacheDir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val sourceStamp = resolveSourceCacheIdentity(context, trimmed, trackInfo.sourceSizeBytes)
        val cacheKey = buildCacheKey(sourceStamp, config)
        val cachedWav = File(cacheDir, "alac_dec_$cacheKey.wav")

        // Acquire per-source single-flight lock so concurrent requests decode only once
        val lockEntry = acquireLockEntry(cacheKey)
        try {
            lockEntry.lock.lock()
            try {
                source.use { openSource ->
                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        return AlacDecodeResult.Failure("ALAC decode cancelled")
                    }

                    // 2. Fast cache hit (structurally verified against current source identity)
                    if (isValidCachedWav(cachedWav, config)) {
                        cachedWav.setLastModified(System.currentTimeMillis())
                        clearLastFailureDiagnostic(trimmed)
                        val totalFrames = computeWavFrameCount(cachedWav, config)
                        return AlacDecodeResult.Success(
                            wavFile = cachedWav,
                            sampleRate = config.sampleRate,
                            channels = config.numChannels,
                            sourceBitDepth = config.bitDepth,
                            outputBitDepth = config.outputPcmBitDepth,
                            totalFrames = totalFrames,
                            decoderUsed = "cache",
                            fromCache = true
                        )
                    } else if (cachedWav.exists()) {
                        runCatching { cachedWav.delete() }
                    }

                    // 3. Optional MediaCodec path (MP4/M4A only, strictly quality-verified)
                    if (allowMediaCodec &&
                        trackInfo.containerType == AlacContainerType.MP4_M4A &&
                        isSystemAlacCodecAvailable()
                    ) {
                        val mcTempFile = File(cacheDir, "alac_mc_${cacheKey}_${UUID.randomUUID()}.tmp")
                        try {
                            val mcOutcome = tryDecodeWithMediaCodec(
                                context = context,
                                sourcePath = trimmed,
                                config = config,
                                outFile = mcTempFile,
                                isCancelled = isCancelled
                            )
                            if (mcOutcome != null) {
                                val committed = commitValidatedWav(
                                    tempFile = mcTempFile,
                                    targetFile = cachedWav,
                                    expectedSampleRate = mcOutcome.sampleRate,
                                    expectedChannels = mcOutcome.channels,
                                    expectedBitDepth = mcOutcome.outputBitDepth
                                )
                                if (committed) {
                                    clearLastFailureDiagnostic(trimmed)
                                    pruneCacheIfNeeded(cacheDir, protectedFile = cachedWav)
                                    return AlacDecodeResult.Success(
                                        wavFile = cachedWav,
                                        sampleRate = mcOutcome.sampleRate,
                                        channels = mcOutcome.channels,
                                        sourceBitDepth = config.bitDepth,
                                        outputBitDepth = mcOutcome.outputBitDepth,
                                        totalFrames = mcOutcome.totalFrames,
                                        decoderUsed = "mediacodec-alac",
                                        fromCache = false
                                    )
                                }
                            }
                        } catch (ce: CancellationException) {
                            runCatching { mcTempFile.delete() }
                            throw ce
                        } catch (t: Throwable) {
                            if (t is VirtualMachineError || t is LinkageError) {
                                runCatching { mcTempFile.delete() }
                                throw t
                            }
                            runCatching { Log.w(TAG, "MediaCodec ALAC path failed, falling back to Apple ALAC decoder: ${t.message}") }
                        } finally {
                            if (mcTempFile.exists()) {
                                runCatching { mcTempFile.delete() }
                            }
                        }
                    }

                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        return AlacDecodeResult.Failure("ALAC decode cancelled")
                    }

                    // 4. Verified Apple Open Source ALAC Reference Decoder (JNI native or Kotlin port)
                    val refTempFile = File(cacheDir, "alac_ref_${cacheKey}_${UUID.randomUUID()}.tmp")
                    try {
                        val refOutcome = decodeWithAppleReferenceDecoder(
                            source = openSource,
                            info = trackInfo,
                            outFile = refTempFile,
                            preferNative = preferNative,
                            isCancelled = isCancelled
                        )
                        when (refOutcome) {
                            is RefDecodeOutcome.Decoded -> {
                                val committed = commitValidatedWav(
                                    tempFile = refTempFile,
                                    targetFile = cachedWav,
                                    expectedSampleRate = config.sampleRate,
                                    expectedChannels = config.numChannels,
                                    expectedBitDepth = config.outputPcmBitDepth
                                )
                                if (!committed) {
                                    val msg = "Decoded ALAC WAV failed structural verification"
                                    recordFailureDiagnostic(trimmed, msg)
                                    return AlacDecodeResult.Failure(msg)
                                }
                                clearLastFailureDiagnostic(trimmed)
                                pruneCacheIfNeeded(cacheDir, protectedFile = cachedWav)
                                return AlacDecodeResult.Success(
                                    wavFile = cachedWav,
                                    sampleRate = config.sampleRate,
                                    channels = config.numChannels,
                                    sourceBitDepth = config.bitDepth,
                                    outputBitDepth = config.outputPcmBitDepth,
                                    totalFrames = refOutcome.totalFrames,
                                    decoderUsed = refOutcome.decoderName,
                                    fromCache = false
                                )
                            }

                            is RefDecodeOutcome.Failed -> {
                                recordFailureDiagnostic(trimmed, refOutcome.reason)
                                return AlacDecodeResult.Failure(refOutcome.reason, cause = refOutcome.cause)
                            }
                        }
                    } finally {
                        if (refTempFile.exists()) {
                            runCatching { refTempFile.delete() }
                        }
                    }
                }
            } finally {
                lockEntry.lock.unlock()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            runCatching { ObsidianCrashLogger.logException(t, "AlacAudioDecoder.decodeAlacWithDiagnostics") }
            val msg = "ALAC decode failed: ${t.message ?: t.javaClass.simpleName}"
            recordFailureDiagnostic(trimmed, msg)
            return AlacDecodeResult.Failure(msg, cause = t)
        } finally {
            releaseLockEntry(cacheKey, lockEntry)
        }
    }

    // ============================================================================================
    // Verified Apple Open Source ALAC Reference Decoder Stage
    // ============================================================================================

    private sealed class RefDecodeOutcome {
        data class Decoded(val totalFrames: Long, val decoderName: String) : RefDecodeOutcome()
        data class Failed(val reason: String, val cause: Throwable? = null) : RefDecodeOutcome()
    }

    private fun decodeWithAppleReferenceDecoder(
        source: SeekableByteSource,
        info: AlacTrackInfo,
        outFile: File,
        preferNative: Boolean,
        isCancelled: () -> Boolean
    ): RefDecodeOutcome {
        val config = info.config
        val decoder = AlacNativeDecoder.open(config, config.rawCookie, preferNative = preferNative)
            ?: return RefDecodeOutcome.Failed("Failed to initialize Apple ALAC decoder for config (${config.bitDepth}-bit, ${config.sampleRate} Hz, ${config.numChannels}ch)")

        val bytesPerFrame = config.numChannels * config.outputBytesPerSample
        val maxPacketOutBytes = config.frameLength.toLong() * bytesPerFrame.toLong()
        if (bytesPerFrame <= 0 || maxPacketOutBytes <= 0L || maxPacketOutBytes > 64L * 1024L * 1024L) {
            decoder.close()
            return RefDecodeOutcome.Failed("ALAC frame buffer size out of bounds ($maxPacketOutBytes bytes)")
        }

        val pcmBuffer = ByteArray(maxPacketOutBytes.toInt())
        var remainingPriming = info.primingFrames.coerceAtLeast(0L)
        val maxValidFrames = if (info.totalValidFrames > 0L) info.totalValidFrames else Long.MAX_VALUE
        var totalWrittenFrames = 0L
        var totalWrittenBytes = 0L
        var decodedPackets = 0

        try {
            decoder.use { activeDecoder ->
                BufferedOutputStream(FileOutputStream(outFile), 65_536).use { out ->
                    // Reserve 44-byte RIFF/WAVE header (patched on completion)
                    out.write(ByteArray(44))

                    AlacContainerParser.forEachPacket(
                        source = source,
                        info = info,
                        isCancelled = isCancelled
                    ) { packetData, packetLength, packetIndex ->
                        if (isCancelled() || Thread.currentThread().isInterrupted) {
                            throw IOException("ALAC decode cancelled")
                        }
                        val framesInPacket = activeDecoder.decodePacket(
                            packetData = packetData,
                            packetLength = packetLength,
                            outPcm = pcmBuffer,
                            maxFrames = config.frameLength
                        )
                        if (framesInPacket <= 0 || framesInPacket > config.frameLength) {
                            throw IOException(
                                "Corrupt or unsupported ALAC frame at packet #$packetIndex (code=$framesInPacket)"
                            )
                        }
                        decodedPackets++

                        var startFrame = 0
                        var framesToWrite = framesInPacket
                        if (remainingPriming > 0L) {
                            val skip = minOf(remainingPriming, framesToWrite.toLong()).toInt()
                            startFrame += skip
                            framesToWrite -= skip
                            remainingPriming -= skip.toLong()
                        }

                        if (framesToWrite > 0 && totalWrittenFrames < maxValidFrames) {
                            val allowed = minOf(framesToWrite.toLong(), maxValidFrames - totalWrittenFrames).toInt()
                            if (allowed > 0) {
                                val byteOffset = startFrame * bytesPerFrame
                                val byteLen = allowed * bytesPerFrame
                                if (totalWrittenBytes + byteLen.toLong() > MAX_WAV_DATA_BYTES) {
                                    throw IOException("Decoded ALAC PCM exceeds 4 GB WAV container limit")
                                }
                                out.write(pcmBuffer, byteOffset, byteLen)
                                totalWrittenFrames += allowed.toLong()
                                totalWrittenBytes += byteLen.toLong()
                            }
                        }
                    }

                    out.flush()
                }

                if (isCancelled() || Thread.currentThread().isInterrupted) {
                    return RefDecodeOutcome.Failed("ALAC decode cancelled")
                }
                if (decodedPackets != info.totalPackets) {
                    return RefDecodeOutcome.Failed(
                        "Incomplete ALAC decode: decoded $decodedPackets of ${info.totalPackets} packets"
                    )
                }
                if (totalWrittenFrames <= 0L || totalWrittenBytes <= 0L) {
                    return RefDecodeOutcome.Failed("ALAC decoder produced zero audio samples")
                }

                patchWavHeader(
                    wavFile = outFile,
                    audioFormatTag = 1, // PCM
                    channels = config.numChannels,
                    sampleRate = config.sampleRate,
                    bitsPerSample = config.outputPcmBitDepth,
                    dataBytes = totalWrittenBytes
                )
                return RefDecodeOutcome.Decoded(totalWrittenFrames, activeDecoder.decoderName)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            return RefDecodeOutcome.Failed(
                reason = t.message ?: "ALAC software decode error",
                cause = t
            )
        }
    }

    // ============================================================================================
    // Repaired Android MediaCodec Fast-Path (Quality-Preserving, Strict EOS)
    // ============================================================================================

    private data class MediaCodecOutcome(
        val sampleRate: Int,
        val channels: Int,
        val outputBitDepth: Int,
        val totalFrames: Long
    )

    private fun mapAndroidPcmEncoding(pcmEncoding: Int): Pair<Int, Int>? {
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 1 to 16
            PCM_24BIT_PACKED_ENCODING -> 1 to 24
            PCM_32BIT_ENCODING -> 1 to 32
            AudioFormat.ENCODING_PCM_FLOAT -> 3 to 32
            else -> null
        }
    }

    private fun tryDecodeWithMediaCodec(
        context: Context,
        sourcePath: String,
        config: AlacSpecificConfig,
        outFile: File,
        isCancelled: () -> Boolean
    ): MediaCodecOutcome? {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor()
            if (sourcePath.startsWith("content://", ignoreCase = true) ||
                sourcePath.startsWith("file://", ignoreCase = true)
            ) {
                extractor.setDataSource(context, Uri.parse(sourcePath), null)
            } else {
                extractor.setDataSource(sourcePath)
            }

            var alacTrackIdx = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.equals("audio/alac", ignoreCase = true)) {
                    alacTrackIdx = i
                    trackFormat = fmt
                    break
                }
            }
            if (alacTrackIdx < 0 || trackFormat == null) return null

            // Request full-precision PCM encoding on Android 7+ when available
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val desiredEncoding = when (config.bitDepth) {
                    16 -> AudioFormat.ENCODING_PCM_16BIT
                    20, 24 -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PCM_24BIT_PACKED_ENCODING else AudioFormat.ENCODING_PCM_FLOAT
                    32 -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PCM_32BIT_ENCODING else AudioFormat.ENCODING_PCM_FLOAT
                    else -> AudioFormat.ENCODING_PCM_16BIT
                }
                trackFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, desiredEncoding)
            }

            extractor.selectTrack(alacTrackIdx)
            codec = MediaCodec.createDecoderByType("audio/alac")
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            var activeSampleRate = config.sampleRate
            var activeChannels = config.numChannels
            var activeAudioFormatTag = 1
            var activeBitsPerSample = 16
            var formatLocked = false

            fun inspectOutputFormat(fmt: MediaFormat): Boolean {
                val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    config.sampleRate
                }
                val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else {
                    config.numChannels
                }
                val enc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ) {
                    fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                val mapped = mapAndroidPcmEncoding(enc) ?: return false
                val (tag, bits) = mapped

                // Strict lossless quality gate: reject resampling, channel downmixing, or bit-depth downgrade
                if (sr != config.sampleRate) return false
                if (ch != config.numChannels) return false
                if (bits < config.bitDepth) return false

                if (formatLocked) {
                    if (sr != activeSampleRate || ch != activeChannels ||
                        tag != activeAudioFormatTag || bits != activeBitsPerSample
                    ) {
                        return false
                    }
                } else {
                    activeSampleRate = sr
                    activeChannels = ch
                    activeAudioFormatTag = tag
                    activeBitsPerSample = bits
                }
                return true
            }

            // Inspect initial output format before decoding starts
            if (!inspectOutputFormat(codec.outputFormat)) {
                return null
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputEosReceived = false
            var emptyOutputSpins = 0
            var totalPcmBytes = 0L
            var copyBuf = ByteArray(65_536)
            // No-progress deadline: a wedged codec must not spin the loop (each dequeue can
            // block 10s) forever holding the per-source decode lock. 60s without any input
            // consumed or output produced means wedged; fall through to the reference decoder.
            var lastProgressNs = System.nanoTime()

            BufferedOutputStream(FileOutputStream(outFile), 65_536).use { out ->
                out.write(ByteArray(44))

                while (!outputEosReceived) {
                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        return null
                    }

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx) ?: return null
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                                lastProgressNs = System.nanoTime()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            emptyOutputSpins = 0
                            lastProgressNs = System.nanoTime()
                            try {
                                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                if (!isConfig && bufferInfo.size > 0) {
                                    if (!formatLocked) {
                                        if (!inspectOutputFormat(codec.outputFormat)) return null
                                        formatLocked = true
                                    }
                                    val outBuf = codec.getOutputBuffer(outIdx) ?: return null
                                    if (bufferInfo.offset < 0 ||
                                        bufferInfo.offset + bufferInfo.size > outBuf.capacity()
                                    ) {
                                        return null
                                    }
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    if (copyBuf.size < bufferInfo.size) {
                                        copyBuf = ByteArray(bufferInfo.size)
                                    }
                                    outBuf.get(copyBuf, 0, bufferInfo.size)
                                    if (totalPcmBytes + bufferInfo.size.toLong() > MAX_WAV_DATA_BYTES) {
                                        return null
                                    }
                                    out.write(copyBuf, 0, bufferInfo.size)
                                    totalPcmBytes += bufferInfo.size.toLong()
                                }
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outputEosReceived = true
                                }
                            } finally {
                                codec.releaseOutputBuffer(outIdx, false)
                            }
                        }

                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            emptyOutputSpins = 0
                            if (!inspectOutputFormat(codec.outputFormat)) {
                                return null
                            }
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            emptyOutputSpins++
                            if (inputDone && emptyOutputSpins >= MAX_MEDIACODEC_EMPTY_RETRIES) {
                                // Never accept partial output without EOS
                                return null
                            }
                            if (System.nanoTime() - lastProgressNs > 60_000_000_000L) {
                                return null
                            }
                        }
                    }
                }
                out.flush()
            }

            // Strictly require both input & output EOS and complete frame-aligned PCM output
            if (!inputDone || !outputEosReceived || totalPcmBytes <= 0L) {
                return null
            }
            val bytesPerFrame = activeChannels * (activeBitsPerSample / 8)
            if (bytesPerFrame <= 0 || totalPcmBytes % bytesPerFrame.toLong() != 0L) {
                return null
            }

            patchWavHeader(
                wavFile = outFile,
                audioFormatTag = activeAudioFormatTag,
                channels = activeChannels,
                sampleRate = activeSampleRate,
                bitsPerSample = activeBitsPerSample,
                dataBytes = totalPcmBytes
            )
            return MediaCodecOutcome(
                sampleRate = activeSampleRate,
                channels = activeChannels,
                outputBitDepth = activeBitsPerSample,
                totalFrames = totalPcmBytes / bytesPerFrame.toLong()
            )
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor?.release() } catch (_: Throwable) {}
        }
    }

    // ============================================================================================
    // WAV Header, Validation, Atomic Commit & Cache Management
    // ============================================================================================

    private fun patchWavHeader(
        wavFile: File,
        audioFormatTag: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        dataBytes: Long
    ) {
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate.toLong() * blockAlign.toLong()
        val riffChunkSize = 36L + dataBytes

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        header.putInt(riffChunkSize.toInt())
        header.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
        header.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        header.putInt(16)
        header.putShort(audioFormatTag.toShort())
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate.toInt())
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())
        header.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        header.putInt(dataBytes.toInt())

        RandomAccessFile(wavFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
            raf.fd.sync()
        }
    }

    private fun commitValidatedWav(
        tempFile: File,
        targetFile: File,
        expectedSampleRate: Int,
        expectedChannels: Int,
        expectedBitDepth: Int
    ): Boolean {
        val validation = MediaFileValidator.validate(tempFile)
        if (!validation.isStructurallyValid ||
            validation.container != "WAV" ||
            validation.sampleRate != expectedSampleRate ||
            validation.channels != expectedChannels ||
            validation.bitDepth != expectedBitDepth ||
            tempFile.length() <= 44L
        ) {
            runCatching { tempFile.delete() }
            return false
        }

        if (tempFile.renameTo(targetFile)) {
            return true
        }
        // Fallback when target already existed on a filesystem that disallows overwrite rename
        if (targetFile.exists()) {
            runCatching { targetFile.delete() }
            if (tempFile.renameTo(targetFile)) {
                return true
            }
        }
        runCatching { tempFile.delete() }
        return false
    }

    private fun isValidCachedWav(cachedWav: File, config: AlacSpecificConfig): Boolean {
        if (!cachedWav.exists() || !cachedWav.isFile || cachedWav.length() <= 44L) return false
        val validation = MediaFileValidator.validate(cachedWav)
        return validation.isStructurallyValid &&
            validation.container == "WAV" &&
            validation.sampleRate == config.sampleRate &&
            validation.channels == config.numChannels &&
            (validation.bitDepth == config.outputPcmBitDepth || validation.bitDepth >= config.bitDepth)
    }

    private fun computeWavFrameCount(wavFile: File, config: AlacSpecificConfig): Long {
        val dataBytes = (wavFile.length() - 44L).coerceAtLeast(0L)
        val frameBytes = (config.numChannels * config.outputBytesPerSample).toLong()
        return if (frameBytes > 0L) dataBytes / frameBytes else 0L
    }

    private fun resolveSourceCacheIdentity(
        context: Context,
        sourcePath: String,
        inspectedSize: Long
    ): String {
        if (sourcePath.startsWith("content://", ignoreCase = true)) {
            val uri = Uri.parse(sourcePath)
            var queriedSize = inspectedSize
            var queriedModified = 0L
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(
                        OpenableColumns.SIZE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        MediaStore.MediaColumns.DATE_MODIFIED
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            queriedSize = cursor.getLong(sizeIdx)
                        }
                        val docModIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (docModIdx >= 0 && !cursor.isNull(docModIdx)) {
                            queriedModified = cursor.getLong(docModIdx)
                        } else {
                            val mediaModIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                            if (mediaModIdx >= 0 && !cursor.isNull(mediaModIdx)) {
                                queriedModified = cursor.getLong(mediaModIdx)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Provider may not expose optional columns; inspectedSize + URI still distinguishes entries
            }
            return "$sourcePath|$queriedSize|$queriedModified"
        }

        val file = if (sourcePath.startsWith("file://", ignoreCase = true)) {
            Uri.parse(sourcePath).path?.let(::File)
        } else {
            File(sourcePath)
        }
        if (file != null && file.exists()) {
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            return "$canonical|${file.length()}|${file.lastModified()}"
        }
        return "$sourcePath|$inspectedSize|0"
    }

    private fun buildCacheKey(sourceStamp: String, config: AlacSpecificConfig): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val payload = "$CACHE_SCHEMA_VERSION|$sourceStamp|${config.sampleRate}|${config.numChannels}|${config.bitDepth}|${config.frameLength}"
        val hash = digest.digest(payload.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(24)
        for (i in 0 until 12) {
            val b = hash[i].toInt() and 0xFF
            sb.append(HEX_CHARS[b ushr 4])
            sb.append(HEX_CHARS[b and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    private fun acquireLockEntry(key: String): LockEntry {
        while (true) {
            val entry = inFlightLocks.computeIfAbsent(key) { LockEntry() }
            val current = entry.refCount.get()
            if (current >= 0 && entry.refCount.compareAndSet(current, current + 1)) {
                return entry
            }
            // Entry is being evicted concurrently; retry
        }
    }

    private fun releaseLockEntry(key: String, entry: LockEntry) {
        if (entry.refCount.decrementAndGet() == 0) {
            if (entry.refCount.compareAndSet(0, -1)) {
                inFlightLocks.remove(key, entry)
            }
        }
    }

    private fun pruneCacheIfNeeded(cacheDir: File, protectedFile: File? = null) {
        try {
            val files = cacheDir.listFiles() ?: return
            val protectedCanonical = protectedFile?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

            // Clean up any abandoned .tmp files older than 10 minutes
            val staleCutoff = System.currentTimeMillis() - 10L * 60L * 1000L
            for (f in files) {
                if (f.name.endsWith(".tmp") && f.lastModified() < staleCutoff) {
                    runCatching { f.delete() }
                }
            }

            val wavFiles = files.filter { it.isFile && it.name.endsWith(".wav") }
            var totalBytes = wavFiles.sumOf { it.length() }
            if (totalBytes <= MAX_CACHE_BYTES) return

            val sortedByAge = wavFiles.sortedBy { it.lastModified() }
            for (candidate in sortedByAge) {
                if (totalBytes <= MAX_CACHE_BYTES) break
                val candCanonical = runCatching { candidate.canonicalPath }.getOrDefault(candidate.absolutePath)
                if (candCanonical == protectedCanonical) continue
                val len = candidate.length()
                if (candidate.delete()) {
                    totalBytes -= len
                }
            }
        } catch (e: Exception) {
            runCatching { ObsidianCrashLogger.logException(e, "AlacAudioDecoder.pruneCacheIfNeeded") }
        }
    }
}
