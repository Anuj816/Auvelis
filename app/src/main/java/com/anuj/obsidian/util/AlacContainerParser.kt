package com.anuj.obsidian.util

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.UUID

enum class AlacContainerType {
    MP4_M4A,
    CAF
}

/**
 * Validated 24-byte `ALACSpecificConfig` (Apple Lossless Audio Codec specification).
 */
data class AlacSpecificConfig(
    val frameLength: Int,
    val compatibleVersion: Int,
    val bitDepth: Int,
    val pb: Int,
    val mb: Int,
    val kb: Int,
    val numChannels: Int,
    val maxRun: Int,
    val maxFrameBytes: Int,
    val avgBitRate: Int,
    val sampleRate: Int,
    val rawCookie: ByteArray
) {
    /**
     * Lossless WAV PCM output bit depth:
     * - 16-bit -> 16-bit signed LE PCM
     * - 20-bit -> 24-bit signed LE PCM (20-bit MSB-aligned, lossless per Apple ALAC spec)
     * - 24-bit -> 24-bit signed LE PCM
     * - 32-bit -> 32-bit signed LE PCM
     */
    val outputPcmBitDepth: Int
        get() = when (bitDepth) {
            16 -> 16
            20 -> 24
            24 -> 24
            32 -> 32
            else -> 24
        }

    val outputBytesPerSample: Int
        get() = outputPcmBitDepth / 8

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AlacSpecificConfig) return false
        return frameLength == other.frameLength &&
            compatibleVersion == other.compatibleVersion &&
            bitDepth == other.bitDepth &&
            pb == other.pb &&
            mb == other.mb &&
            kb == other.kb &&
            numChannels == other.numChannels &&
            maxRun == other.maxRun &&
            maxFrameBytes == other.maxFrameBytes &&
            avgBitRate == other.avgBitRate &&
            sampleRate == other.sampleRate &&
            rawCookie.contentEquals(other.rawCookie)
    }

    override fun hashCode(): Int {
        var result = frameLength
        result = 31 * result + compatibleVersion
        result = 31 * result + bitDepth
        result = 31 * result + pb
        result = 31 * result + mb
        result = 31 * result + kb
        result = 31 * result + numChannels
        result = 31 * result + maxRun
        result = 31 * result + maxFrameBytes
        result = 31 * result + avgBitRate
        result = 31 * result + sampleRate
        result = 31 * result + rawCookie.contentHashCode()
        return result
    }
}

internal data class AlacPacketSpan(
    val offset: Long,
    val length: Int
)

sealed class AlacPacketIndex {
    abstract val packetCount: Int

    data class Mp4Table(
        val sampleCount: Int,
        val constantSampleSize: Int,
        val sampleSizes: IntArray?,
        val chunkOffsets: LongArray,
        val stscFirstChunks: IntArray,
        val stscSamplesPerChunk: IntArray
    ) : AlacPacketIndex() {
        override val packetCount: Int get() = sampleCount
    }

    data class CafTable(
        val dataStartOffset: Long,
        val dataEndOffset: Long,
        val packetSizes: IntArray
    ) : AlacPacketIndex() {
        override val packetCount: Int get() = packetSizes.size
    }
}

data class AlacTrackInfo(
    val containerType: AlacContainerType,
    val config: AlacSpecificConfig,
    val channelLayoutTag: Int?,
    val totalPackets: Int,
    val totalValidFrames: Long,
    val primingFrames: Long,
    val remainderFrames: Long,
    val durationMs: Long,
    val sourceSizeBytes: Long,
    val packetIndex: AlacPacketIndex
)

sealed class AlacInspectResult {
    data class Alac(val info: AlacTrackInfo) : AlacInspectResult()
    data class NotAlac(val detectedCodec: String? = null) : AlacInspectResult()
    data class Invalid(val reason: String) : AlacInspectResult()
}

/**
 * Random-access binary reader abstraction supporting both local [File] paths and Android SAF /
 * MediaStore `content://` URIs (using direct `FileChannel` when seekable, or a cleaned-up
 * staging copy in `cacheDir/alac_stage` if a document provider returns a non-seekable stream).
 */
interface SeekableByteSource : Closeable {
    val size: Long
    fun readFully(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Boolean
}

class FileSeekableByteSource(file: File) : SeekableByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    override fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int): Boolean {
        if (length == 0) return true
        if (position < 0L || length < 0 || position + length.toLong() > size) return false
        if (offset < 0 || offset + length > buffer.size) return false
        raf.seek(position)
        var total = 0
        while (total < length) {
            val read = raf.read(buffer, offset + total, length - total)
            if (read <= 0) return false
            total += read
        }
        return true
    }

    override fun close() {
        runCatching { raf.close() }
    }
}

private class FileChannelSeekableByteSource(
    private val pfd: ParcelFileDescriptor,
    private val fis: FileInputStream,
    private val channel: FileChannel,
    private val baseOffset: Long,
    override val size: Long
) : SeekableByteSource {
    override fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int): Boolean {
        if (length == 0) return true
        if (position < 0L || length < 0 || position + length.toLong() > size) return false
        if (offset < 0 || offset + length > buffer.size) return false
        val bb = ByteBuffer.wrap(buffer, offset, length)
        var curPos = baseOffset + position
        while (bb.hasRemaining()) {
            val read = channel.read(bb, curPos)
            if (read <= 0) return false
            curPos += read.toLong()
        }
        return true
    }

    override fun close() {
        runCatching { channel.close() }
        runCatching { fis.close() }
        runCatching { pfd.close() }
    }
}

private class StagedTempSeekableByteSource(
    private val tempFile: File
) : SeekableByteSource {
    private val delegate = FileSeekableByteSource(tempFile)
    override val size: Long get() = delegate.size

    override fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int): Boolean {
        return delegate.readFully(position, buffer, offset, length)
    }

    override fun close() {
        runCatching { delegate.close() }
        runCatching { tempFile.delete() }
    }
}

/**
 * Specification-compliant ISO-BMFF (MP4/M4A/M4B/MOV) and Apple CAF container parser & packet
 * demuxer for ALAC.
 *
 * Guarantees:
 * - Never classifies a file as ALAC by raw substring scanning or `.m4a` extension.
 * - Handles 32-bit and 64-bit extended ISO-BMFF box sizes (`size == 1`) and EOF boxes (`size == 0`).
 * - Handles `moov` placed before OR after `mdat` and arbitrary metadata atoms before/after config.
 * - Handles QuickTime `wave -> frma('alac') + alac` nested sample entries as well as standard MP4
 *   `stsd -> alac -> alac`.
 * - Handles Apple CAF (`caff` v1) `desc` + `kuki` + `pakt` + `data` (including `-1` open-ended data).
 * - Rejects truncated/corrupt sample tables and packets cleanly without silent partial success.
 */
object AlacContainerParser {
    private const val MAX_BOX_DEPTH = 16
    private const val MAX_SAMPLE_COUNT = 20_000_000
    private const val MAX_PACKET_BYTES = 16 * 1024 * 1024 // 16 MB safety ceiling per single ALAC packet
    private const val MAX_STAGED_URI_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB safety ceiling
    private const val MAX_COOKIE_BYTES = 4096

    /**
     * Parses and strictly validates a 24-byte `ALACSpecificConfig` from either:
     * - Raw 24-byte `ALACSpecificConfig`, or
     * - Apple QuickTime/CAF cookie with optional `frma` (12 bytes) and/or `alac` FullBox (12 bytes) header.
     */
    fun parseSpecificConfig(cookie: ByteArray): AlacSpecificConfig? {
        if (cookie.size < 24 || cookie.size > MAX_COOKIE_BYTES) return null

        var offset = 0
        var remaining = cookie.size

        // Skip optional 12-byte 'frma' atom (size=12, type='frma', format='alac')
        if (remaining >= 12 && matchesFourCC(cookie, offset + 4, "frma")) {
            offset += 12
            remaining -= 12
        }

        // Skip optional 12-byte 'alac' FullBox header (size, type='alac', version/flags=0)
        if (remaining >= 12 && matchesFourCC(cookie, offset + 4, "alac")) {
            offset += 12
            remaining -= 12
        }

        if (remaining < 24) return null

        val frameLength = readInt32BE(cookie, offset)
        val compatibleVersion = cookie[offset + 4].toInt() and 0xFF
        val bitDepth = cookie[offset + 5].toInt() and 0xFF
        val pb = cookie[offset + 6].toInt() and 0xFF
        val mb = cookie[offset + 7].toInt() and 0xFF
        val kb = cookie[offset + 8].toInt() and 0xFF
        val numChannels = cookie[offset + 9].toInt() and 0xFF
        val maxRun = readUInt16BE(cookie, offset + 10)
        val maxFrameBytes = readInt32BE(cookie, offset + 12)
        val avgBitRate = readInt32BE(cookie, offset + 16)
        val sampleRate = readInt32BE(cookie, offset + 20)

        if (compatibleVersion != 0) return null
        if (frameLength !in 1..1_048_576) return null
        if (bitDepth != 16 && bitDepth != 20 && bitDepth != 24 && bitDepth != 32) return null
        if (numChannels !in 1..8) return null
        if (kb !in 1..31) return null
        if (sampleRate !in 1..768_000) return null

        val canonical24 = cookie.copyOfRange(offset, offset + 24)
        return AlacSpecificConfig(
            frameLength = frameLength,
            compatibleVersion = compatibleVersion,
            bitDepth = bitDepth,
            pb = pb,
            mb = mb,
            kb = kb,
            numChannels = numChannels,
            maxRun = maxRun,
            maxFrameBytes = maxFrameBytes,
            avgBitRate = avgBitRate,
            sampleRate = sampleRate,
            rawCookie = canonical24
        )
    }

    fun openSource(context: Context, pathOrUri: String): SeekableByteSource? {
        if (pathOrUri.isBlank()) return null
        if (pathOrUri.startsWith("http://", ignoreCase = true) ||
            pathOrUri.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        if (pathOrUri.startsWith("content://", ignoreCase = true)) {
            val uri = Uri.parse(pathOrUri)
            return openUriSource(context, uri)
        }

        val file = if (pathOrUri.startsWith("file://", ignoreCase = true)) {
            Uri.parse(pathOrUri).path?.let(::File)
        } else {
            File(pathOrUri)
        } ?: return null

        if (!file.exists() || !file.isFile || !file.canRead()) return null
        return try {
            FileSeekableByteSource(file)
        } catch (_: IOException) {
            null
        }
    }

    private fun openUriSource(context: Context, uri: Uri): SeekableByteSource? {
        // 1. Try direct seekable FileChannel via AssetFileDescriptor (zero-copy)
        try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            if (afd != null) {
                val pfd = afd.parcelFileDescriptor
                val startOffset = afd.startOffset.coerceAtLeast(0L)
                val declaredLength = afd.declaredLength
                val fis = FileInputStream(pfd.fileDescriptor)
                val channel = fis.channel
                val channelSize = try {
                    channel.size()
                } catch (_: IOException) {
                    -1L
                }
                if (channelSize >= 0L) {
                    val effectiveSize = if (declaredLength >= 0L) {
                        minOf(declaredLength, (channelSize - startOffset).coerceAtLeast(0L))
                    } else {
                        (channelSize - startOffset).coerceAtLeast(0L)
                    }
                    // Verify positional read is supported on this FD (not a pipe)
                    val probe = ByteBuffer.allocate(1)
                    val seekable = if (effectiveSize == 0L) {
                        true
                    } else {
                        try {
                            channel.read(probe, startOffset) >= 0
                        } catch (_: IOException) {
                            false
                        }
                    }
                    if (seekable) {
                        return FileChannelSeekableByteSource(pfd, fis, channel, startOffset, effectiveSize)
                    }
                }
                runCatching { channel.close() }
                runCatching { fis.close() }
                runCatching { afd.close() }
            }
        } catch (_: Exception) {
            // Fall through to stream staging
        }

        // 2. Fallback: stage non-seekable SAF stream into cacheDir/alac_stage (auto-deleted on close)
        val stageDir = File(context.cacheDir, "alac_stage").apply { mkdirs() }
        val tempFile = File(stageDir, "saf_${UUID.randomUUID()}.bin")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            var totalCopied = 0L
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = src.read(buf)
                        if (read < 0) break
                        totalCopied += read.toLong()
                        if (totalCopied > MAX_STAGED_URI_BYTES) {
                            throw IOException("SAF stream exceeds maximum supported size")
                        }
                        dst.write(buf, 0, read)
                    }
                }
            }
            StagedTempSeekableByteSource(tempFile)
        } catch (_: Exception) {
            runCatching { tempFile.delete() }
            null
        }
    }

    fun inspect(context: Context, pathOrUri: String): AlacInspectResult {
        val source = openSource(context, pathOrUri)
            ?: return AlacInspectResult.Invalid("Unable to open audio source")
        return source.use { inspect(it) }
    }

    fun inspect(file: File): AlacInspectResult {
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return AlacInspectResult.Invalid("Audio file does not exist or cannot be read")
        }
        return try {
            FileSeekableByteSource(file).use { inspect(it) }
        } catch (e: IOException) {
            AlacInspectResult.Invalid("I/O error reading file: ${e.message}")
        }
    }

    fun inspect(source: SeekableByteSource): AlacInspectResult {
        val fileSize = source.size
        if (fileSize < 16L) {
            return AlacInspectResult.Invalid("File too small ($fileSize bytes)")
        }
        val magic = ByteArray(12)
        if (!source.readFully(0L, magic, 0, 12)) {
            return AlacInspectResult.Invalid("Failed to read file header")
        }

        // 1. Apple CAF ('caff')
        if (matchesFourCC(magic, 0, "caff")) {
            return parseCaf(source)
        }

        // 2. ISO-BMFF (MP4/M4A/M4B/MOV): check first box header
        val firstBoxSize = readUInt32BE(magic, 0)
        val firstBoxType = fourCC(magic, 4)
        val looksLikeIsoBmff = (firstBoxType == "ftyp" ||
            firstBoxType == "moov" ||
            firstBoxType == "mdat" ||
            firstBoxType == "free" ||
            firstBoxType == "skip" ||
            firstBoxType == "wide" ||
            firstBoxType == "pnot") &&
            (firstBoxSize == 0L || firstBoxSize == 1L || (firstBoxSize >= 8L && firstBoxSize <= fileSize))

        if (looksLikeIsoBmff) {
            return parseIsoBmff(source)
        }

        return AlacInspectResult.NotAlac()
    }

    /**
     * Streams every demuxed ALAC packet in presentation order to [onPacket].
     * Validates every packet offset and size against [source.size].
     *
     * @return number of packets yielded, or throws [IOException] on corrupt/truncated data.
     */
    @Throws(IOException::class)
    fun forEachPacket(
        source: SeekableByteSource,
        info: AlacTrackInfo,
        isCancelled: () -> Boolean = { false },
        onPacket: (packetData: ByteArray, packetLength: Int, packetIndex: Int) -> Unit
    ): Int {
        var reusableBuffer = ByteArray(minOf(maxOf(info.config.maxFrameBytes, 16384), 262_144))
        var yielded = 0

        when (val index = info.packetIndex) {
            is AlacPacketIndex.Mp4Table -> {
                var sampleIdx = 0
                val totalSamples = index.sampleCount
                val chunkCount = index.chunkOffsets.size
                val stscEntries = index.stscFirstChunks.size
                if (chunkCount == 0 || stscEntries == 0) {
                    throw IOException("MP4 ALAC sample table has no chunks")
                }

                var stscEntryIdx = 0
                for (chunkOneBased in 1..chunkCount) {
                    if (sampleIdx >= totalSamples) break
                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        throw IOException("ALAC decode cancelled")
                    }
                    while (stscEntryIdx + 1 < stscEntries &&
                        index.stscFirstChunks[stscEntryIdx + 1] <= chunkOneBased
                    ) {
                        stscEntryIdx++
                    }
                    val samplesInChunk = index.stscSamplesPerChunk[stscEntryIdx]
                    if (samplesInChunk <= 0) {
                        throw IOException("Invalid MP4 stsc samplesPerChunk=$samplesInChunk")
                    }
                    var cursor = index.chunkOffsets[chunkOneBased - 1]
                    if (cursor < 0L || cursor >= source.size) {
                        throw IOException("MP4 chunk offset $cursor out of file bounds (${source.size})")
                    }

                    for (s in 0 until samplesInChunk) {
                        if (sampleIdx >= totalSamples) break
                        if (isCancelled() || Thread.currentThread().isInterrupted) {
                            throw IOException("ALAC decode cancelled")
                        }
                        val packetLen = if (index.constantSampleSize > 0) {
                            index.constantSampleSize
                        } else {
                            index.sampleSizes!![sampleIdx]
                        }
                        if (packetLen <= 0 || packetLen > MAX_PACKET_BYTES) {
                            throw IOException("Invalid ALAC packet size $packetLen at packet #$sampleIdx")
                        }
                        if (cursor + packetLen.toLong() > source.size) {
                            throw IOException(
                                "Truncated MP4 ALAC packet #$sampleIdx (offset=$cursor, len=$packetLen, fileSize=${source.size})"
                            )
                        }
                        if (reusableBuffer.size < packetLen) {
                            reusableBuffer = ByteArray(packetLen)
                        }
                        if (!source.readFully(cursor, reusableBuffer, 0, packetLen)) {
                            throw IOException("Failed to read MP4 ALAC packet #$sampleIdx")
                        }
                        onPacket(reusableBuffer, packetLen, sampleIdx)
                        cursor += packetLen.toLong()
                        sampleIdx++
                        yielded++
                    }
                }

                if (sampleIdx != totalSamples) {
                    throw IOException(
                        "MP4 sample table mismatch: expected $totalSamples packets, mapped $sampleIdx"
                    )
                }
            }

            is AlacPacketIndex.CafTable -> {
                var cursor = index.dataStartOffset
                val dataEnd = minOf(index.dataEndOffset, source.size)
                for (i in index.packetSizes.indices) {
                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        throw IOException("ALAC decode cancelled")
                    }
                    val packetLen = index.packetSizes[i]
                    if (packetLen <= 0 || packetLen > MAX_PACKET_BYTES) {
                        throw IOException("Invalid CAF ALAC packet size $packetLen at packet #$i")
                    }
                    if (cursor + packetLen.toLong() > dataEnd) {
                        throw IOException(
                            "Truncated CAF ALAC packet #$i (offset=$cursor, len=$packetLen, dataEnd=$dataEnd)"
                        )
                    }
                    if (reusableBuffer.size < packetLen) {
                        reusableBuffer = ByteArray(packetLen)
                    }
                    if (!source.readFully(cursor, reusableBuffer, 0, packetLen)) {
                        throw IOException("Failed to read CAF ALAC packet #$i")
                    }
                    onPacket(reusableBuffer, packetLen, i)
                    cursor += packetLen.toLong()
                    yielded++
                }
            }
        }

        return yielded
    }

    // ============================================================================================
    // ISO-BMFF (MP4 / M4A / M4B / MOV) Parser
    // ============================================================================================

    private data class BoxHeader(
        val type: String,
        val startOffset: Long,
        val headerSize: Long,
        val endOffset: Long
    ) {
        val payloadStart: Long get() = startOffset + headerSize
        val payloadSize: Long get() = endOffset - payloadStart
    }

    private fun readBoxHeader(source: SeekableByteSource, offset: Long, parentEnd: Long): BoxHeader? {
        if (offset < 0L || offset + 8L > parentEnd) return null
        val hdr = ByteArray(16)
        if (!source.readFully(offset, hdr, 0, 8)) return null
        val size32 = readUInt32BE(hdr, 0)
        val type = fourCC(hdr, 4)

        val headerSize: Long
        val boxEnd: Long
        when (size32) {
            0L -> {
                headerSize = 8L
                boxEnd = parentEnd
            }

            1L -> {
                if (offset + 16L > parentEnd) return null
                if (!source.readFully(offset + 8L, hdr, 8, 8)) return null
                val size64 = readInt64BE(hdr, 8)
                if (size64 < 16L) return null
                headerSize = 16L
                boxEnd = offset + size64
            }

            else -> {
                if (size32 < 8L) return null
                headerSize = 8L
                boxEnd = offset + size32
            }
        }

        if (boxEnd > parentEnd || boxEnd <= offset) return null
        return BoxHeader(type, offset, headerSize, boxEnd)
    }

    private fun parseIsoBmff(source: SeekableByteSource): AlacInspectResult {
        val fileSize = source.size
        var cursor = 0L
        var sawFtyp = false
        var sawMoov = false
        var firstNonAlacCodec: String? = null
        var lastAlacError: String? = null

        while (cursor + 8L <= fileSize) {
            val box = readBoxHeader(source, cursor, fileSize)
                ?: return if (!sawFtyp && !sawMoov) {
                    AlacInspectResult.Invalid("Malformed ISO-BMFF box header at offset $cursor")
                } else {
                    break
                }

            when (box.type) {
                "ftyp" -> sawFtyp = true
                "moov" -> {
                    sawMoov = true
                    when (val moovRes = parseMoov(source, box.payloadStart, box.endOffset, fileSize)) {
                        is AlacInspectResult.Alac -> return moovRes
                        is AlacInspectResult.NotAlac -> {
                            if (firstNonAlacCodec == null && moovRes.detectedCodec != null) {
                                firstNonAlacCodec = moovRes.detectedCodec
                            }
                        }

                        is AlacInspectResult.Invalid -> {
                            lastAlacError = moovRes.reason
                        }
                    }
                }
            }
            cursor = box.endOffset
        }

        if (lastAlacError != null) {
            return AlacInspectResult.Invalid(lastAlacError)
        }
        if (!sawMoov) {
            return if (sawFtyp) {
                AlacInspectResult.Invalid("MP4/M4A file is missing moov atom (truncated or incomplete)")
            } else {
                AlacInspectResult.Invalid("Invalid MP4/M4A container structure")
            }
        }
        return AlacInspectResult.NotAlac(firstNonAlacCodec)
    }

    private fun parseMoov(
        source: SeekableByteSource,
        start: Long,
        end: Long,
        fileSize: Long
    ): AlacInspectResult {
        var cursor = start
        var detectedNonAlacCodec: String? = null
        var alacFailure: String? = null

        while (cursor + 8L <= end) {
            val box = readBoxHeader(source, cursor, end) ?: break
            if (box.type == "trak") {
                when (val res = parseTrak(source, box.payloadStart, box.endOffset, fileSize)) {
                    is AlacInspectResult.Alac -> return res
                    is AlacInspectResult.NotAlac -> {
                        if (detectedNonAlacCodec == null && res.detectedCodec != null) {
                            detectedNonAlacCodec = res.detectedCodec
                        }
                    }

                    is AlacInspectResult.Invalid -> {
                        alacFailure = res.reason
                    }
                }
            }
            cursor = box.endOffset
        }

        if (alacFailure != null) return AlacInspectResult.Invalid(alacFailure)
        return AlacInspectResult.NotAlac(detectedNonAlacCodec)
    }

    private fun parseTrak(
        source: SeekableByteSource,
        start: Long,
        end: Long,
        fileSize: Long
    ): AlacInspectResult {
        var cursor = start
        while (cursor + 8L <= end) {
            val box = readBoxHeader(source, cursor, end) ?: break
            if (box.type == "mdia") {
                return parseMdia(source, box.payloadStart, box.endOffset, fileSize)
            }
            cursor = box.endOffset
        }
        return AlacInspectResult.NotAlac()
    }

    private fun parseMdia(
        source: SeekableByteSource,
        start: Long,
        end: Long,
        fileSize: Long
    ): AlacInspectResult {
        var cursor = start
        var mdhdTimescale = 0L
        var mdhdDuration = 0L
        var handlerType: String? = null
        var minfBox: BoxHeader? = null

        while (cursor + 8L <= end) {
            val box = readBoxHeader(source, cursor, end) ?: break
            when (box.type) {
                "mdhd" -> {
                    val mdhd = parseMdhd(source, box)
                    if (mdhd != null) {
                        mdhdTimescale = mdhd.first
                        mdhdDuration = mdhd.second
                    }
                }

                "hdlr" -> {
                    if (box.payloadSize >= 12L) {
                        val buf = ByteArray(12)
                        if (source.readFully(box.payloadStart, buf, 0, 12)) {
                            handlerType = fourCC(buf, 8)
                        }
                    }
                }

                "minf" -> minfBox = box
            }
            cursor = box.endOffset
        }

        // Ignore non-audio tracks (video, text, metadata, cover art)
        if (handlerType != null && handlerType != "soun") {
            return AlacInspectResult.NotAlac()
        }

        val minf = minfBox ?: return AlacInspectResult.NotAlac()
        var minfCursor = minf.payloadStart
        while (minfCursor + 8L <= minf.endOffset) {
            val box = readBoxHeader(source, minfCursor, minf.endOffset) ?: break
            if (box.type == "stbl") {
                return parseStbl(source, box.payloadStart, box.endOffset, fileSize, mdhdTimescale, mdhdDuration)
            }
            minfCursor = box.endOffset
        }
        return AlacInspectResult.NotAlac()
    }

    private fun parseMdhd(source: SeekableByteSource, box: BoxHeader): Pair<Long, Long>? {
        if (box.payloadSize < 24L) return null
        val buf = ByteArray(minOf(box.payloadSize, 36L).toInt())
        if (!source.readFully(box.payloadStart, buf, 0, buf.size)) return null
        val version = buf[0].toInt() and 0xFF
        return when (version) {
            0 -> {
                if (buf.size < 20) return null
                val timescale = readUInt32BE(buf, 12)
                val duration = readUInt32BE(buf, 16)
                timescale to duration
            }

            1 -> {
                if (buf.size < 32) return null
                val timescale = readUInt32BE(buf, 20)
                val duration = readInt64BE(buf, 24)
                timescale to duration
            }

            else -> null
        }
    }

    private data class StsdResult(
        val isAlacEntry: Boolean,
        val config: AlacSpecificConfig?,
        val channelLayoutTag: Int?,
        val detectedNonAlacCodec: String?,
        val error: String?
    )

    private fun parseStbl(
        source: SeekableByteSource,
        start: Long,
        end: Long,
        fileSize: Long,
        mdhdTimescale: Long,
        mdhdDuration: Long
    ): AlacInspectResult {
        var stsdBox: BoxHeader? = null
        var stszBox: BoxHeader? = null
        var stz2Box: BoxHeader? = null
        var stscBox: BoxHeader? = null
        var stcoBox: BoxHeader? = null
        var co64Box: BoxHeader? = null
        var sttsBox: BoxHeader? = null

        var cursor = start
        while (cursor + 8L <= end) {
            val box = readBoxHeader(source, cursor, end) ?: break
            when (box.type) {
                "stsd" -> stsdBox = box
                "stsz" -> stszBox = box
                "stz2" -> stz2Box = box
                "stsc" -> stscBox = box
                "stco" -> stcoBox = box
                "co64" -> co64Box = box
                "stts" -> sttsBox = box
            }
            cursor = box.endOffset
        }

        val stsd = stsdBox ?: return AlacInspectResult.NotAlac()
        val stsdResult = parseStsd(source, stsd)
        if (!stsdResult.isAlacEntry) {
            return AlacInspectResult.NotAlac(stsdResult.detectedNonAlacCodec)
        }
        val config = stsdResult.config
            ?: return AlacInspectResult.Invalid(stsdResult.error ?: "ALAC track missing valid ALACSpecificConfig")

        // Parse sample sizes (stsz or compact stz2)
        val parsedStsz = when {
            stszBox != null -> parseStsz(source, stszBox!!)
            stz2Box != null -> parseStz2(source, stz2Box!!)
            else -> null
        } ?: return AlacInspectResult.Invalid("ALAC track missing or malformed stsz/stz2 sample-size table")
        val (sampleCount, constantSize, variableSizes) = parsedStsz
        if (sampleCount <= 0) {
            return AlacInspectResult.Invalid("ALAC track contains zero audio packets")
        }

        // Parse sample-to-chunk (stsc)
        val stsc = stscBox
            ?: return AlacInspectResult.Invalid("ALAC track missing stsc sample-to-chunk table")
        val parsedStsc = parseStsc(source, stsc)
            ?: return AlacInspectResult.Invalid("ALAC track has malformed stsc table")
        val (stscFirstChunks, stscSamplesPerChunk) = parsedStsc

        // Parse chunk offsets (stco or co64)
        val chunkOffsets = when {
            co64Box != null -> parseCo64(source, co64Box)
            stcoBox != null -> parseStco(source, stcoBox)
            else -> null
        } ?: return AlacInspectResult.Invalid("ALAC track missing or malformed stco/co64 chunk offset table")

        if (chunkOffsets.isEmpty()) {
            return AlacInspectResult.Invalid("ALAC track has zero audio chunks")
        }

        // Validate that sample table maps every packet completely within file bounds
        val validationError = validateMp4PacketBounds(
            fileSize = fileSize,
            sampleCount = sampleCount,
            constantSize = constantSize,
            variableSizes = variableSizes,
            chunkOffsets = chunkOffsets,
            stscFirstChunks = stscFirstChunks,
            stscSamplesPerChunk = stscSamplesPerChunk
        )
        if (validationError != null) {
            return AlacInspectResult.Invalid(validationError)
        }

        // Compute total frames / duration from stts (or mdhd fallback)
        val sttsTotalSamples = sttsBox?.let { parseSttsTotalDuration(source, it) } ?: -1L
        val totalValidFrames = when {
            sttsTotalSamples > 0L && (mdhdTimescale <= 0L || mdhdTimescale == config.sampleRate.toLong()) -> sttsTotalSamples
            mdhdTimescale == config.sampleRate.toLong() && mdhdDuration > 0L -> mdhdDuration
            else -> -1L
        }
        val durationMs = when {
            totalValidFrames > 0L -> (totalValidFrames * 1000L) / config.sampleRate.toLong()
            mdhdTimescale > 0L && mdhdDuration > 0L -> (mdhdDuration * 1000L) / mdhdTimescale
            else -> 0L
        }

        val packetIndex = AlacPacketIndex.Mp4Table(
            sampleCount = sampleCount,
            constantSampleSize = constantSize,
            sampleSizes = variableSizes,
            chunkOffsets = chunkOffsets,
            stscFirstChunks = stscFirstChunks,
            stscSamplesPerChunk = stscSamplesPerChunk
        )

        return AlacInspectResult.Alac(
            AlacTrackInfo(
                containerType = AlacContainerType.MP4_M4A,
                config = config,
                channelLayoutTag = stsdResult.channelLayoutTag,
                totalPackets = sampleCount,
                totalValidFrames = totalValidFrames,
                primingFrames = 0L,
                remainderFrames = 0L,
                durationMs = durationMs,
                sourceSizeBytes = fileSize,
                packetIndex = packetIndex
            )
        )
    }

    private fun parseStsd(source: SeekableByteSource, stsdBox: BoxHeader): StsdResult {
        if (stsdBox.payloadSize < 16L) {
            return StsdResult(false, null, null, null, null)
        }
        val hdr = ByteArray(8)
        if (!source.readFully(stsdBox.payloadStart, hdr, 0, 8)) {
            return StsdResult(false, null, null, null, null)
        }
        val entryCount = readUInt32BE(hdr, 4).coerceAtMost(64L).toInt()
        var cursor = stsdBox.payloadStart + 8L
        var detectedNonAlac: String? = null

        for (i in 0 until entryCount) {
            val entry = readBoxHeader(source, cursor, stsdBox.endOffset) ?: break
            if (entry.type == "alac") {
                val parsed = parseAlacSampleEntry(source, entry)
                if (parsed.config != null) {
                    return parsed
                }
                return StsdResult(
                    isAlacEntry = true,
                    config = null,
                    channelLayoutTag = parsed.channelLayoutTag,
                    detectedNonAlacCodec = null,
                    error = parsed.error ?: "Invalid ALACSpecificConfig in stsd->alac"
                )
            } else if (detectedNonAlac == null) {
                detectedNonAlac = entry.type
            }
            cursor = entry.endOffset
        }

        return StsdResult(false, null, null, detectedNonAlac, null)
    }

    private fun parseAlacSampleEntry(source: SeekableByteSource, entry: BoxHeader): StsdResult {
        // AudioSampleEntry starts with 28 bytes after the 8-byte box header (version 0).
        // QuickTime SoundSampleDescription v1 adds 16 bytes; v2 adds 36 bytes.
        if (entry.payloadSize < 28L) {
            return StsdResult(true, null, null, null, "ALAC sample entry truncated")
        }
        val entryHdr = ByteArray(28)
        if (!source.readFully(entry.payloadStart, entryHdr, 0, 28)) {
            return StsdResult(true, null, null, null, "Failed to read ALAC sample entry header")
        }
        val qtVersion = readUInt16BE(entryHdr, 8)
        val childOffsetsToTry = when (qtVersion) {
            1 -> longArrayOf(entry.payloadStart + 44L, entry.payloadStart + 28L)
            2 -> longArrayOf(entry.payloadStart + 64L, entry.payloadStart + 28L)
            else -> longArrayOf(entry.payloadStart + 28L)
        }

        for (childStart in childOffsetsToTry) {
            if (childStart >= entry.endOffset) continue
            val found = extractAlacConfigFromChildren(source, childStart, entry.endOffset, depth = 0)
            if (found.first != null) {
                return StsdResult(true, found.first, found.second, null, null)
            }
        }
        return StsdResult(true, null, null, null, "ALAC sample entry contains no valid ALACSpecificConfig atom")
    }

    private fun extractAlacConfigFromChildren(
        source: SeekableByteSource,
        start: Long,
        end: Long,
        depth: Int
    ): Pair<AlacSpecificConfig?, Int?> {
        if (depth > MAX_BOX_DEPTH) return null to null
        var config: AlacSpecificConfig? = null
        var channelLayoutTag: Int? = null

        var cursor = start
        while (cursor + 8L <= end) {
            val box = readBoxHeader(source, cursor, end) ?: break
            when (box.type) {
                "alac" -> {
                    val payloadLen = box.payloadSize
                    if (payloadLen in 24L..MAX_COOKIE_BYTES.toLong()) {
                        val payload = ByteArray(payloadLen.toInt())
                        if (source.readFully(box.payloadStart, payload, 0, payload.size)) {
                            // Standard MP4 ALAC atom is a FullBox: 4-byte version/flags + 24-byte config
                            val parsed = if (payload.size >= 28 &&
                                payload[0] == 0.toByte() && payload[1] == 0.toByte() &&
                                payload[2] == 0.toByte() && payload[3] == 0.toByte()
                            ) {
                                parseSpecificConfig(payload.copyOfRange(4, payload.size))
                                    ?: parseSpecificConfig(payload)
                            } else {
                                parseSpecificConfig(payload)
                            }
                            if (parsed != null) {
                                config = parsed
                            }
                        }
                    }
                }

                "wave" -> {
                    val nested = extractAlacConfigFromChildren(source, box.payloadStart, box.endOffset, depth + 1)
                    if (nested.first != null) config = nested.first
                    if (nested.second != null) channelLayoutTag = nested.second
                }

                "chan" -> {
                    if (box.payloadSize >= 8L) {
                        val buf = ByteArray(8)
                        if (source.readFully(box.payloadStart, buf, 0, 8)) {
                            // FullBox: 4-byte version/flags + 4-byte mChannelLayoutTag
                            channelLayoutTag = readInt32BE(buf, 4)
                        }
                    }
                }
            }
            cursor = box.endOffset
        }

        return config to channelLayoutTag
    }

    private fun parseStsz(source: SeekableByteSource, box: BoxHeader): Triple<Int, Int, IntArray?>? {
        if (box.payloadSize < 12L) return null
        val hdr = ByteArray(12)
        if (!source.readFully(box.payloadStart, hdr, 0, 12)) return null
        val constantSize = readInt32BE(hdr, 4)
        val countLong = readUInt32BE(hdr, 8)
        if (constantSize < 0 || countLong <= 0L || countLong > MAX_SAMPLE_COUNT.toLong()) return null
        val sampleCount = countLong.toInt()
        if (constantSize > 0) {
            return Triple(sampleCount, constantSize, null)
        }
        val neededBytes = countLong * 4L
        // Cap the staging allocation itself: a crafted header can claim 20M samples
        // (80 MB raw + 80 MB IntArray) and OOM the process before validation runs.
        if (neededBytes > 32L * 1024L * 1024L) return null
        if (box.payloadSize < 12L + neededBytes) return null
        val raw = ByteArray(neededBytes.toInt())
        if (!source.readFully(box.payloadStart + 12L, raw, 0, raw.size)) return null
        val sizes = IntArray(sampleCount)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until sampleCount) {
            val sz = bb.int
            if (sz <= 0 || sz > MAX_PACKET_BYTES) return null
            sizes[i] = sz
        }
        return Triple(sampleCount, 0, sizes)
    }

    /**
     * Compact sample-size table (`stz2`). Used by some camera/streaming muxers instead of `stsz`.
     * Layout: version/flags, 3 reserved bytes, 1-byte field size (4/8/16), 4-byte count, entries.
     */
    private fun parseStz2(source: SeekableByteSource, box: BoxHeader): Triple<Int, Int, IntArray?>? {
        if (box.payloadSize < 12L) return null
        val hdr = ByteArray(12)
        if (!source.readFully(box.payloadStart, hdr, 0, 12)) return null
        if (readUInt32BE(hdr, 0) != 0L) return null
        if (hdr[4].toInt() != 0 || hdr[5].toInt() != 0 || hdr[6].toInt() != 0) return null
        val fieldSize = hdr[7].toInt() and 0xFF
        if (fieldSize != 4 && fieldSize != 8 && fieldSize != 16) return null
        val countLong = readUInt32BE(hdr, 8)
        if (countLong <= 0L || countLong > MAX_SAMPLE_COUNT.toLong()) return null
        val sampleCount = countLong.toInt()
        val neededBytes = (countLong * fieldSize + 7L) / 8L
        if (box.payloadSize < 12L + neededBytes) return null
        val raw = ByteArray(neededBytes.toInt())
        if (!source.readFully(box.payloadStart + 12L, raw, 0, raw.size)) return null
        val sizes = IntArray(sampleCount)
        when (fieldSize) {
            16 -> {
                for (i in 0 until sampleCount) {
                    val sz = ((raw[i * 2].toInt() and 0xFF) shl 8) or (raw[i * 2 + 1].toInt() and 0xFF)
                    if (sz <= 0 || sz > MAX_PACKET_BYTES) return null
                    sizes[i] = sz
                }
            }

            8 -> {
                for (i in 0 until sampleCount) {
                    val sz = raw[i].toInt() and 0xFF
                    if (sz <= 0) return null
                    sizes[i] = sz
                }
            }

            else -> {
                for (i in 0 until sampleCount) {
                    val b = raw[i / 2].toInt() and 0xFF
                    val sz = if (i and 1 == 0) b ushr 4 else b and 0x0F
                    if (sz <= 0) return null
                    sizes[i] = sz
                }
            }
        }
        return Triple(sampleCount, 0, sizes)
    }

    private fun parseStsc(source: SeekableByteSource, box: BoxHeader): Pair<IntArray, IntArray>? {
        if (box.payloadSize < 8L) return null
        val hdr = ByteArray(8)
        if (!source.readFully(box.payloadStart, hdr, 0, 8)) return null
        val entryCountLong = readUInt32BE(hdr, 4)
        if (entryCountLong <= 0L || entryCountLong > MAX_SAMPLE_COUNT.toLong()) return null
        val entryCount = entryCountLong.toInt()
        val needed = entryCountLong * 12L
        if (needed > 32L * 1024L * 1024L) return null
        if (box.payloadSize < 8L + needed) return null
        val raw = ByteArray(needed.toInt())
        if (!source.readFully(box.payloadStart + 8L, raw, 0, raw.size)) return null
        val firstChunks = IntArray(entryCount)
        val samplesPerChunk = IntArray(entryCount)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until entryCount) {
            val fc = bb.int
            val spc = bb.int
            bb.int // sample_description_index
            if (fc <= 0 || spc <= 0) return null
            if (i > 0 && fc < firstChunks[i - 1]) return null
            firstChunks[i] = fc
            samplesPerChunk[i] = spc
        }
        return firstChunks to samplesPerChunk
    }

    private fun parseStco(source: SeekableByteSource, box: BoxHeader): LongArray? {
        if (box.payloadSize < 8L) return null
        val hdr = ByteArray(8)
        if (!source.readFully(box.payloadStart, hdr, 0, 8)) return null
        val entryCountLong = readUInt32BE(hdr, 4)
        if (entryCountLong <= 0L || entryCountLong > MAX_SAMPLE_COUNT.toLong()) return null
        val entryCount = entryCountLong.toInt()
        val needed = entryCountLong * 4L
        if (box.payloadSize < 8L + needed) return null
        val raw = ByteArray(needed.toInt())
        if (!source.readFully(box.payloadStart + 8L, raw, 0, raw.size)) return null
        val offsets = LongArray(entryCount)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until entryCount) {
            offsets[i] = bb.int.toLong() and 0xFFFFFFFFL
        }
        return offsets
    }

    private fun parseCo64(source: SeekableByteSource, box: BoxHeader): LongArray? {
        if (box.payloadSize < 8L) return null
        val hdr = ByteArray(8)
        if (!source.readFully(box.payloadStart, hdr, 0, 8)) return null
        val entryCountLong = readUInt32BE(hdr, 4)
        if (entryCountLong <= 0L || entryCountLong > MAX_SAMPLE_COUNT.toLong()) return null
        val entryCount = entryCountLong.toInt()
        val needed = entryCountLong * 8L
        if (box.payloadSize < 8L + needed) return null
        val raw = ByteArray(needed.toInt())
        if (!source.readFully(box.payloadStart + 8L, raw, 0, raw.size)) return null
        val offsets = LongArray(entryCount)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until entryCount) {
            val off = bb.long
            if (off < 0L) return null
            offsets[i] = off
        }
        return offsets
    }

    private fun parseSttsTotalDuration(source: SeekableByteSource, box: BoxHeader): Long {
        if (box.payloadSize < 8L) return -1L
        val hdr = ByteArray(8)
        if (!source.readFully(box.payloadStart, hdr, 0, 8)) return -1L
        val entryCountLong = readUInt32BE(hdr, 4)
        if (entryCountLong <= 0L || entryCountLong > 1_000_000L) return -1L
        val needed = entryCountLong * 8L
        if (box.payloadSize < 8L + needed) return -1L
        val raw = ByteArray(needed.toInt())
        if (!source.readFully(box.payloadStart + 8L, raw, 0, raw.size)) return -1L
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        var total = 0L
        for (i in 0 until entryCountLong.toInt()) {
            val count = bb.int.toLong() and 0xFFFFFFFFL
            val delta = bb.int.toLong() and 0xFFFFFFFFL
            total += count * delta
        }
        return total
    }

    private fun validateMp4PacketBounds(
        fileSize: Long,
        sampleCount: Int,
        constantSize: Int,
        variableSizes: IntArray?,
        chunkOffsets: LongArray,
        stscFirstChunks: IntArray,
        stscSamplesPerChunk: IntArray
    ): String? {
        var sampleIdx = 0
        var stscIdx = 0
        val chunkCount = chunkOffsets.size
        val stscCount = stscFirstChunks.size

        for (chunkOneBased in 1..chunkCount) {
            if (sampleIdx >= sampleCount) break
            while (stscIdx + 1 < stscCount && stscFirstChunks[stscIdx + 1] <= chunkOneBased) {
                stscIdx++
            }
            val spc = stscSamplesPerChunk[stscIdx]
            var pos = chunkOffsets[chunkOneBased - 1]
            if (pos < 0L || pos >= fileSize) {
                return "MP4 ALAC chunk #$chunkOneBased offset ($pos) exceeds file size ($fileSize)"
            }
            val samplesToConsume = minOf(spc, sampleCount - sampleIdx)
            for (s in 0 until samplesToConsume) {
                val len = if (constantSize > 0) constantSize else variableSizes!![sampleIdx]
                if (len <= 0 || len > MAX_PACKET_BYTES) {
                    return "Invalid ALAC packet length $len at sample #$sampleIdx"
                }
                if (pos + len.toLong() > fileSize) {
                    return "MP4 ALAC audio data is truncated at sample #$sampleIdx (needed ${pos + len}, file size $fileSize)"
                }
                pos += len.toLong()
                sampleIdx++
            }
        }

        if (sampleIdx != sampleCount) {
            return "MP4 ALAC sample table incomplete: mapped $sampleIdx of $sampleCount packets"
        }
        return null
    }

    // ============================================================================================
    // Apple Core Audio Format (CAF) Parser
    // ============================================================================================

    private fun parseCaf(source: SeekableByteSource): AlacInspectResult {
        val fileSize = source.size
        if (fileSize < 8L + 12L + 32L) {
            return AlacInspectResult.Invalid("CAF file too small ($fileSize bytes)")
        }

        val fileHdr = ByteArray(8)
        if (!source.readFully(0L, fileHdr, 0, 8)) {
            return AlacInspectResult.Invalid("Failed to read CAF header")
        }
        if (!matchesFourCC(fileHdr, 0, "caff")) {
            return AlacInspectResult.NotAlac()
        }
        val version = readUInt16BE(fileHdr, 4)
        if (version != 1) {
            return AlacInspectResult.Invalid("Unsupported CAF version: $version")
        }

        var descFormatId: String? = null
        var descSampleRate = 0.0
        var descChannels = 0
        var kukiBytes: ByteArray? = null
        var channelLayoutTag: Int? = null
        var paktDataStart = -1L
        var paktDataSize = -1L
        var dataAudioStart = -1L
        var dataAudioEnd = -1L

        var cursor = 8L
        val chunkHdr = ByteArray(12)
        while (cursor + 12L <= fileSize) {
            if (!source.readFully(cursor, chunkHdr, 0, 12)) break
            val chunkType = fourCC(chunkHdr, 0)
            val chunkSize = readInt64BE(chunkHdr, 4)
            val payloadStart = cursor + 12L

            val payloadEnd: Long
            if (chunkSize == -1L) {
                if (chunkType != "data") {
                    return AlacInspectResult.Invalid("CAF chunk '$chunkType' has invalid -1 size")
                }
                payloadEnd = fileSize
            } else if (chunkSize < 0L || payloadStart + chunkSize > fileSize) {
                return AlacInspectResult.Invalid(
                    "CAF chunk '$chunkType' truncated (offset=$payloadStart, size=$chunkSize, fileSize=$fileSize)"
                )
            } else {
                payloadEnd = payloadStart + chunkSize
            }

            when (chunkType) {
                "desc" -> {
                    if (chunkSize < 32L) {
                        return AlacInspectResult.Invalid("CAF 'desc' chunk too small ($chunkSize bytes)")
                    }
                    val desc = ByteArray(32)
                    if (!source.readFully(payloadStart, desc, 0, 32)) {
                        return AlacInspectResult.Invalid("Failed to read CAF 'desc' chunk")
                    }
                    descSampleRate = Double.fromBits(readInt64BE(desc, 0))
                    descFormatId = fourCC(desc, 8)
                    descChannels = readInt32BE(desc, 24)
                    if (descFormatId != "alac") {
                        return AlacInspectResult.NotAlac(descFormatId)
                    }
                }

                "kuki" -> {
                    if (chunkSize in 24L..MAX_COOKIE_BYTES.toLong()) {
                        val buf = ByteArray(chunkSize.toInt())
                        if (source.readFully(payloadStart, buf, 0, buf.size)) {
                            kukiBytes = buf
                        }
                    }
                }

                "chan" -> {
                    if (chunkSize >= 4L) {
                        val buf = ByteArray(4)
                        if (source.readFully(payloadStart, buf, 0, 4)) {
                            channelLayoutTag = readInt32BE(buf, 0)
                        }
                    }
                }

                "pakt" -> {
                    paktDataStart = payloadStart
                    paktDataSize = payloadEnd - payloadStart
                }

                "data" -> {
                    if (payloadEnd - payloadStart < 4L) {
                        return AlacInspectResult.Invalid("CAF 'data' chunk missing editCount header")
                    }
                    // Skip 4-byte mEditCount
                    dataAudioStart = payloadStart + 4L
                    dataAudioEnd = payloadEnd
                }
            }

            if (chunkSize == -1L) break
            cursor = payloadEnd
        }

        if (descFormatId == null) {
            return AlacInspectResult.Invalid("CAF file missing required 'desc' chunk")
        }
        if (descFormatId != "alac") {
            return AlacInspectResult.NotAlac(descFormatId)
        }
        val cookie = kukiBytes
            ?: return AlacInspectResult.Invalid("CAF ALAC file missing required 'kuki' magic cookie")
        val config = parseSpecificConfig(cookie)
            ?: return AlacInspectResult.Invalid("CAF ALAC file has invalid 'kuki' ALACSpecificConfig")

        if (descChannels > 0 && descChannels != config.numChannels) {
            return AlacInspectResult.Invalid(
                "CAF channel count mismatch: desc=$descChannels vs config=${config.numChannels}"
            )
        }
        if (descSampleRate > 0.0 && kotlin.math.abs(descSampleRate - config.sampleRate.toDouble()) > 1.0) {
            return AlacInspectResult.Invalid(
                "CAF sample rate mismatch: desc=$descSampleRate vs config=${config.sampleRate}"
            )
        }
        if (dataAudioStart < 0L || dataAudioEnd <= dataAudioStart) {
            return AlacInspectResult.Invalid("CAF ALAC file missing audio 'data' chunk")
        }
        if (paktDataStart < 0L || paktDataSize < 24L) {
            return AlacInspectResult.Invalid("CAF ALAC file missing required 'pakt' packet table")
        }

        // Parse CAF Packet Table ('pakt')
        val paktBytes = ByteArray(paktDataSize.toInt())
        if (!source.readFully(paktDataStart, paktBytes, 0, paktBytes.size)) {
            return AlacInspectResult.Invalid("Failed to read CAF 'pakt' chunk")
        }
        val numPacketsLong = readInt64BE(paktBytes, 0)
        val validFrames = readInt64BE(paktBytes, 8)
        val primingFrames = readInt32BE(paktBytes, 16).toLong().coerceAtLeast(0L)
        val remainderFrames = readInt32BE(paktBytes, 20).toLong().coerceAtLeast(0L)

        if (numPacketsLong <= 0L || numPacketsLong > MAX_SAMPLE_COUNT.toLong()) {
            return AlacInspectResult.Invalid("CAF 'pakt' invalid packet count: $numPacketsLong")
        }
        val numPackets = numPacketsLong.toInt()
        val packetSizes = IntArray(numPackets)
        var pos = 24
        var totalPacketBytes = 0L

        for (i in 0 until numPackets) {
            var value = 0L
            var byteCount = 0
            while (true) {
                if (pos >= paktBytes.size) {
                    return AlacInspectResult.Invalid("CAF 'pakt' VLQ table truncated at packet #$i")
                }
                val b = paktBytes[pos++].toInt() and 0xFF
                value = (value shl 7) or (b and 0x7F).toLong()
                byteCount++
                if (byteCount > 5 || value > MAX_PACKET_BYTES.toLong()) {
                    return AlacInspectResult.Invalid("CAF 'pakt' invalid VLQ packet size at packet #$i")
                }
                if ((b and 0x80) == 0) break
            }
            val pktSize = value.toInt()
            if (pktSize <= 0) {
                return AlacInspectResult.Invalid("CAF 'pakt' zero-length packet at index #$i")
            }
            packetSizes[i] = pktSize
            totalPacketBytes += pktSize.toLong()
        }

        val availableAudioBytes = dataAudioEnd - dataAudioStart
        if (totalPacketBytes > availableAudioBytes) {
            return AlacInspectResult.Invalid(
                "CAF ALAC audio data is truncated (expected $totalPacketBytes bytes, available $availableAudioBytes bytes)"
            )
        }

        val durationMs = if (validFrames > 0L) {
            (validFrames * 1000L) / config.sampleRate.toLong()
        } else {
            0L
        }

        return AlacInspectResult.Alac(
            AlacTrackInfo(
                containerType = AlacContainerType.CAF,
                config = config,
                channelLayoutTag = channelLayoutTag,
                totalPackets = numPackets,
                totalValidFrames = validFrames,
                primingFrames = primingFrames,
                remainderFrames = remainderFrames,
                durationMs = durationMs,
                sourceSizeBytes = fileSize,
                packetIndex = AlacPacketIndex.CafTable(
                    dataStartOffset = dataAudioStart,
                    dataEndOffset = dataAudioEnd,
                    packetSizes = packetSizes
                )
            )
        )
    }

    // ============================================================================================
    // Binary Helpers
    // ============================================================================================

    private fun matchesFourCC(buf: ByteArray, offset: Int, fourCC: String): Boolean {
        if (offset < 0 || offset + 4 > buf.size || fourCC.length != 4) return false
        return buf[offset].toInt().toChar() == fourCC[0] &&
            buf[offset + 1].toInt().toChar() == fourCC[1] &&
            buf[offset + 2].toInt().toChar() == fourCC[2] &&
            buf[offset + 3].toInt().toChar() == fourCC[3]
    }

    private fun fourCC(buf: ByteArray, offset: Int): String {
        return String(
            charArrayOf(
                (buf[offset].toInt() and 0xFF).toChar(),
                (buf[offset + 1].toInt() and 0xFF).toChar(),
                (buf[offset + 2].toInt() and 0xFF).toChar(),
                (buf[offset + 3].toInt() and 0xFF).toChar()
            )
        )
    }

    private fun readUInt16BE(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
    }

    private fun readInt32BE(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
    }

    private fun readUInt32BE(buf: ByteArray, offset: Int): Long {
        return readInt32BE(buf, offset).toLong() and 0xFFFFFFFFL
    }

    private fun readInt64BE(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toInt() and 0xFF).toLong() shl 56) or
            ((buf[offset + 1].toInt() and 0xFF).toLong() shl 48) or
            ((buf[offset + 2].toInt() and 0xFF).toLong() shl 40) or
            ((buf[offset + 3].toInt() and 0xFF).toLong() shl 32) or
            ((buf[offset + 4].toInt() and 0xFF).toLong() shl 24) or
            ((buf[offset + 5].toInt() and 0xFF).toLong() shl 16) or
            ((buf[offset + 6].toInt() and 0xFF).toLong() shl 8) or
            (buf[offset + 7].toInt() and 0xFF).toLong()
    }
}
