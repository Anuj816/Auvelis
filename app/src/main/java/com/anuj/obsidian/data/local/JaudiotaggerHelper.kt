package com.anuj.obsidian.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.FlacStreamBufferManager.AudioContainerType
import com.anuj.obsidian.util.AlacAudioDecoder
import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.FlacAudioHeader
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.images.Artwork
import java.io.File
import java.io.FileOutputStream
import java.util.logging.Level
import java.util.logging.Logger

data class DetailedCodecInfo(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
    val composer: String = "",
    val encoder: String = "",
    val comment: String = "",
    val lyrics: String = "",
    val replayGainTrackGain: Float? = null,
    val replayGainAlbumGain: Float? = null,
    val replayGainTrackPeak: Float? = null,
    val replayGainAlbumPeak: Float? = null,
    val r128TrackGain: Float? = null,
    val r128AlbumGain: Float? = null,
    // Detailed Codec & Audio Headers
    val formatName: String = "",          // e.g. "FLAC 24-bit 96kHz"
    val audioEncoding: String = "",       // e.g. "FLAC (Free Lossless Audio Codec)"
    val sampleRateFormatted: String = "", // e.g. "96.0 kHz"
    val bitDepthFormatted: String = "",   // e.g. "24-bit"
    val channelMode: String = "",         // e.g. "Stereo (2 Channels)"
    val bitrateKbps: Int = 0,             // e.g. 2840
    val durationSeconds: Int = 0,
    val isLossless: Boolean = true,
    val bitsPerSample: Int = 0,
    val flacMd5Signature: String = "",
    val vendorString: String = "",
    // Embedded Album Art
    val artworkBitmap: Bitmap? = null,
    val artworkMimeType: String = "",
    val artworkDimensions: String = "",   // e.g. "1200 x 1200"
    val artworkSizeBytes: Long = 0L,
    val rawArtworkBytes: ByteArray? = null
)

object JaudiotaggerHelper {
    private const val TAG = "JaudiotaggerHelper"

    init {
        // Mute noisy jaudiotagger debug logs
        try {
            Logger.getLogger("org.jaudiotagger").level = Level.OFF
        } catch (e: Throwable) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "JaudiotaggerHelper.UnknownFun - attempt")
            }
    }

    private fun hasStoragePermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return androidx.core.content.ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /**
     * Inspects file extensions and container headers to detect Opus audio streams.
     * JAudioTagger does not provide a native Opus reader; these must bypass JAudioTagger.
     */
    fun isOpusFile(file: File?, filePathOrUri: String = ""): Boolean {
        val ext = if (filePathOrUri.isNotBlank()) filePathOrUri.substringAfterLast(".", "") else (file?.extension ?: "")
        if (ext.equals("opus", ignoreCase = true)) return true
        if (file != null && file.exists() && file.length() >= 36) {
            try {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    val header = ByteArray(64)
                    val read = raf.read(header)
                    if (read >= 36) {
                        val str = String(header, 0, read, Charsets.ISO_8859_1)
                        if (str.contains("OpusHead")) return true
                    }
                }
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Failed reading Opus header: ${e.message}")
            }
        }
        return false
    }

    private const val MAX_JAUDIOTAGGER_FILE_BYTES = 200L * 1024L * 1024L // 200 MB safety guard
    private const val MAX_CONTENT_TEMP_COPY_BYTES = 24L * 1024L * 1024L // 24 MB cap for content:// temp cache copies
    private const val MAX_EMBEDDED_ARTWORK_BYTES = 12 * 1024 * 1024     // 12 MB safety guard
    private const val MAX_LYRICS_FILE_BYTES = 512L * 1024L              // 512 KB cap for companion .lrc/.txt
    private val BYPASS_JAUDIOTAGGER_EXTENSIONS = setOf(
        "opus", "ogg", "oga", "webm", "mka", "ac3", "eac3", "dts",
        "amr", "3gp", "mid", "midi", "caf", "spx", "ape", "wv", "mpc", "dsf", "dff"
    )
    private val MMR_DIRECT_TEXT_EXTS = setOf("mp3", "m4a", "aac", "wav", "flac")
    private val ALAC_CANDIDATE_EXTS = setOf("alac", "m4a", "mp4", "caf", "m4b", "mov")

    private fun formatSampleRateKhz(sampleRateHz: Int, defaultKhz: String = "44.1 kHz"): String {
        if (sampleRateHz <= 0) return defaultKhz
        if (sampleRateHz < 1000) return "$sampleRateHz Hz"
        val tenths = kotlin.math.round(sampleRateHz / 100.0).toLong()
        return "${tenths / 10L}.${tenths % 10L} kHz"
    }

    /**
     * Purges orphaned tag extraction temp files left behind by interrupted/killed scans.
     */
    fun cleanupStaleTempFiles(context: Context, maxAgeMs: Long = 30L * 60L * 1000L) {
        try {
            val tempDir = File(context.cacheDir, "obsidian_tag_extract")
            if (!tempDir.exists() || !tempDir.isDirectory) return
            val cutoff = System.currentTimeMillis() - maxAgeMs
            tempDir.listFiles()?.forEach { file ->
                try {
                    if (file.isFile && (maxAgeMs <= 0L || file.lastModified() < cutoff)) {
                        file.delete()
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun copyStreamBounded(input: java.io.InputStream, output: FileOutputStream, maxBytes: Long): Long {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                return -1L
            }
            output.write(buf, 0, read)
        }
        output.flush()
        return total
    }

    private fun safeDecodeBitmapBounded(rawBytes: ByteArray, maxDim: Int = 512): Bitmap? {
        if (rawBytes.isEmpty() || rawBytes.size > MAX_EMBEDDED_ARTWORK_BYTES) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = calculateArtworkSampleSize(bounds.outWidth, bounds.outHeight, maxDim, maxDim)
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inScaled = false
                inSampleSize = sample
            }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        } catch (_: OutOfMemoryError) {
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inScaled = false
                    inSampleSize = 8
                }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
            } catch (_: Exception) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads comprehensive codec information, Vorbis comments / ID3 tags,
     * and embedded artwork from complex FLAC / audio files using JAudioTagger.
     *
     * @param decodeArtworkBitmap Only decode a UI Bitmap when explicitly requested (e.g. TagInspectorDialog).
     *                            Background library extraction MUST keep this false to prevent OOM across large libraries.
     * @param extractArtworkBytes Set to false when caller only needs text/ReplayGain/lyrics metadata.
     */
    fun readDetailedMetadata(
        context: Context,
        filePathOrUri: String,
        decodeArtworkBitmap: Boolean = false,
        extractArtworkBytes: Boolean = true
    ): DetailedCodecInfo {
        var fileToRead: File? = null
        var isTempFile = false

        try {
            if (filePathOrUri.isBlank()) return DetailedCodecInfo()

            // Check permission at point of use for external files
            if (!filePathOrUri.startsWith("content://") && !filePathOrUri.contains(context.packageName)) {
                if (!hasStoragePermission(context)) {
                    Log.w(TAG, "Storage permission is missing or revoked at point of use for reading: $filePathOrUri")
                    return DetailedCodecInfo()
                }
            }

            val resolvedPathOrUri = if (filePathOrUri.startsWith("content://")) {
                val realPath = runCatching {
                    FastAlbumArtHelper.resolveRealFilePathFromPathOrSafUri(filePathOrUri)
                }.getOrNull()
                if (!realPath.isNullOrBlank() && File(realPath).let { it.exists() && it.canRead() }) {
                    realPath
                } else {
                    filePathOrUri
                }
            } else {
                filePathOrUri
            }

            val rawExt = resolvedPathOrUri.substringBefore('?').substringAfterLast(".", "flac").lowercase()

            if (resolvedPathOrUri.startsWith("content://")) {
                val uri = Uri.parse(resolvedPathOrUri)
                val statSize = try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                } catch (_: Exception) {
                    -1L
                }

                // For large content:// files or formats handled natively by MediaMetadataRetriever,
                // read directly through ContentResolver/MMR without copying massive audio files into cacheDir.
                val preferDirectMmr = rawExt in BYPASS_JAUDIOTAGGER_EXTENSIONS ||
                    statSize > MAX_CONTENT_TEMP_COPY_BYTES ||
                    (!decodeArtworkBitmap && !extractArtworkBytes && rawExt in MMR_DIRECT_TEXT_EXTS)

                if (preferDirectMmr) {
                    return readFallbackMetadataViaMmr(
                        context = context,
                        filePathOrUri = resolvedPathOrUri,
                        file = File(""),
                        formatHint = rawExt.uppercase(),
                        decodeArtworkBitmap = decodeArtworkBitmap,
                        extractArtworkBytes = extractArtworkBytes
                    )
                }

                // Bounded temp copy into an isolated subdirectory for small content:// audio files
                val tempDir = File(context.cacheDir, "obsidian_tag_extract").apply { mkdirs() }
                var tempFile: File? = null
                try {
                    val candidateTemp = File(tempDir, "tag_${System.nanoTime()}.tmp")
                    tempFile = candidateTemp
                    val copiedBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(candidateTemp).use { output ->
                            copyStreamBounded(input, output, MAX_CONTENT_TEMP_COPY_BYTES)
                        }
                    } ?: -1L

                    if (copiedBytes > 0L && candidateTemp.exists()) {
                        val containerType = FlacStreamBufferManager.detectAudioContainer(candidateTemp)
                        val actualExt = if (containerType == AudioContainerType.M4A || AlacAudioDecoder.isAlacFile(context, candidateTemp.absolutePath)) {
                            "m4a"
                        } else if (containerType != AudioContainerType.UNKNOWN) {
                            containerType.extension
                        } else {
                            rawExt.ifBlank { "m4a" }
                        }
                        val namedFile = File(tempDir, "tag_${System.nanoTime()}.$actualExt")
                        fileToRead = if (candidateTemp.renameTo(namedFile)) namedFile else candidateTemp
                        isTempFile = true
                    } else {
                        runCatching { candidateTemp.delete() }
                        return readFallbackMetadataViaMmr(
                            context = context,
                            filePathOrUri = filePathOrUri,
                            file = File(""),
                            formatHint = rawExt.uppercase(),
                            decodeArtworkBitmap = decodeArtworkBitmap,
                            extractArtworkBytes = extractArtworkBytes
                        )
                    }
                } catch (e: Throwable) {
                    runCatching { tempFile?.takeIf { it.exists() }?.delete() }
                    Log.w(TAG, "Content URI bounded copy fallback to MMR: ${e.message}")
                    return readFallbackMetadataViaMmr(
                        context = context,
                        filePathOrUri = filePathOrUri,
                        file = File(""),
                        formatHint = rawExt.uppercase(),
                        decodeArtworkBitmap = decodeArtworkBitmap,
                        extractArtworkBytes = extractArtworkBytes
                    )
                }
            } else {
                val cleanPath = if (resolvedPathOrUri.startsWith("file://")) {
                    Uri.parse(resolvedPathOrUri).path ?: resolvedPathOrUri.removePrefix("file://")
                } else {
                    resolvedPathOrUri
                }
                val file = File(cleanPath)
                if (file.exists() && file.isFile && file.length() > 0L) {
                    fileToRead = file
                }
            }

            if (fileToRead == null || !fileToRead.exists() || fileToRead.length() == 0L) {
                return DetailedCodecInfo()
            }

            // 1. Bypass JAudioTagger for unsupported containers or giant files (> 200MB)
            if (rawExt in BYPASS_JAUDIOTAGGER_EXTENSIONS ||
                fileToRead.length() > MAX_JAUDIOTAGGER_FILE_BYTES ||
                isOpusFile(fileToRead, filePathOrUri)
            ) {
                return readFallbackMetadataViaMmr(
                    context = context,
                    filePathOrUri = filePathOrUri,
                    file = fileToRead,
                    containerType = if (rawExt == "opus" || rawExt == "ogg") AudioContainerType.OGG else AudioContainerType.UNKNOWN,
                    formatHint = rawExt.uppercase(),
                    decodeArtworkBitmap = decodeArtworkBitmap,
                    extractArtworkBytes = extractArtworkBytes
                )
            }

            // 2. Corrupted or Misnamed FLAC check: Verify magic bytes
            val detectedContainer = FlacStreamBufferManager.detectAudioContainer(fileToRead)
            if (rawExt == "flac" && detectedContainer != AudioContainerType.FLAC) {
                Log.w(TAG, "File named .flac is actually $detectedContainer container. Bypassing FlacFileReader.")
                if (detectedContainer == AudioContainerType.UNKNOWN) {
                    return readFallbackMetadataViaMmr(
                        context = context,
                        filePathOrUri = filePathOrUri,
                        file = fileToRead,
                        containerType = detectedContainer,
                        formatHint = "Audio",
                        decodeArtworkBitmap = decodeArtworkBitmap,
                        extractArtworkBytes = extractArtworkBytes
                    )
                }
            }

            val effectiveExt = if (rawExt == "flac" && detectedContainer != AudioContainerType.FLAC && detectedContainer != AudioContainerType.UNKNOWN) {
                detectedContainer.extension
            } else {
                rawExt
            }

            if (effectiveExt in BYPASS_JAUDIOTAGGER_EXTENSIONS) {
                return readFallbackMetadataViaMmr(
                    context = context,
                    filePathOrUri = filePathOrUri,
                    file = fileToRead,
                    containerType = detectedContainer,
                    formatHint = effectiveExt.uppercase(),
                    decodeArtworkBitmap = decodeArtworkBitmap,
                    extractArtworkBytes = extractArtworkBytes
                )
            }

            // 3. JAudioTagger read safely wrapped in dedicated Throwable try-catch
            var audioFile: AudioFile? = null
            try {
                audioFile = try {
                    org.jaudiotagger.audio.AudioFileIO.readAs(fileToRead, effectiveExt)
                } catch (_: Exception) {
                    org.jaudiotagger.audio.AudioFileIO.read(fileToRead)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "JAudioTagger read warning for $effectiveExt ($filePathOrUri): ${e.message}; falling back to MediaMetadataRetriever")
                return readFallbackMetadataViaMmr(
                    context = context,
                    filePathOrUri = filePathOrUri,
                    file = fileToRead,
                    containerType = detectedContainer,
                    formatHint = effectiveExt.uppercase(),
                    decodeArtworkBitmap = decodeArtworkBitmap,
                    extractArtworkBytes = extractArtworkBytes
                )
            }

            if (audioFile == null) {
                return readFallbackMetadataViaMmr(
                    context = context,
                    filePathOrUri = filePathOrUri,
                    file = fileToRead,
                    containerType = detectedContainer,
                    formatHint = effectiveExt.uppercase(),
                    decodeArtworkBitmap = decodeArtworkBitmap,
                    extractArtworkBytes = extractArtworkBytes
                )
            }

            val header = try { audioFile.audioHeader } catch (_: Exception) { null }
            val tag: Tag? = try { audioFile.tag } catch (_: Exception) { null }

            fun safeField(key: FieldKey): String = try { tag?.getFirst(key)?.trim().orEmpty() } catch (_: Exception) { "" }
            fun safeRawField(id: String): String? = try { tag?.getFirst(id)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }

            // Tag values
            val title = safeField(FieldKey.TITLE)
            val artist = safeField(FieldKey.ARTIST)
            val album = safeField(FieldKey.ALBUM)
            val genre = safeField(FieldKey.GENRE)
            val year = safeField(FieldKey.YEAR)
            val trackNumber = safeField(FieldKey.TRACK)
            val composer = safeField(FieldKey.COMPOSER)
            val encoder = safeField(FieldKey.ENCODER)
            val comment = safeField(FieldKey.COMMENT)
            var lyrics = safeField(FieldKey.LYRICS).ifBlank { null }
                ?: safeRawField("UNSYNCEDLYRICS")
                ?: safeRawField("LYRICS")
                ?: safeRawField("USLT")
                ?: safeRawField("SYLT")
                ?: safeRawField("UNSYNCED LYRICS")
                ?: safeRawField("LYRICS_SYNCHRONIZED")

            // Check if comment field contains timestamped lyrics
            if (lyrics.isNullOrBlank() && comment.isNotBlank() && (comment.contains("[00:") || comment.contains("[01:"))) {
                lyrics = comment
            }

            // Check companion .lrc file in the same directory if available (size-capped to prevent OOM)
            if (lyrics.isNullOrBlank()) {
                val localFile = if (filePathOrUri.startsWith("/")) File(filePathOrUri)
                else if (filePathOrUri.startsWith("file://")) File(Uri.parse(filePathOrUri).path ?: "")
                else null
                if (localFile != null && localFile.exists()) {
                    val dir = localFile.parentFile
                    if (dir != null && dir.exists()) {
                        val baseName = localFile.nameWithoutExtension
                        val lrc1 = File(dir, "$baseName.lrc")
                        val lrc2 = File(dir, "${localFile.name}.lrc")
                        val txt = File(dir, "$baseName.txt")
                        if (lrc1.exists() && lrc1.length() in 6..MAX_LYRICS_FILE_BYTES) {
                            lyrics = try { lrc1.readText(Charsets.UTF_8).trim() } catch (_: Exception) { null }
                        } else if (lrc2.exists() && lrc2.length() in 6..MAX_LYRICS_FILE_BYTES) {
                            lyrics = try { lrc2.readText(Charsets.UTF_8).trim() } catch (_: Exception) { null }
                        } else if (txt.exists() && txt.length() in 6..MAX_LYRICS_FILE_BYTES) {
                            val txtContent = try { txt.readText(Charsets.UTF_8).trim() } catch (_: Exception) { null }
                            if (txtContent != null && (txtContent.contains("[0") || txtContent.lines().size > 3)) {
                                lyrics = txtContent
                            }
                        }
                    }
                }
            }

            val finalLyrics = lyrics ?: ""

            val trackGainStr = safeRawField("REPLAYGAIN_TRACK_GAIN")
                ?: safeRawField("replaygain_track_gain")
                ?: safeRawField("RG_TRACK_GAIN")
            val albumGainStr = safeRawField("REPLAYGAIN_ALBUM_GAIN")
                ?: safeRawField("replaygain_album_gain")
                ?: safeRawField("RG_ALBUM_GAIN")

            val trackPeakStr = safeRawField("REPLAYGAIN_TRACK_PEAK")
                ?: safeRawField("replaygain_track_peak")
                ?: safeRawField("RG_TRACK_PEAK")
            val albumPeakStr = safeRawField("REPLAYGAIN_ALBUM_PEAK")
                ?: safeRawField("replaygain_album_peak")
                ?: safeRawField("RG_ALBUM_PEAK")

            val r128TrackGainStr = safeRawField("R128_TRACK_GAIN")
                ?: safeRawField("r128_track_gain")
            val r128AlbumGainStr = safeRawField("R128_ALBUM_GAIN")
                ?: safeRawField("r128_album_gain")

            val trackGainDb = trackGainStr?.replace("dB", "", ignoreCase = true)?.trim()?.toFloatOrNull()
            val albumGainDb = albumGainStr?.replace("dB", "", ignoreCase = true)?.trim()?.toFloatOrNull()
            val trackPeakVal = trackPeakStr?.trim()?.toFloatOrNull()
            val albumPeakVal = albumPeakStr?.trim()?.toFloatOrNull()
            val r128TrackGainDb = r128TrackGainStr?.replace("LU", "", ignoreCase = true)?.replace("dB", "", ignoreCase = true)?.trim()?.toFloatOrNull()
            val r128AlbumGainDb = r128AlbumGainStr?.replace("LU", "", ignoreCase = true)?.replace("dB", "", ignoreCase = true)?.trim()?.toFloatOrNull()

            val rawFormat = try { header?.format ?: "" } catch (_: Exception) { "" }
            val rawEncoding = try { header?.encodingType ?: "" } catch (_: Exception) { "" }
            val ext = effectiveExt.lowercase()

            // Only probe for ALAC when the container/extension can actually hold ALAC (never on MP3/FLAC/WAV)
            val mayBeAlacContainer = ext in ALAC_CANDIDATE_EXTS
            val inspectedAlacInfo = if (mayBeAlacContainer) {
                (AlacAudioDecoder.inspectAlacFile(context, fileToRead.absolutePath) as? com.anuj.obsidian.util.AlacInspectResult.Alac)?.info
            } else null
            val isAlac = inspectedAlacInfo != null ||
                rawFormat.contains("ALAC", ignoreCase = true) ||
                rawFormat.contains("Apple Lossless", ignoreCase = true) ||
                rawEncoding.contains("ALAC", ignoreCase = true) ||
                rawEncoding.contains("Apple Lossless", ignoreCase = true)

            // Audio Header & Codec info
            val formatName = when {
                isAlac -> "ALAC"
                rawFormat.contains("FLAC", ignoreCase = true) -> "FLAC"
                rawFormat.contains("WAV", ignoreCase = true) -> "WAV"
                rawFormat.contains("MP3", ignoreCase = true) -> "MP3"
                rawFormat.contains("AAC", ignoreCase = true) -> "AAC"
                rawFormat.contains("OPUS", ignoreCase = true) -> "OPUS"
                rawFormat.contains("OGG", ignoreCase = true) -> "OGG"
                rawFormat.isNotBlank() -> rawFormat
                else -> ext.uppercase()
            }
            val encodingType = if (isAlac) "Apple Lossless (ALAC)" else rawEncoding.ifBlank { formatName }
            val sampleRateHz = inspectedAlacInfo?.config?.sampleRate
                ?: try { header?.sampleRateAsNumber ?: 44100 } catch (_: Exception) { 44100 }
            val sampleRateFormatted = formatSampleRateKhz(sampleRateHz)

            var bitsPerSample = inspectedAlacInfo?.config?.bitDepth
                ?: try { header?.bitsPerSample ?: 16 } catch (_: Exception) { 16 }
            var md5Sig = ""
            val vendorStr = ""

            if (header is FlacAudioHeader) {
                bitsPerSample = try { header.bitsPerSample } catch (_: Exception) { 16 }
                md5Sig = try { header.md5 ?: "" } catch (_: Exception) { "" }
            } else if (bitsPerSample <= 0) {
                bitsPerSample = 16
            }

            val isLossless = (formatName == "FLAC" || formatName == "ALAC" || formatName == "WAV" || isAlac)
            val bitDepthFormatted = if (isLossless) (if (bitsPerSample > 0) "$bitsPerSample-bit" else "16-bit") else ""
            val channelMode = inspectedAlacInfo?.config?.numChannels?.let { chCount ->
                when (chCount) {
                    1 -> "1.0 Mono"
                    2 -> "2.0 Stereo"
                    6 -> "5.1 Surround"
                    8 -> "7.1 Surround"
                    else -> "$chCount Channels"
                }
            } ?: try {
                val ch = header?.channels
                if (ch == "1") "1.0 Mono" else if (ch == "2") "2.0 Stereo" else if (!ch.isNullOrBlank()) "$ch Channels" else "2.0 Stereo"
            } catch (_: Exception) {
                "2.0 Stereo"
            }

            val fileLength = try { fileToRead.length() } catch (_: Exception) { 0L }
            val rawBitrate = try { header?.bitRateAsNumber?.toInt() ?: 0 } catch (_: Exception) { 0 }
            val durationSec = try { header?.trackLength ?: 0 } catch (_: Exception) { 0 }

            val bitrateKbps = if (durationSec > 0 && fileLength > 0) {
                ((fileLength * 8L) / durationSec / 1000L).toInt()
            } else if (rawBitrate in 32..9999) {
                rawBitrate
            } else {
                if (isAlac) 850 else 320
            }

            // Embedded Artwork Extraction (guarded against OOM; skips Bitmap decode during bulk library scans)
            var artworkBitmap: Bitmap? = null
            var artworkMime = ""
            var artworkDims = ""
            var artworkBytes: ByteArray? = null
            var artworkSize = 0L

            if (extractArtworkBytes || decodeArtworkBitmap) {
                try {
                    val artworkList: List<Artwork>? = try { tag?.artworkList } catch (_: Exception) { null }
                    val artwork: Artwork? = if (!artworkList.isNullOrEmpty()) artworkList[0] else try { tag?.firstArtwork } catch (_: Exception) { null }
                    if (artwork != null) {
                        val rawBytes: ByteArray? = try { artwork.binaryData } catch (_: Exception) { null }
                        if (rawBytes != null && rawBytes.isNotEmpty() && rawBytes.size <= MAX_EMBEDDED_ARTWORK_BYTES) {
                            if (extractArtworkBytes) {
                                artworkBytes = rawBytes
                            }
                            artworkSize = rawBytes.size.toLong()
                            artworkMime = try { artwork.mimeType ?: "image/jpeg" } catch (_: Exception) { "image/jpeg" }

                            if (decodeArtworkBitmap) {
                                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, options)
                                artworkDims = "${options.outWidth} × ${options.outHeight}"
                                artworkBitmap = safeDecodeBitmapBounded(rawBytes, maxDim = 512)
                            }
                        }
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Artwork extraction notice: ${e.message}")
                }
            }

            return DetailedCodecInfo(
                title = AudioMetadataExtractor.sanitizeExtractedText(title),
                artist = AudioMetadataExtractor.sanitizeExtractedText(artist),
                album = AudioMetadataExtractor.sanitizeExtractedText(album),
                genre = AudioMetadataExtractor.sanitizeExtractedText(genre, 128),
                year = AudioMetadataExtractor.sanitizeExtractedText(year, 32),
                trackNumber = AudioMetadataExtractor.sanitizeExtractedText(trackNumber, 32),
                composer = AudioMetadataExtractor.sanitizeExtractedText(composer),
                encoder = AudioMetadataExtractor.sanitizeExtractedText(encoder, 256),
                comment = AudioMetadataExtractor.sanitizeExtractedText(comment, 2048),
                lyrics = AudioMetadataExtractor.sanitizeExtractedText(finalLyrics, AudioMetadataExtractor.MAX_LYRICS_CHARS),
                replayGainTrackGain = trackGainDb,
                replayGainAlbumGain = albumGainDb,
                replayGainTrackPeak = trackPeakVal,
                replayGainAlbumPeak = albumPeakVal,
                r128TrackGain = r128TrackGainDb,
                r128AlbumGain = r128AlbumGainDb,
                formatName = AudioMetadataExtractor.sanitizeExtractedText(formatName, 64),
                audioEncoding = AudioMetadataExtractor.sanitizeExtractedText(encodingType, 128),
                sampleRateFormatted = AudioMetadataExtractor.sanitizeExtractedText(sampleRateFormatted, 64),
                bitDepthFormatted = AudioMetadataExtractor.sanitizeExtractedText(bitDepthFormatted, 64),
                channelMode = AudioMetadataExtractor.sanitizeExtractedText(channelMode, 64),
                bitrateKbps = if (bitrateKbps > 0) bitrateKbps else 1411,
                durationSeconds = durationSec.coerceAtLeast(0),
                isLossless = isLossless,
                bitsPerSample = bitsPerSample,
                flacMd5Signature = md5Sig,
                vendorString = vendorStr,
                artworkBitmap = artworkBitmap,
                artworkMimeType = artworkMime,
                artworkDimensions = artworkDims,
                artworkSizeBytes = artworkSize,
                rawArtworkBytes = artworkBytes
            )

        } catch (e: Throwable) {
            Log.w(TAG, "Jaudiotagger metadata read notice: ${e.message}")
            if (fileToRead != null && fileToRead.exists()) {
                try {
                    return readFallbackMetadataViaMmr(
                        context = context,
                        filePathOrUri = filePathOrUri,
                        file = fileToRead,
                        decodeArtworkBitmap = decodeArtworkBitmap,
                        extractArtworkBytes = extractArtworkBytes
                    )
                } catch (fallbackEx: Throwable) {
                    com.anuj.obsidian.ObsidianCrashLogger.logException(fallbackEx, "readFallbackMetadataViaMmr failed")
                }
            }
            return DetailedCodecInfo()
        } finally {
            if (isTempFile && fileToRead != null && fileToRead.exists()) {
                try {
                    fileToRead.delete()
                } catch (e: Throwable) {
                    com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Failed to delete temp file: ${e.message}")
                }
            }
        }
    }

    /**
     * Fallback metadata reader using Android's native MediaMetadataRetriever.
     * Used for Opus, corrupted/misnamed FLACs, large content:// URIs, and containers that fail JAudioTagger parsing.
     */
    fun readFallbackMetadataViaMmr(
        context: Context,
        filePathOrUri: String,
        file: File,
        containerType: AudioContainerType = AudioContainerType.UNKNOWN,
        formatHint: String = "",
        decodeArtworkBitmap: Boolean = false,
        extractArtworkBytes: Boolean = true
    ): DetailedCodecInfo {
        var mmr: MediaMetadataRetriever? = null
        try {
            mmr = MediaMetadataRetriever()
            if (filePathOrUri.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(filePathOrUri))
            } else if (file.exists() && file.length() > 0L) {
                var opened = false
                try {
                    java.io.FileInputStream(file).use { fis ->
                        mmr.setDataSource(fis.fd)
                        opened = true
                    }
                } catch (_: Exception) {
                }
                if (!opened) {
                    mmr.setDataSource(file.absolutePath)
                }
            } else {
                return DetailedCodecInfo()
            }

            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
            val album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: ""
            val genre = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE) ?: ""
            val year = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR) ?: ""
            val trackNumber = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER) ?: ""
            val composer = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER) ?: ""
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val durationSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
            val bitrateRaw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val bitrateKbps = if (bitrateRaw > 0) bitrateRaw / 1000 else 320
            val mimeType = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: ""

            val formatName = when {
                formatHint.isNotBlank() -> formatHint
                mimeType.contains("opus", ignoreCase = true) -> "OPUS"
                mimeType.contains("flac", ignoreCase = true) -> "FLAC"
                mimeType.contains("mp4", ignoreCase = true) || mimeType.contains("m4a", ignoreCase = true) -> "AAC"
                mimeType.contains("mpeg", ignoreCase = true) -> "MP3"
                mimeType.contains("ogg", ignoreCase = true) -> "OGG"
                else -> containerType.extension.uppercase()
            }

            var artworkBitmap: Bitmap? = null
            var artworkMime = "image/jpeg"
            var artworkDims = ""
            var artworkBytes: ByteArray? = null
            var artworkSize = 0L

            if (extractArtworkBytes || decodeArtworkBitmap) {
                try {
                    val pic = mmr.embeddedPicture
                    if (pic != null && pic.isNotEmpty() && pic.size <= MAX_EMBEDDED_ARTWORK_BYTES) {
                        if (extractArtworkBytes) {
                            artworkBytes = pic
                        }
                        artworkSize = pic.size.toLong()
                        if (decodeArtworkBitmap) {
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(pic, 0, pic.size, options)
                            artworkDims = "${options.outWidth} × ${options.outHeight}"
                            if (options.outMimeType != null) artworkMime = options.outMimeType
                            artworkBitmap = safeDecodeBitmapBounded(pic, maxDim = 512)
                        }
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Fallback artwork extraction notice: ${e.message}")
                }
            }

            val sampleRateRaw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 0
            } else {
                0
            }
            val sampleRateFormatted = if (sampleRateRaw > 0) {
                formatSampleRateKhz(sampleRateRaw)
            } else if (formatName == "OPUS" || formatName == "OGG") {
                "48.0 kHz"
            } else {
                "44.1 kHz"
            }

            val isLossless = (formatName == "FLAC" || formatName == "ALAC" || formatName == "WAV")
            val bitDepthFormatted = if (isLossless) "16-bit" else ""

            var fallbackLyrics = ""
            try {
                val localFile = if (filePathOrUri.startsWith("/")) File(filePathOrUri)
                else if (filePathOrUri.startsWith("file://")) File(Uri.parse(filePathOrUri).path ?: "")
                else null
                if (localFile != null && localFile.exists()) {
                    val dir = localFile.parentFile
                    if (dir != null && dir.exists()) {
                        val baseName = localFile.nameWithoutExtension
                        val lrc1 = File(dir, "$baseName.lrc")
                        val lrc2 = File(dir, "${localFile.name}.lrc")
                        if (lrc1.exists() && lrc1.length() in 6..MAX_LYRICS_FILE_BYTES) {
                            fallbackLyrics = lrc1.readText(Charsets.UTF_8).trim()
                        } else if (lrc2.exists() && lrc2.length() in 6..MAX_LYRICS_FILE_BYTES) {
                            fallbackLyrics = lrc2.readText(Charsets.UTF_8).trim()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Companion .lrc fallback read failed for $filePathOrUri: ${e.message}")
            }

            return DetailedCodecInfo(
                title = AudioMetadataExtractor.sanitizeExtractedText(title),
                artist = AudioMetadataExtractor.sanitizeExtractedText(artist),
                album = AudioMetadataExtractor.sanitizeExtractedText(album),
                genre = AudioMetadataExtractor.sanitizeExtractedText(genre, 128),
                year = AudioMetadataExtractor.sanitizeExtractedText(year, 32),
                trackNumber = AudioMetadataExtractor.sanitizeExtractedText(trackNumber, 32),
                composer = AudioMetadataExtractor.sanitizeExtractedText(composer),
                lyrics = AudioMetadataExtractor.sanitizeExtractedText(fallbackLyrics, AudioMetadataExtractor.MAX_LYRICS_CHARS),
                formatName = AudioMetadataExtractor.sanitizeExtractedText(formatName, 64),
                audioEncoding = if (formatName == "OPUS") "Opus Audio Codec" else AudioMetadataExtractor.sanitizeExtractedText(formatName, 64),
                sampleRateFormatted = AudioMetadataExtractor.sanitizeExtractedText(sampleRateFormatted, 64),
                bitDepthFormatted = AudioMetadataExtractor.sanitizeExtractedText(bitDepthFormatted, 64),
                channelMode = "2.0 Stereo",
                bitrateKbps = bitrateKbps.coerceAtLeast(0),
                durationSeconds = durationSec.coerceAtLeast(0),
                isLossless = isLossless,
                artworkBitmap = artworkBitmap,
                artworkMimeType = artworkMime,
                artworkDimensions = artworkDims,
                artworkSizeBytes = artworkSize,
                rawArtworkBytes = artworkBytes
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Fallback MMR metadata extraction notice: ${e.message}")
            return DetailedCodecInfo()
        } finally {
            try {
                mmr?.release()
            } catch (e: Throwable) {
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Failed to release MMR: ${e.message}")
            }
        }
    }

    private fun calculateArtworkSampleSize(rawWidth: Int, rawHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (rawHeight > reqHeight || rawWidth > reqWidth) {
            val halfHeight = rawHeight / 2
            val halfWidth = rawWidth / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }
}
