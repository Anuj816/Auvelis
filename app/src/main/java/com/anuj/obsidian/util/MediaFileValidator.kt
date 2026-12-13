package com.anuj.obsidian.util

import java.io.File
import java.io.RandomAccessFile

data class MediaValidationResult(
    val container: String,
    val mimeType: String,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val bitDepth: Int = 0,
    val durationMs: Long = 0L,
    val fileSize: Long = 0L,
    val isStructurallyValid: Boolean = false,
    val failureReason: String? = null
)

object MediaFileValidator {

    fun validate(file: File?): MediaValidationResult {
        if (file == null || !file.exists()) {
            return MediaValidationResult(
                container = "UNKNOWN",
                mimeType = "application/octet-stream",
                fileSize = 0L,
                isStructurallyValid = false,
                failureReason = "File does not exist"
            )
        }
        val size = file.length()
        if (size < 12L) {
            return MediaValidationResult(
                container = "UNKNOWN",
                mimeType = "application/octet-stream",
                fileSize = size,
                isStructurallyValid = false,
                failureReason = "File size too small (< 12 bytes)"
            )
        }

        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(12)
                raf.readFully(magic)

                when {
                    // FLAC: 'fLaC'
                    fourCcMatches(magic, 0, 'f', 'L', 'a', 'C') -> {
                        validateFlac(raf, size)
                    }
                    // MP4 / M4A / ALAC: 'ftyp' or 'styp' at offset 4
                    fourCcMatches(magic, 4, 'f', 't', 'y', 'p') ||
                        fourCcMatches(magic, 4, 's', 't', 'y', 'p') -> {
                        validateM4a(file, raf, size)
                    }
                    // WAV: 'RIFF' ... 'WAVE'
                    fourCcMatches(magic, 0, 'R', 'I', 'F', 'F') &&
                        fourCcMatches(magic, 8, 'W', 'A', 'V', 'E') -> {
                        validateWav(raf, size)
                    }
                    // AIFF / AIFC: 'FORM' ... 'AIFF' or 'AIFC'
                    fourCcMatches(magic, 0, 'F', 'O', 'R', 'M') &&
                        (fourCcMatches(magic, 8, 'A', 'I', 'F', 'F') ||
                            fourCcMatches(magic, 8, 'A', 'I', 'F', 'C')) -> {
                        validateAiff(raf, size)
                    }
                    // Core Audio Format (CAF: PCM / ALAC): 'caff'
                    fourCcMatches(magic, 0, 'c', 'a', 'f', 'f') -> {
                        validateCaf(file, raf, size)
                    }
                    // OGG: 'OggS'
                    fourCcMatches(magic, 0, 'O', 'g', 'g', 'S') -> {
                        validateOgg(raf, size)
                    }
                    // EBML / WebM / Matroska (.webm / .weba / .mka): 1A 45 DF A3
                    magic[0] == 0x1A.toByte() &&
                        magic[1] == 0x45.toByte() &&
                        magic[2] == 0xDF.toByte() &&
                        magic[3] == 0xA3.toByte() -> {
                        validateEbml(raf, size)
                    }
                    // ID3v2 ("ID3") -> MP3 (or ID3-tagged AAC/AIFF)
                    magic[0] == 0x49.toByte() && magic[1] == 0x44.toByte() && magic[2] == 0x33.toByte() -> {
                        validateMp3(raf, size, magic)
                    }
                    // Raw ADTS AAC frame sync (12-bit 0xFFF, layer == 00)
                    isValidAdtsHeader(magic, 0) -> {
                        validateAdtsAac(magic, size)
                    }
                    // Raw MPEG audio frame sync (11-bit 0xFFE, version != 01, layer != 00)
                    isValidMpegFrameHeader(magic, 0) -> {
                        validateMp3(raf, size, magic)
                    }
                    else -> {
                        MediaValidationResult(
                            container = "UNKNOWN",
                            mimeType = "application/octet-stream",
                            fileSize = size,
                            isStructurallyValid = false,
                            failureReason = "Unrecognized media magic bytes"
                        )
                    }
                }
            }
        } catch (e: Exception) {
            MediaValidationResult(
                container = "UNKNOWN",
                mimeType = "application/octet-stream",
                fileSize = size,
                isStructurallyValid = false,
                failureReason = "Error reading file: ${e.message}"
            )
        }
    }

    private fun fourCcMatches(buf: ByteArray, offset: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean {
        return buf[offset] == c0.code.toByte() &&
            buf[offset + 1] == c1.code.toByte() &&
            buf[offset + 2] == c2.code.toByte() &&
            buf[offset + 3] == c3.code.toByte()
    }

    private fun isValidMpegFrameHeader(buf: ByteArray, offset: Int): Boolean {
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return false
        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        val b2 = buf[offset + 2].toInt() and 0xFF
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        return versionBits != 1 && layerBits != 0 && bitrateIdx != 0x0F && sampleRateIdx != 3
    }

    private fun isValidAdtsHeader(buf: ByteArray, offset: Int): Boolean {
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return false
        val b2 = buf[offset + 2].toInt() and 0xFF
        val profileBits = (b2 ushr 6) and 0x03
        val sampleRateIdx = (b2 ushr 2) and 0x0F
        return profileBits != 3 && sampleRateIdx < 13
    }

    private fun validateWav(raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        try {
            var pos = 12L
            var audioFormat = 1
            var numChannels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var hasFmt = false
            var hasData = false
            var dataSize = 0L

            val buf = ByteArray(8)
            val fmtBuf = ByteArray(16)
            while (pos + 8L <= fileSize) {
                raf.seek(pos)
                if (raf.read(buf) < 8) break
                val chunkSize = (
                    ((buf[7].toInt() and 0xFF) shl 24) or
                        ((buf[6].toInt() and 0xFF) shl 16) or
                        ((buf[5].toInt() and 0xFF) shl 8) or
                        (buf[4].toInt() and 0xFF)
                    ).toLong() and 0xFFFFFFFFL

                if (chunkSize < 0 || pos + 8L + chunkSize > fileSize + 1L) {
                    return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "WAV chunk size out of bounds")
                }

                if (fourCcMatches(buf, 0, 'f', 'm', 't', ' ') && chunkSize >= 16) {
                    hasFmt = true
                    raf.readFully(fmtBuf)
                    audioFormat = ((fmtBuf[1].toInt() and 0xFF) shl 8) or (fmtBuf[0].toInt() and 0xFF)
                    numChannels = ((fmtBuf[3].toInt() and 0xFF) shl 8) or (fmtBuf[2].toInt() and 0xFF)
                    sampleRate = (
                        ((fmtBuf[7].toInt() and 0xFF) shl 24) or
                            ((fmtBuf[6].toInt() and 0xFF) shl 16) or
                            ((fmtBuf[5].toInt() and 0xFF) shl 8) or
                            (fmtBuf[4].toInt() and 0xFF)
                        )
                    val blockAlign = ((fmtBuf[13].toInt() and 0xFF) shl 8) or (fmtBuf[12].toInt() and 0xFF)
                    bitsPerSample = ((fmtBuf[15].toInt() and 0xFF) shl 8) or (fmtBuf[14].toInt() and 0xFF)

                    if (audioFormat != 1 && audioFormat != 3 && audioFormat != 65534) {
                        return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Unsupported WAV audio format ($audioFormat)")
                    }
                    if (numChannels !in 1..8) {
                        return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid channel count ($numChannels)")
                    }
                    if (sampleRate !in 1000..768000) {
                        return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid sample rate ($sampleRate)")
                    }
                    if (bitsPerSample !in intArrayOf(8, 16, 20, 24, 32)) {
                        return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid bit depth ($bitsPerSample)")
                    }
                    val expectedBlockAlign = numChannels * ((bitsPerSample + 7) / 8)
                    if (blockAlign <= 0 || blockAlign != expectedBlockAlign) {
                        return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid WAV blockAlign ($blockAlign != $expectedBlockAlign)")
                    }
                } else if (fourCcMatches(buf, 0, 'd', 'a', 't', 'a')) {
                    hasData = true
                    dataSize = chunkSize
                    break
                }
                pos += 8L + chunkSize + (chunkSize and 1L)
            }

            if (!hasFmt || !hasData) {
                return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing fmt or data chunk")
            }
            if (dataSize <= 0L) {
                return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Empty WAV data chunk")
            }
            if (pos + 8L + dataSize > fileSize) {
                return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "Truncated WAV data chunk")
            }
            val frameBytes = numChannels * ((bitsPerSample + 7) / 8)
            if (frameBytes <= 0 || dataSize % frameBytes.toLong() != 0L) {
                return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = "WAV data chunk not aligned to PCM frame boundary")
            }
            val durationMs = if (sampleRate > 0) ((dataSize / frameBytes.toLong()) * 1000L) / sampleRate.toLong() else 0L

            return MediaValidationResult(
                container = "WAV",
                mimeType = "audio/wav",
                sampleRate = sampleRate,
                channels = numChannels,
                bitDepth = bitsPerSample,
                durationMs = durationMs,
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("WAV", "audio/wav", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateAiff(raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        try {
            var pos = 12L
            var hasComm = false
            var hasSsnd = false
            var channels = 0
            var bitsPerSample = 0
            val buf = ByteArray(8)
            val commBuf = ByteArray(8)
            while (pos + 8L <= fileSize) {
                raf.seek(pos)
                if (raf.read(buf) < 8) break
                val chunkSize = (
                    ((buf[4].toInt() and 0xFF) shl 24) or
                        ((buf[5].toInt() and 0xFF) shl 16) or
                        ((buf[6].toInt() and 0xFF) shl 8) or
                        (buf[7].toInt() and 0xFF)
                    ).toLong() and 0xFFFFFFFFL
                if (chunkSize < 0L || pos + 8L + chunkSize > fileSize + 1L) {
                    return MediaValidationResult("AIFF", "audio/aiff", fileSize = fileSize, isStructurallyValid = false, failureReason = "AIFF chunk size out of bounds")
                }
                if (fourCcMatches(buf, 0, 'C', 'O', 'M', 'M') && chunkSize >= 18L) {
                    hasComm = true
                    raf.readFully(commBuf)
                    channels = ((commBuf[0].toInt() and 0xFF) shl 8) or (commBuf[1].toInt() and 0xFF)
                    bitsPerSample = ((commBuf[6].toInt() and 0xFF) shl 8) or (commBuf[7].toInt() and 0xFF)
                    if (channels !in 1..8) {
                        return MediaValidationResult("AIFF", "audio/aiff", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid AIFF channel count ($channels)")
                    }
                } else if (fourCcMatches(buf, 0, 'S', 'S', 'N', 'D')) {
                    hasSsnd = true
                    break
                }
                pos += 8L + chunkSize + (chunkSize and 1L)
            }
            if (!hasComm || !hasSsnd) {
                return MediaValidationResult("AIFF", "audio/aiff", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing AIFF COMM or SSND chunk")
            }
            return MediaValidationResult(
                container = "AIFF",
                mimeType = "audio/aiff",
                channels = channels,
                bitDepth = bitsPerSample,
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("AIFF", "audio/aiff", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateCaf(file: File, raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        return try {
            if (fileSize < 40L) {
                return MediaValidationResult("CAF", "audio/x-caf", fileSize = fileSize, isStructurallyValid = false, failureReason = "CAF file too small (<40 bytes)")
            }
            when (val alacCheck = AlacContainerParser.inspect(file)) {
                is AlacInspectResult.Alac -> {
                    val cfg = alacCheck.info.config
                    return MediaValidationResult(
                        container = "ALAC",
                        mimeType = "audio/alac",
                        sampleRate = cfg.sampleRate,
                        channels = cfg.numChannels,
                        bitDepth = cfg.bitDepth,
                        durationMs = alacCheck.info.durationMs,
                        fileSize = fileSize,
                        isStructurallyValid = true
                    )
                }

                is AlacInspectResult.Invalid -> {
                    if (alacCheck.reason.contains("ALAC", ignoreCase = true)) {
                        return MediaValidationResult("CAF", "audio/x-caf", fileSize = fileSize, isStructurallyValid = false, failureReason = alacCheck.reason)
                    }
                }

                is AlacInspectResult.NotAlac -> {
                    // Non-ALAC CAF (e.g. LPCM): validate basic desc + data structure
                }
            }
            var pos = 8L
            var hasDesc = false
            var hasData = false
            val chunkHeader = ByteArray(12)
            while (pos + 12L <= fileSize) {
                raf.seek(pos)
                if (raf.read(chunkHeader) < 12) break
                var chunkSize = 0L
                for (i in 4 until 12) {
                    chunkSize = (chunkSize shl 8) or (chunkHeader[i].toInt() and 0xFF).toLong()
                }
                if (fourCcMatches(chunkHeader, 0, 'd', 'e', 's', 'c')) {
                    hasDesc = true
                } else if (fourCcMatches(chunkHeader, 0, 'd', 'a', 't', 'a')) {
                    hasData = true
                    break
                }
                if (chunkSize < 0L) break // -1 means unspecified trailing data length
                if (pos + 12L + chunkSize > fileSize + 1L) break
                pos += 12L + chunkSize
            }
            if (!hasDesc || !hasData) {
                return MediaValidationResult("CAF", "audio/x-caf", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing CAF desc or data chunk")
            }
            MediaValidationResult("CAF", "audio/x-caf", fileSize = fileSize, isStructurallyValid = true)
        } catch (e: Exception) {
            MediaValidationResult("CAF", "audio/x-caf", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateEbml(raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        return try {
            if (fileSize < 32L) {
                return MediaValidationResult("WEBM", "audio/webm", fileSize = fileSize, isStructurallyValid = false, failureReason = "WebM/Matroska file too small (<32 bytes)")
            }
            raf.seek(0L)
            val scanLen = minOf(fileSize, 4096L).toInt()
            val buf = ByteArray(scanLen)
            raf.readFully(buf)
            // Look for Segment (0x18 0x53 0x80 0x67) or DocType ("webm" / "matroska") within the EBML header window
            var hasSegment = false
            var isMatroskaOrWebm = false
            for (i in 4 until scanLen - 3) {
                if (buf[i] == 0x18.toByte() && buf[i + 1] == 0x53.toByte() && buf[i + 2] == 0x80.toByte() && buf[i + 3] == 0x67.toByte()) {
                    hasSegment = true
                    break
                }
                if (!isMatroskaOrWebm && (
                        fourCcMatches(buf, i, 'w', 'e', 'b', 'm') ||
                            fourCcMatches(buf, i, 'm', 'a', 't', 'r')
                        )
                ) {
                    isMatroskaOrWebm = true
                }
            }
            if (!hasSegment && !isMatroskaOrWebm) {
                return MediaValidationResult("WEBM", "audio/webm", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing WebM/Matroska Segment or DocType")
            }
            MediaValidationResult("WEBM", "audio/webm", fileSize = fileSize, isStructurallyValid = true)
        } catch (e: Exception) {
            MediaValidationResult("WEBM", "audio/webm", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateAdtsAac(magic: ByteArray, fileSize: Long): MediaValidationResult {
        if (fileSize < 16L) {
            return MediaValidationResult("AAC", "audio/aac", fileSize = fileSize, isStructurallyValid = false, failureReason = "ADTS AAC file too small")
        }
        val frameLen = (((magic[3].toInt() and 0x03) shl 11) or
            ((magic[4].toInt() and 0xFF) shl 3) or
            ((magic[5].toInt() and 0xE0) ushr 5))
        if (frameLen in 7..fileSize) {
            return MediaValidationResult("AAC", "audio/aac", fileSize = fileSize, isStructurallyValid = true)
        }
        return MediaValidationResult("AAC", "audio/aac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid ADTS AAC frame length ($frameLen)")
    }

    private fun validateFlac(raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        try {
            if (fileSize < 42L) {
                return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "FLAC file too small (<42 bytes)")
            }

            raf.seek(4) // Skip 'fLaC'
            var isLastBlock = false
            var sampleRate = 0
            var numChannels = 0
            var bitsPerSample = 0
            var foundStreamInfo = false
            val headerBuf = ByteArray(4)
            val streamInfo = ByteArray(34)

            while (!isLastBlock && raf.filePointer < fileSize) {
                if (raf.read(headerBuf) < 4) break

                val headerInt = ((headerBuf[0].toInt() and 0xFF) shl 24) or
                    ((headerBuf[1].toInt() and 0xFF) shl 16) or
                    ((headerBuf[2].toInt() and 0xFF) shl 8) or
                    (headerBuf[3].toInt() and 0xFF)

                isLastBlock = (headerInt and 0x80000000.toInt()) != 0
                val blockType = (headerInt ushr 24) and 0x7F
                val blockLength = headerInt and 0x00FFFFFF

                if (blockLength < 0 || raf.filePointer + blockLength > fileSize) {
                    return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid FLAC metadata block length ($blockLength)")
                }

                if (blockType == 0) { // STREAMINFO
                    if (blockLength < 34) {
                        return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid STREAMINFO length ($blockLength)")
                    }
                    raf.readFully(streamInfo)
                    foundStreamInfo = true

                    // Extract sample rate (20 bits), channels (3 bits), bits per sample (5 bits)
                    val b10 = streamInfo[10].toInt() and 0xFF
                    val b11 = streamInfo[11].toInt() and 0xFF
                    val b12 = streamInfo[12].toInt() and 0xFF
                    val b13 = streamInfo[13].toInt() and 0xFF

                    sampleRate = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
                    numChannels = ((b12 ushr 1) and 0x07) + 1
                    bitsPerSample = (((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1

                    if (sampleRate !in 1..384000) {
                        return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid FLAC sample rate ($sampleRate)")
                    }
                    if (numChannels !in 1..8) {
                        return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid FLAC channel count ($numChannels)")
                    }
                    if (bitsPerSample !in 4..32) {
                        return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid FLAC bit depth ($bitsPerSample)")
                    }

                    // Seek past rest of STREAMINFO if > 34
                    if (blockLength > 34) {
                        raf.seek(raf.filePointer + (blockLength - 34))
                    }
                } else {
                    raf.seek(raf.filePointer + blockLength)
                }
            }

            if (!foundStreamInfo) {
                return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing STREAMINFO block in FLAC header")
            }

            return MediaValidationResult(
                container = "FLAC",
                mimeType = "audio/flac",
                sampleRate = sampleRate,
                channels = numChannels,
                bitDepth = bitsPerSample,
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("FLAC", "audio/flac", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateM4a(file: File, raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        try {
            if (fileSize < 32L) {
                return MediaValidationResult("M4A", "audio/mp4", fileSize = fileSize, isStructurallyValid = false, failureReason = "M4A file too small (<32 bytes)")
            }

            var pos = 0L
            var foundFtyp = false
            var foundMediaBox = false
            val boxBuf = ByteArray(8)
            val extBuf = ByteArray(8)

            while (pos + 8L <= fileSize) {
                raf.seek(pos)
                if (raf.read(boxBuf) < 8) break

                var boxSize = (
                    ((boxBuf[0].toInt() and 0xFF).toLong() shl 24) or
                        ((boxBuf[1].toInt() and 0xFF).toLong() shl 16) or
                        ((boxBuf[2].toInt() and 0xFF).toLong() shl 8) or
                        (boxBuf[3].toInt() and 0xFF).toLong()
                    )

                var headerSize = 8L
                if (boxSize == 1L) {
                    if (raf.read(extBuf) < 8) break
                    boxSize = 0L
                    for (b in extBuf) {
                        boxSize = (boxSize shl 8) or (b.toInt() and 0xFF).toLong()
                    }
                    headerSize = 16L
                } else if (boxSize == 0L) {
                    // Trailing null padding or last open-ended box: if valid headers already parsed, accept cleanly.
                    if (foundFtyp && foundMediaBox) break
                    boxSize = fileSize - pos
                }

                if (boxSize < headerSize || pos + boxSize > fileSize) {
                    // Some encoders append trailing zero padding or ID3v1/v2 footer after mdat/moov.
                    if (foundFtyp && foundMediaBox) {
                        break
                    }
                    val boxType = String(boxBuf, 4, 4, Charsets.ISO_8859_1)
                    return MediaValidationResult("M4A", "audio/mp4", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid ISO-BMFF box size for box '$boxType'")
                }

                if (fourCcMatches(boxBuf, 4, 'f', 't', 'y', 'p') || fourCcMatches(boxBuf, 4, 's', 't', 'y', 'p')) {
                    foundFtyp = true
                } else if (fourCcMatches(boxBuf, 4, 'm', 'o', 'o', 'v') ||
                    fourCcMatches(boxBuf, 4, 'm', 'd', 'a', 't') ||
                    fourCcMatches(boxBuf, 4, 'm', 'o', 'o', 'f')
                ) {
                    foundMediaBox = true
                }

                pos += boxSize
            }

            if (!foundFtyp || !foundMediaBox) {
                return MediaValidationResult("M4A", "audio/mp4", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing ftyp, moov, moof, or mdat box in ISO-BMFF container")
            }

            // Inspect ALAC tracks strictly without breaking minimal non-ALAC M4A containers
            when (val alacCheck = AlacContainerParser.inspect(file)) {
                is AlacInspectResult.Alac -> {
                    val cfg = alacCheck.info.config
                    return MediaValidationResult(
                        container = "ALAC",
                        mimeType = "audio/alac",
                        sampleRate = cfg.sampleRate,
                        channels = cfg.numChannels,
                        bitDepth = cfg.bitDepth,
                        durationMs = alacCheck.info.durationMs,
                        fileSize = fileSize,
                        isStructurallyValid = true
                    )
                }

                is AlacInspectResult.Invalid -> {
                    if (alacCheck.reason.contains("ALAC", ignoreCase = true)) {
                        return MediaValidationResult(
                            container = "ALAC",
                            mimeType = "audio/alac",
                            fileSize = fileSize,
                            isStructurallyValid = false,
                            failureReason = alacCheck.reason
                        )
                    }
                }

                is AlacInspectResult.NotAlac -> Unit
            }

            return MediaValidationResult(
                container = "M4A",
                mimeType = "audio/mp4",
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("M4A", "audio/mp4", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateOgg(raf: RandomAccessFile, fileSize: Long): MediaValidationResult {
        try {
            if (fileSize < 27L) {
                return MediaValidationResult("OGG", "audio/ogg", fileSize = fileSize, isStructurallyValid = false, failureReason = "OGG file too small (<27 bytes)")
            }

            raf.seek(0)
            val header = ByteArray(27)
            raf.readFully(header)

            if (!fourCcMatches(header, 0, 'O', 'g', 'g', 'S')) {
                return MediaValidationResult("OGG", "audio/ogg", fileSize = fileSize, isStructurallyValid = false, failureReason = "Missing OggS magic header")
            }

            val version = header[4].toInt() and 0xFF
            if (version != 0) {
                return MediaValidationResult("OGG", "audio/ogg", fileSize = fileSize, isStructurallyValid = false, failureReason = "Unsupported Ogg version ($version)")
            }

            val pageSegments = header[26].toInt() and 0xFF
            val segmentTable = ByteArray(pageSegments)
            raf.readFully(segmentTable)

            var bodySize = 0L
            for (s in segmentTable) {
                bodySize += (s.toInt() and 0xFF)
            }

            val totalPageSize = 27L + pageSegments + bodySize
            if (totalPageSize > fileSize) {
                return MediaValidationResult("OGG", "audio/ogg", fileSize = fileSize, isStructurallyValid = false, failureReason = "First Ogg page exceeds file bounds")
            }

            return MediaValidationResult(
                container = "OGG",
                mimeType = "audio/ogg",
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("OGG", "audio/ogg", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }

    private fun validateMp3(raf: RandomAccessFile, fileSize: Long, magicHeader: ByteArray): MediaValidationResult {
        try {
            if (fileSize < 32L) {
                return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = "MP3 file too small (<32 bytes)")
            }

            var audioStartOffset = 0L
            if (magicHeader[0] == 0x49.toByte() && magicHeader[1] == 0x44.toByte() && magicHeader[2] == 0x33.toByte()) { // ID3v2
                val tagSize = ((magicHeader[6].toInt() and 0x7F) shl 21) or
                    ((magicHeader[7].toInt() and 0x7F) shl 14) or
                    ((magicHeader[8].toInt() and 0x7F) shl 7) or
                    (magicHeader[9].toInt() and 0x7F)
                val hasFooter = (magicHeader[5].toInt() and 0x10) != 0
                audioStartOffset = 10L + tagSize + if (hasFooter) 10L else 0L
            }

            if (audioStartOffset >= fileSize - 4) {
                return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = "ID3 tag covers entire MP3 file")
            }

            // Scan a bounded 16 KB window after the ID3 tag to handle common NUL/junk padding before first MPEG frame.
            val windowSize = minOf(16 * 1024L, fileSize - audioStartOffset).toInt()
            if (windowSize < 4) {
                return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = "Truncated MP3 audio frame header")
            }
            raf.seek(audioStartOffset)
            val scanBuf = ByteArray(windowSize)
            val bytesRead = raf.read(scanBuf)
            if (bytesRead < 4) {
                return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = "Truncated MP3 audio frame header")
            }

            var foundMpegSync = false
            for (i in 0..(bytesRead - 4)) {
                if (isValidMpegFrameHeader(scanBuf, i)) {
                    foundMpegSync = true
                    break
                }
            }
            if (!foundMpegSync) {
                return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = "Invalid MP3 frame sync word")
            }

            return MediaValidationResult(
                container = "MP3",
                mimeType = "audio/mpeg",
                fileSize = fileSize,
                isStructurallyValid = true
            )
        } catch (e: Exception) {
            return MediaValidationResult("MP3", "audio/mpeg", fileSize = fileSize, isStructurallyValid = false, failureReason = e.message)
        }
    }
}
