package com.anuj.obsidian.util

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * High-performance audio trimmer and ringtone creator engine for Obsidian.
 * Performs streaming WAV bitstream slicing with full RIFF chunk traversal,
 * multi-format MediaCodec decoding (PCM 8/16/24/32/Float -> 16-bit PCM),
 * smooth fade-in/fade-out filtering, and Android Scoped Storage MediaStore registration.
 */
object AudioCutterEngine {
    private const val TAG = "AudioCutterEngine"

    private const val PCM_ENC_24BIT_PACKED = 21 // AudioFormat.ENCODING_PCM_24BIT_PACKED (API 31+)
    private const val PCM_ENC_32BIT = 22        // AudioFormat.ENCODING_PCM_32BIT (API 31+)
    private val FILENAME_SANITIZE_REGEX = Regex("[^a-zA-Z0-9._-]")

    data class CutResult(
        val success: Boolean,
        val message: String,
        val outputFile: File? = null,
        val outputUri: Uri? = null,
        val savedTrack: DownloadedTrack? = null
    )

    internal data class WavInfo(
        val audioFormat: Int,
        val channels: Int,
        val sampleRate: Int,
        val blockAlign: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long
    )

    internal data class SliceMetadata(
        val success: Boolean,
        val sampleRate: Int = 44100,
        val channels: Int = 2,
        val bitsPerSample: Int = 16
    )

    suspend fun cutAndSaveAudio(
        context: Context,
        track: DownloadedTrack,
        startTimeMs: Long,
        endTimeMs: Long,
        preset: String, // "ringtone", "alarm", "notification", "mp3"
        fadeIn: Boolean,
        fadeOut: Boolean,
        onProgress: (Float) -> Unit = {}
    ): CutResult = withContext(Dispatchers.IO) {
        var destinationFile: File? = null
        try {
            if (endTimeMs - startTimeMs < 500L) {
                return@withContext CutResult(
                    success = false,
                    message = "Selected clip must be at least 1 second long."
                )
            }

            onProgress(0.1f)
            val sourceUri = resolveSourceUri(track)
            val sourceFile = if (sourceUri == null) resolveSourceFile(context, track) else resolveLocalNonContentFile(context, track)

            if (sourceUri == null && (sourceFile == null || !sourceFile.exists())) {
                return@withContext CutResult(
                    success = false,
                    message = "Could not locate audio source file for ${track.title}."
                )
            }

            onProgress(0.25f)
            val sliceDurationSec = ((endTimeMs - startTimeMs) / 1000L).coerceAtLeast(1L).toInt()

            val subDir = when (preset) {
                "ringtone" -> Environment.DIRECTORY_RINGTONES
                "alarm" -> Environment.DIRECTORY_ALARMS
                "notification" -> Environment.DIRECTORY_NOTIFICATIONS
                else -> Environment.DIRECTORY_MUSIC
            }

            val baseDir = (context.getExternalFilesDir(subDir) ?: File(context.filesDir, subDir)).apply {
                if (!exists()) mkdirs()
            }
            val sanitizedTitle = track.title
                .replace(FILENAME_SANITIZE_REGEX, "_")
                .trim('_')
                .ifEmpty { "obsidian_cut" }
                .take(40)
            val outputFileName = "${sanitizedTitle}_cut_${startTimeMs / 1000}s_${endTimeMs / 1000}s.wav"
            val outFile = File(baseDir, outputFileName)
            destinationFile = outFile

            onProgress(0.4f)
            val sliceResult = sliceAudio(
                context = context,
                sourceUri = sourceUri,
                sourceFile = sourceFile,
                destinationFile = outFile,
                startMs = startTimeMs,
                endMs = endTimeMs,
                fadeIn = fadeIn,
                fadeOut = fadeOut
            )

            if (!sliceResult.success || !outFile.exists() || outFile.length() < 100L) {
                runCatching { if (outFile.exists()) outFile.delete() }
                return@withContext CutResult(
                    success = false,
                    message = "Audio slicing failed to produce valid audio."
                )
            }

            onProgress(0.8f)

            // Register in public MediaStore using Scoped Storage (Q+) or DATA (pre-Q)
            val contentUri = registerWithMediaStore(context, outFile, outputFileName, track, preset, subDir)

            var systemConfigNote = ""
            if (preset != "mp3" && Settings.System.canWrite(context)) {
                contentUri?.let { uri ->
                    val ringtoneType = when (preset) {
                        "alarm" -> RingtoneManager.TYPE_ALARM
                        "notification" -> RingtoneManager.TYPE_NOTIFICATION
                        "ringtone" -> RingtoneManager.TYPE_RINGTONE
                        else -> null
                    }
                    if (ringtoneType != null && uri.scheme.equals("content", ignoreCase = true)) {
                        try {
                            RingtoneManager.setActualDefaultRingtoneUri(context, ringtoneType, uri)
                            systemConfigNote = " and applied as active ${preset.replaceFirstChar { it.uppercase() }}!"
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to apply system ringtone directly: ${e.message}")
                        }
                    }
                }
            }

            val rateKhz = if (sliceResult.sampleRate % 1000 == 0) {
                "${sliceResult.sampleRate / 1000} kHz"
            } else {
                "${formatFixed(sliceResult.sampleRate / 1000.0, 1)} kHz"
            }
            val kbps = (sliceResult.sampleRate * sliceResult.channels * sliceResult.bitsPerSample) / 1000

            val cutTrack = DownloadedTrack(
                title = "${track.title} (Cut ${sliceDurationSec}s)",
                artist = track.artist,
                album = "Auvelis Ringtones & Cuts",
                durationSeconds = sliceDurationSec,
                format = "WAV",
                bitDepth = "${sliceResult.bitsPerSample}-bit",
                sampleRate = rateKhz,
                bitrateKbps = kbps,
                albumArtUrl = track.albumArtUrl,
                localFilePath = outFile.absolutePath,
                fileSizeMb = (outFile.length() / (1024f * 1024f)),
                genre = if (preset == "mp3") track.genre else "Ringtone",
                tagsLoaded = true
            )

            try {
                com.anuj.obsidian.data.local.AppDatabase
                    .getDatabase(context, ObsidianApplication.applicationScope)
                    .trackDao()
                    .insertTrack(cutTrack)
            } catch (e: Exception) {
                Log.w(TAG, "Could not insert cut track into local library: ${e.message}")
            }

            onProgress(1.0f)
            val friendlyPreset = when (preset) {
                "ringtone" -> "Phone Ringtone"
                "alarm" -> "Alarm Sound"
                "notification" -> "Notification"
                else -> "WAV Audio"
            }

            CutResult(
                success = true,
                message = "Saved ${sliceDurationSec}s slice as $friendlyPreset$systemConfigNote",
                outputFile = outFile,
                outputUri = contentUri,
                savedTrack = cutTrack
            )
        } catch (e: CancellationException) {
            runCatching { destinationFile?.takeIf { it.exists() }?.delete() }
            throw e
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AudioCutterEngine.cutAndSaveAudio")
            Log.e(TAG, "Error cutting audio: ${e.message}", e)
            runCatching { destinationFile?.takeIf { it.exists() }?.delete() }
            CutResult(
                success = false,
                message = "Audio trimming failed: ${e.message ?: "Unknown error"}"
            )
        }
    }

    /**
     * Returns a direct `content://` Uri if the track uses MediaStore / SAF storage, avoiding
     * unnecessary full-file copies into cacheDir during preview & MediaCodec decoding.
     */
    fun resolveSourceUri(track: DownloadedTrack): Uri? {
        val raw = track.localFilePath.trim()
        return if (raw.startsWith("content://", ignoreCase = true)) {
            runCatching { Uri.parse(raw) }.getOrNull()
        } else {
            null
        }
    }

    private fun resolveLocalNonContentFile(context: Context, track: DownloadedTrack): File? {
        val rawPath = track.localFilePath.trim()
        if (rawPath.isNotBlank() && !rawPath.startsWith("content://", ignoreCase = true)) {
            val cleanPath = if (rawPath.startsWith("file://", ignoreCase = true)) {
                Uri.parse(rawPath).path ?: rawPath.removePrefix("file://")
            } else {
                rawPath
            }
            val f = File(cleanPath)
            if (f.exists() && f.length() > 1024L) return f
        }

        val cacheDir = File(context.cacheDir, "stream_cache")
        val candidateWav = File(cacheDir, "master_${track.id}.wav")
        if (candidateWav.exists() && candidateWav.length() > 1024L) return candidateWav

        val candidateFlac = File(cacheDir, "stream_${track.id}.flac")
        if (candidateFlac.exists() && candidateFlac.length() > 1024L) return candidateFlac

        return null
    }

    /**
     * Resolves a readable File for [track], copying `content://` streams into cache when a callers
     * explicitly requires a File path. Automatically prunes old `trim_cache` files.
     */
    fun resolveSourceFile(context: Context, track: DownloadedTrack): File? {
        resolveLocalNonContentFile(context, track)?.let { return it }

        val rawPath = track.localFilePath.trim()
        if (rawPath.startsWith("content://", ignoreCase = true)) {
            try {
                val trimCacheDir = File(context.cacheDir, "trim_cache").apply { mkdirs() }
                pruneOldTrimCache(trimCacheDir)
                val tempFile = File(trimCacheDir, "trim_src_${track.id}_${rawPath.hashCode()}.audio")
                if (tempFile.exists() && tempFile.length() > 1024L) return tempFile
                context.contentResolver.openInputStream(Uri.parse(rawPath))?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                if (tempFile.exists() && tempFile.length() > 1024L) return tempFile
            } catch (e: Exception) {
                Log.w(TAG, "Failed copying content:// URI for trimmer: ${e.message}")
            }
        }
        return null
    }

    private fun pruneOldTrimCache(dir: File) {
        val now = System.currentTimeMillis()
        val files = dir.listFiles() ?: return
        if (files.size <= 3) return
        files.sortedBy { it.lastModified() }
            .dropLast(3)
            .forEach { f ->
                if (now - f.lastModified() > 60_000L) {
                    runCatching { f.delete() }
                }
            }
    }

    private suspend fun sliceAudio(
        context: Context,
        sourceUri: Uri?,
        sourceFile: File?,
        destinationFile: File,
        startMs: Long,
        endMs: Long,
        fadeIn: Boolean,
        fadeOut: Boolean
    ): SliceMetadata {
        // Direct streaming WAV bitstream slice when we have a regular File that is uncompressed PCM WAV
        if (sourceFile != null && isWavFile(sourceFile)) {
            val wavMeta = sliceWavDirectly(sourceFile, destinationFile, startMs, endMs, fadeIn, fadeOut)
            if (wavMeta.success) return wavMeta
        }

        // Universal MediaExtractor + MediaCodec decode to 16-bit PCM WAV (handles FLAC/MP3/AAC/OGG/Opus/Float-WAV/content://)
        return try {
            sliceWithMediaCodec(context, sourceUri, sourceFile, destinationFile, startMs, endMs, fadeIn, fadeOut)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "MediaCodec slice failed: ${e.message}", e)
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            SliceMetadata(success = false)
        }
    }

    private fun isWavFile(file: File): Boolean {
        if (file.length() < 12) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(12)
                if (raf.read(magic) < 12) return false
                magic[0] == 'R'.code.toByte() && magic[1] == 'I'.code.toByte() &&
                    magic[2] == 'F'.code.toByte() && magic[3] == 'F'.code.toByte() &&
                    magic[8] == 'W'.code.toByte() && magic[9] == 'A'.code.toByte() &&
                    magic[10] == 'V'.code.toByte() && magic[11] == 'E'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun parseWavInfo(raf: RandomAccessFile): WavInfo? {
        val fileLength = raf.length()
        if (fileLength < 44L) return null
        raf.seek(0L)
        val riffHeader = ByteArray(12)
        if (raf.read(riffHeader) < 12) return null
        if (String(riffHeader, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(riffHeader, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            return null
        }

        var fmtFound = false
        var dataFound = false
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var blockAlign = 0
        var bitsPerSample = 0
        var dataOffset = 0L
        var dataSize = 0L

        var pos = 12L
        val chunkHeader = ByteArray(8)
        while (pos + 8L <= fileLength) {
            raf.seek(pos)
            if (raf.read(chunkHeader) < 8) break
            val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val chunkSize = ((chunkHeader[4].toInt() and 0xFF).toLong()) or
                (((chunkHeader[5].toInt() and 0xFF).toLong()) shl 8) or
                (((chunkHeader[6].toInt() and 0xFF).toLong()) shl 16) or
                (((chunkHeader[7].toInt() and 0xFF).toLong()) shl 24)
            val payloadPos = pos + 8L

            if (chunkId == "fmt " && chunkSize >= 16L && payloadPos + 16L <= fileLength) {
                audioFormat = raf.readShortLE().toInt() and 0xFFFF
                channels = raf.readShortLE().toInt() and 0xFFFF
                sampleRate = raf.readIntLE()
                raf.readIntLE() // byteRate
                blockAlign = raf.readShortLE().toInt() and 0xFFFF
                bitsPerSample = raf.readShortLE().toInt() and 0xFFFF
                fmtFound = true
            } else if (chunkId == "data") {
                dataOffset = payloadPos
                dataSize = chunkSize.coerceAtMost((fileLength - payloadPos).coerceAtLeast(0L))
                dataFound = true
                if (fmtFound) break
            }

            // RIFF chunks are word-aligned (even-byte boundary)
            val paddedSize = chunkSize + (chunkSize and 1L)
            val nextPos = payloadPos + paddedSize
            if (nextPos <= pos) break
            pos = nextPos
        }

        if (!fmtFound || !dataFound || sampleRate <= 0 || channels <= 0 || blockAlign <= 0 || dataSize <= 0L) {
            return null
        }
        return WavInfo(
            audioFormat = audioFormat,
            channels = channels,
            sampleRate = sampleRate,
            blockAlign = blockAlign,
            bitsPerSample = bitsPerSample,
            dataOffset = dataOffset,
            dataSize = dataSize
        )
    }

    internal fun sliceWavDirectly(
        sourceFile: File,
        destinationFile: File,
        startMs: Long,
        endMs: Long,
        fadeIn: Boolean,
        fadeOut: Boolean
    ): SliceMetadata {
        return try {
            RandomAccessFile(sourceFile, "r").use { raf ->
                val info = parseWavInfo(raf) ?: return SliceMetadata(success = false)
                // Only fast-slice uncompressed integer PCM (format == 1) in 16/24/32 bit;
                // delegate float/adpcm/extensible formats to MediaCodec.
                if (info.audioFormat != 1 || info.bitsPerSample !in setOf(16, 24, 32)) {
                    return SliceMetadata(success = false)
                }

                val safeBlockAlign = info.blockAlign.coerceAtLeast(info.channels * (info.bitsPerSample / 8))
                val bytesPerSec = info.sampleRate.toLong() * safeBlockAlign.toLong()
                if (bytesPerSec <= 0L) return SliceMetadata(success = false)

                val startByte = ((startMs * bytesPerSec) / 1000L).coerceIn(0L, info.dataSize)
                val alignedStart = (startByte / safeBlockAlign) * safeBlockAlign
                val minEndByte = (alignedStart + safeBlockAlign).coerceAtMost(info.dataSize)
                val endByte = ((endMs * bytesPerSec) / 1000L).coerceIn(minEndByte, info.dataSize)
                val alignedEnd = (endByte / safeBlockAlign) * safeBlockAlign
                val totalSliceBytes = (alignedEnd - alignedStart).coerceAtLeast(0L)
                if (totalSliceBytes < safeBlockAlign) return SliceMetadata(success = false)

                destinationFile.parentFile?.mkdirs()
                val totalFrames = totalSliceBytes / safeBlockAlign
                val fadeFrames = (info.sampleRate * 1.5).toLong().coerceAtMost(totalFrames / 3L)

                FileOutputStream(destinationFile).use { fos ->
                    BufferedOutputStream(fos, 65536).use { bos ->
                        bos.write(createWavHeader(totalSliceBytes, info.sampleRate, info.channels, info.bitsPerSample))

                        raf.seek(info.dataOffset + alignedStart)
                        val chunkFrames = 4096
                        val bufferSize = chunkFrames * safeBlockAlign
                        val buf = ByteArray(bufferSize)
                        var remaining = totalSliceBytes
                        var frameCursor = 0L

                        while (remaining > 0L) {
                            val toRead = min(remaining, bufferSize.toLong()).toInt()
                            val read = raf.read(buf, 0, toRead)
                            if (read <= 0) break
                            val completeBytes = (read / safeBlockAlign) * safeBlockAlign
                            if (completeBytes <= 0) break
                            val framesInChunk = (completeBytes / safeBlockAlign).toLong()

                            if (fadeIn || fadeOut) {
                                applyStreamingFade(
                                    buffer = buf,
                                    byteCount = completeBytes,
                                    channels = info.channels,
                                    bitsPerSample = info.bitsPerSample,
                                    startFrameIndex = frameCursor,
                                    totalFrames = totalFrames,
                                    fadeFrames = fadeFrames,
                                    fadeIn = fadeIn,
                                    fadeOut = fadeOut
                                )
                            }

                            bos.write(buf, 0, completeBytes)
                            frameCursor += framesInChunk
                            remaining -= completeBytes
                        }
                        bos.flush()
                    }
                }

                SliceMetadata(
                    success = destinationFile.exists() && destinationFile.length() > 44L,
                    sampleRate = info.sampleRate,
                    channels = info.channels,
                    bitsPerSample = info.bitsPerSample
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Direct WAV slice error: ${e.message}")
            SliceMetadata(success = false)
        }
    }

    private suspend fun sliceWithMediaCodec(
        context: Context,
        sourceUri: Uri?,
        sourceFile: File?,
        destinationFile: File,
        startMs: Long,
        endMs: Long,
        fadeIn: Boolean,
        fadeOut: Boolean
    ): SliceMetadata {
        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        val tempPcmFile = File.createTempFile("obsidian_cut_", ".pcm", context.cacheDir)
        try {
            val ext = MediaExtractor()
            extractor = ext
            when {
                sourceUri != null -> ext.setDataSource(context, sourceUri, null)
                sourceFile != null -> ext.setDataSource(sourceFile.absolutePath)
                else -> return SliceMetadata(success = false)
            }

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until ext.trackCount) {
                val format = ext.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }

            if (audioTrackIndex < 0 || audioFormat == null) {
                return SliceMetadata(success = false)
            }

            ext.selectTrack(audioTrackIndex)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm"
            var sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else 44100
            var channelCount = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 2
            var pcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }

            val startUs = startMs * 1000L
            val endUs = endMs * 1000L
            ext.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val dec = MediaCodec.createDecoderByType(mime)
            decoder = dec
            dec.configure(audioFormat, null, null, 0)
            dec.start()

            // Re-read configured output format in case codec overrides channelCount / pcmEncoding
            runCatching {
                val outFmt = dec.outputFormat
                if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                }
                if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                }
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEOS = false
            var outputEOS = false
            val timeoutUs = 5000L
            val decodeStartMs = System.currentTimeMillis()
            var lastProgressMs = decodeStartMs
            val maxStallMs = 15_000L
            val maxTotalDecodeMs = 180_000L
            var totalPcm16Bytes = 0L

            BufferedOutputStream(FileOutputStream(tempPcmFile), 65536).use { pcmOut ->
                var conversionScratch = ByteArray(16384)
                val coroutineCtx = currentCoroutineContext()

                while (!outputEOS) {
                    coroutineCtx.ensureActive()
                    val now = System.currentTimeMillis()
                    if (now - lastProgressMs > maxStallMs || now - decodeStartMs > maxTotalDecodeMs) {
                        Log.w(TAG, "Decode aborted due to timeout (stall=${now - lastProgressMs}ms)")
                        break
                    }

                    if (!inputEOS) {
                        val inIndex = dec.dequeueInputBuffer(timeoutUs)
                        if (inIndex >= 0) {
                            val inputBuffer = dec.getInputBuffer(inIndex)
                            if (inputBuffer != null) {
                                val sampleTime = ext.sampleTime
                                if (sampleTime > endUs + 500_000L) {
                                    dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEOS = true
                                } else {
                                    val sampleSize = ext.readSampleData(inputBuffer, 0)
                                    if (sampleSize < 0) {
                                        dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inputEOS = true
                                    } else {
                                        dec.queueInputBuffer(inIndex, 0, sampleSize, sampleTime, 0)
                                        ext.advance()
                                    }
                                }
                            }
                        }
                    }

                    var outIndex = dec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    while (outIndex >= 0 || outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            lastProgressMs = System.currentTimeMillis()
                            val newFormat = dec.outputFormat
                            if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                            }
                            if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                newFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                pcmEncoding = newFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                            outIndex = dec.dequeueOutputBuffer(bufferInfo, 0L)
                            continue
                        }

                        lastProgressMs = System.currentTimeMillis()
                        val outputBuffer = dec.getOutputBuffer(outIndex)
                        if (outputBuffer != null && bufferInfo.size > 0 && bufferInfo.offset >= 0 &&
                            bufferInfo.offset + bufferInfo.size <= outputBuffer.capacity()
                        ) {
                            val timeUs = bufferInfo.presentationTimeUs
                            if (timeUs in startUs..endUs) {
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                val requiredSize = convertedPcm16Size(bufferInfo.size, pcmEncoding)
                                if (conversionScratch.size < requiredSize) {
                                    conversionScratch = ByteArray(requiredSize)
                                }
                                val written = convertToPcm16LE(
                                    src = outputBuffer,
                                    srcBytes = bufferInfo.size,
                                    pcmEncoding = pcmEncoding,
                                    dst = conversionScratch
                                )
                                if (written > 0) {
                                    pcmOut.write(conversionScratch, 0, written)
                                    totalPcm16Bytes += written
                                }
                            } else if (timeUs > endUs) {
                                outputEOS = true
                            }
                        }
                        dec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEOS = true
                            break
                        }
                        if (outputEOS) break
                        outIndex = dec.dequeueOutputBuffer(bufferInfo, 0L)
                    }
                }
                pcmOut.flush()
            }

            runCatching { dec.stop() }

            val frameAlign = (channelCount * 2).coerceAtLeast(2)
            val alignedTotalBytes = (totalPcm16Bytes / frameAlign) * frameAlign
            if (alignedTotalBytes <= frameAlign) {
                return SliceMetadata(success = false)
            }

            destinationFile.parentFile?.mkdirs()
            val totalFrames = alignedTotalBytes / frameAlign
            val fadeFrames = (sampleRate * 1.5).toLong().coerceAtMost(totalFrames / 3L)

            BufferedInputStream(FileInputStream(tempPcmFile), 65536).use { pcmIn ->
                BufferedOutputStream(FileOutputStream(destinationFile), 65536).use { wavOut ->
                    wavOut.write(createWavHeader(alignedTotalBytes, sampleRate, channelCount, 16))
                    val chunkFrames = 4096
                    val copyBuf = ByteArray(chunkFrames * frameAlign)
                    var remaining = alignedTotalBytes
                    var frameCursor = 0L

                    while (remaining > 0L) {
                        val toRead = min(remaining, copyBuf.size.toLong()).toInt()
                        val read = pcmIn.read(copyBuf, 0, toRead)
                        if (read <= 0) break
                        val completeBytes = (read / frameAlign) * frameAlign
                        if (completeBytes <= 0) break

                        if (fadeIn || fadeOut) {
                            applyStreamingFade(
                                buffer = copyBuf,
                                byteCount = completeBytes,
                                channels = channelCount,
                                bitsPerSample = 16,
                                startFrameIndex = frameCursor,
                                totalFrames = totalFrames,
                                fadeFrames = fadeFrames,
                                fadeIn = fadeIn,
                                fadeOut = fadeOut
                            )
                        }

                        wavOut.write(copyBuf, 0, completeBytes)
                        frameCursor += (completeBytes / frameAlign)
                        remaining -= completeBytes
                    }
                    wavOut.flush()
                }
            }

            return SliceMetadata(
                success = destinationFile.exists() && destinationFile.length() > 44L,
                sampleRate = sampleRate,
                channels = channelCount,
                bitsPerSample = 16
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "sliceWithMediaCodec error: ${e.message}", e)
            return SliceMetadata(success = false)
        } finally {
            runCatching { decoder?.release() }
            runCatching { extractor?.release() }
            runCatching { if (tempPcmFile.exists()) tempPcmFile.delete() }
        }
    }

    private fun convertedPcm16Size(srcBytes: Int, pcmEncoding: Int): Int = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_8BIT -> srcBytes * 2
        AudioFormat.ENCODING_PCM_FLOAT, PCM_ENC_32BIT -> srcBytes / 2
        PCM_ENC_24BIT_PACKED -> (srcBytes / 3) * 2
        else -> srcBytes
    }

    private fun convertToPcm16LE(
        src: ByteBuffer,
        srcBytes: Int,
        pcmEncoding: Int,
        dst: ByteArray
    ): Int {
        src.order(ByteOrder.LITTLE_ENDIAN)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val sampleCount = srcBytes / 4
                var outIdx = 0
                for (i in 0 until sampleCount) {
                    val f = src.float.coerceIn(-1.0f, 1.0f)
                    val s = (f * 32767.0f).toInt().coerceIn(-32768, 32767)
                    dst[outIdx++] = (s and 0xFF).toByte()
                    dst[outIdx++] = ((s ushr 8) and 0xFF).toByte()
                }
                outIdx
            }
            PCM_ENC_32BIT -> {
                val sampleCount = srcBytes / 4
                var outIdx = 0
                for (i in 0 until sampleCount) {
                    val s32 = src.int
                    val s16 = (s32 shr 16).coerceIn(-32768, 32767)
                    dst[outIdx++] = (s16 and 0xFF).toByte()
                    dst[outIdx++] = ((s16 ushr 8) and 0xFF).toByte()
                }
                outIdx
            }
            PCM_ENC_24BIT_PACKED -> {
                val sampleCount = srcBytes / 3
                var outIdx = 0
                for (i in 0 until sampleCount) {
                    src.get() // LSB discarded for 16-bit
                    val mid = src.get()
                    val msb = src.get()
                    dst[outIdx++] = mid
                    dst[outIdx++] = msb
                }
                outIdx
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                var outIdx = 0
                for (i in 0 until srcBytes) {
                    val unsigned = src.get().toInt() and 0xFF
                    val s16 = ((unsigned - 128) shl 8).coerceIn(-32768, 32767)
                    dst[outIdx++] = (s16 and 0xFF).toByte()
                    dst[outIdx++] = ((s16 ushr 8) and 0xFF).toByte()
                }
                outIdx
            }
            else -> {
                // ENCODING_PCM_16BIT
                src.get(dst, 0, srcBytes)
                srcBytes
            }
        }
    }

    private fun applyStreamingFade(
        buffer: ByteArray,
        byteCount: Int,
        channels: Int,
        bitsPerSample: Int,
        startFrameIndex: Long,
        totalFrames: Long,
        fadeFrames: Long,
        fadeIn: Boolean,
        fadeOut: Boolean
    ) {
        if (fadeFrames <= 0L) return
        val bytesPerSample = bitsPerSample / 8
        val frameAlign = channels * bytesPerSample
        if (frameAlign <= 0) return
        val framesInBuf = byteCount / frameAlign

        for (f in 0 until framesInBuf) {
            val globalFrame = startFrameIndex + f
            var gain = 1.0f
            if (fadeIn && globalFrame < fadeFrames) {
                gain = min(gain, globalFrame.toFloat() / fadeFrames.toFloat())
            }
            if (fadeOut && globalFrame >= totalFrames - fadeFrames) {
                val remainingFrames = (totalFrames - 1L - globalFrame).coerceAtLeast(0L)
                gain = min(gain, remainingFrames.toFloat() / fadeFrames.toFloat())
            }
            if (gain >= 0.9999f) continue

            val frameOffset = f * frameAlign
            for (c in 0 until channels) {
                val pos = frameOffset + c * bytesPerSample
                when (bitsPerSample) {
                    16 -> {
                        val s = ((buffer[pos + 1].toInt() shl 8) or (buffer[pos].toInt() and 0xFF)).toShort().toInt()
                        val scaled = (s * gain).toInt().coerceIn(-32768, 32767)
                        buffer[pos] = (scaled and 0xFF).toByte()
                        buffer[pos + 1] = ((scaled ushr 8) and 0xFF).toByte()
                    }
                    24 -> {
                        var s = (buffer[pos].toInt() and 0xFF) or
                            ((buffer[pos + 1].toInt() and 0xFF) shl 8) or
                            ((buffer[pos + 2].toInt() and 0xFF) shl 16)
                        if ((s and 0x800000) != 0) s = s or -0x1000000
                        val scaled = (s * gain).toInt().coerceIn(-8388608, 8388607)
                        buffer[pos] = (scaled and 0xFF).toByte()
                        buffer[pos + 1] = ((scaled ushr 8) and 0xFF).toByte()
                        buffer[pos + 2] = ((scaled ushr 16) and 0xFF).toByte()
                    }
                    32 -> {
                        val s = (buffer[pos].toInt() and 0xFF) or
                            ((buffer[pos + 1].toInt() and 0xFF) shl 8) or
                            ((buffer[pos + 2].toInt() and 0xFF) shl 16) or
                            ((buffer[pos + 3].toInt() and 0xFF) shl 24)
                        val scaled = (s.toDouble() * gain).toInt()
                        buffer[pos] = (scaled and 0xFF).toByte()
                        buffer[pos + 1] = ((scaled ushr 8) and 0xFF).toByte()
                        buffer[pos + 2] = ((scaled ushr 16) and 0xFF).toByte()
                        buffer[pos + 3] = ((scaled ushr 24) and 0xFF).toByte()
                    }
                }
            }
        }
    }

    private fun createWavHeader(
        dataSizeBytes: Long,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ): ByteArray {
        val clampedDataSize = dataSizeBytes.coerceAtMost(0xFFFFFFFEL)
        val riffChunkSize = (36L + clampedDataSize).coerceAtMost(0xFFFFFFFFL).toInt()
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(riffChunkSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))

        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM fmt subchunk size
        header.putShort(1) // AudioFormat = 1 (PCM)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())

        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(clampedDataSize.toInt())
        return header.array()
    }

    private fun registerWithMediaStore(
        context: Context,
        sourceWavFile: File,
        displayName: String,
        track: DownloadedTrack,
        preset: String,
        subDir: String
    ): Uri? {
        val resolver = context.contentResolver
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.TITLE, "${track.title} (Cut)")
                put(MediaStore.Audio.Media.ARTIST, track.artist)
                put(MediaStore.Audio.Media.ALBUM, "Auvelis Ringtone Maker")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "$subDir/Auvelis")
                put(MediaStore.Audio.Media.IS_RINGTONE, preset == "ringtone")
                put(MediaStore.Audio.Media.IS_ALARM, preset == "alarm")
                put(MediaStore.Audio.Media.IS_NOTIFICATION, preset == "notification")
                put(MediaStore.Audio.Media.IS_MUSIC, preset == "mp3")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            try {
                val insertedUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return Uri.fromFile(sourceWavFile)
                resolver.openOutputStream(insertedUri)?.use { out ->
                    FileInputStream(sourceWavFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                }
                val finishValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                resolver.update(insertedUri, finishValues, null, null)
                insertedUri
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore Q+ insert failed: ${e.message}")
                Uri.fromFile(sourceWavFile)
            }
        } else {
            @Suppress("DEPRECATION")
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, "${track.title} (Cut)")
                put(MediaStore.Audio.Media.ARTIST, track.artist)
                put(MediaStore.Audio.Media.ALBUM, "Auvelis Ringtone Maker")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.DATA, sourceWavFile.absolutePath)
                put(MediaStore.Audio.Media.IS_RINGTONE, preset == "ringtone")
                put(MediaStore.Audio.Media.IS_ALARM, preset == "alarm")
                put(MediaStore.Audio.Media.IS_NOTIFICATION, preset == "notification")
                put(MediaStore.Audio.Media.IS_MUSIC, true)
            }
            try {
                resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: Uri.fromFile(sourceWavFile)
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore legacy insert failed: ${e.message}")
                Uri.fromFile(sourceWavFile)
            }
        }
    }

    private fun RandomAccessFile.readShortLE(): Short {
        val b1 = read()
        val b2 = read()
        return ((b2 shl 8) or (b1 and 0xFF)).toShort()
    }

    private fun RandomAccessFile.readIntLE(): Int {
        val b1 = read()
        val b2 = read()
        val b3 = read()
        val b4 = read()
        return (b4 shl 24) or ((b3 and 0xFF) shl 16) or ((b2 and 0xFF) shl 8) or (b1 and 0xFF)
    }
}
