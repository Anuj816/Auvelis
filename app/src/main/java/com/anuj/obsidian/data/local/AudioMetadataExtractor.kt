package com.anuj.obsidian.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.util.AlacAudioDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class ExtractedAudioInfo(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val durationSeconds: Int,
    val bitDepth: String,
    val sampleRate: String,
    val bitrateKbps: Int,
    val albumArtPath: String,
    val lyrics: String,
    val trackNumber: Int,
    val year: String,
    val format: String = ""
)

object AudioMetadataExtractor {
    private const val TAG = "AudioMetadataExtractor"

    private val SANITIZE_TAG_REGEX = Regex("\\[.*?\\]|\\(.*?\\)|_[a-zA-Z0-9]+$")

    private fun sanitizeTag(input: String): String {
        // Strip typical junk like [1080p] or _id123
        return input.replace(SANITIZE_TAG_REGEX, "").trim()
    }

    val ALL_SUPPORTED_EXTENSIONS = setOf(
        "flac", "wav", "mp3", "m4a", "aac", "ogg", "opus",
        "wma", "aiff", "aif", "aifc", "alac", "dsf", "dff", "ape",
        "wv", "mpc", "mka", "mid", "midi", "ac3", "eac3",
        "dts", "m4b", "m4p", "oga", "spx", "caf", "3gp",
        "amr", "webm"
    )

    private val MIME_TO_EXTENSION = mapOf(
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/aacp" to "aac",
        "audio/ogg" to "ogg",
        "application/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/vnd.wave" to "wav",
        "audio/aiff" to "aiff",
        "audio/x-aiff" to "aiff",
        "audio/webm" to "webm",
        "audio/x-matroska" to "mka",
        "audio/x-ms-wma" to "wma",
        "audio/alac" to "alac",
        "audio/x-caf" to "caf",
        "audio/dsf" to "dsf",
        "audio/x-dsf" to "dsf",
        "audio/ac3" to "ac3",
        "audio/eac3" to "eac3",
        "audio/3gpp" to "3gp",
        "audio/amr" to "amr"
    )

    fun isSupportedAudio(nameOrExt: String): Boolean {
        val ext = nameOrExt.substringAfterLast(".", nameOrExt).lowercase()
        return ext in ALL_SUPPORTED_EXTENSIONS
    }

    fun inferExtensionFromAudioMime(mimeType: String?): String? {
        val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        if (normalized.isEmpty()) return null
        MIME_TO_EXTENSION[normalized]?.let { return it }
        if (!normalized.startsWith("audio/")) return null
        val subtype = normalized.substringAfter("audio/").removePrefix("x-")
        return subtype.takeIf { it in ALL_SUPPORTED_EXTENSIONS }
    }

    fun isSupportedAudioMime(mimeType: String?): Boolean {
        return inferExtensionFromAudioMime(mimeType) != null
    }

    private const val MAX_ARTWORK_DIM = 1440
    private const val MAX_RAW_ARTWORK_PASSTHROUGH_BYTES = 3 * 1024 * 1024
    private const val MAX_EMBEDDED_ARTWORK_BYTES = 12 * 1024 * 1024
    private const val MAX_COMPANION_LYRICS_BYTES = 512L * 1024L
    private const val MAX_FLAC_VORBIS_BLOCK_BYTES = 4 * 1024 * 1024
    private const val MAX_FLAC_VORBIS_COMMENTS = 2048
    private const val MAX_FLAC_SINGLE_COMMENT_BYTES = 128 * 1024
    private const val MAX_FLAC_METADATA_BLOCKS = 128
    const val MAX_TAG_FIELD_CHARS = 512
    const val MAX_LYRICS_CHARS = 48_000

    private val BIT_DEPTH_CHECK_EXTS = setOf("flac", "wav", "alac", "m4a", "aiff", "aif")
    private val ALAC_CANDIDATE_EXTS = setOf("alac", "m4a", "mp4", "caf", "m4b", "mov", "")
    private val DSD_EXTS = setOf("dsf", "dff")
    private val PCM_LOSSLESS_EXTS = setOf("wav", "aiff", "aif")
    private val HIGH_BITRATE_LOSSY_EXTS = setOf("m4a", "aac", "mp3")
    private val OGG_OPUS_EXTS = setOf("ogg", "opus")

    private fun formatSampleRateKhz(sampleRateHz: Int): String {
        if (sampleRateHz <= 0) return "44.1 kHz"
        if (sampleRateHz < 1000) return "$sampleRateHz Hz"
        val tenths = kotlin.math.round(sampleRateHz / 100.0).toLong()
        return "${tenths / 10L}.${tenths % 10L} kHz"
    }

    /**
     * Strips NUL characters and clamps extracted text length so malformed ID3/Vorbis tags
     * or giant lyrics blobs can never overflow SQLite's 2 MB CursorWindow limit.
     */
    fun sanitizeExtractedText(value: String?, maxChars: Int = MAX_TAG_FIELD_CHARS): String {
        if (value.isNullOrEmpty() || maxChars <= 0) return ""
        val cleaned = if (value.indexOf('\u0000') >= 0) {
            value.replace("\u0000", "").trim()
        } else {
            value.trim()
        }
        return if (cleaned.length > maxChars) cleaned.substring(0, maxChars).trimEnd() else cleaned
    }

    /**
     * Saves raw embedded picture bytes safely with atomic temp-file rename and OOM-safe downscaling.
     */
    fun saveOptimizedAlbumArt(rawPic: ByteArray, targetFile: File) {
        if (rawPic.isEmpty() || rawPic.size > MAX_EMBEDDED_ARTWORK_BYTES) return
        val parent = targetFile.parentFile ?: targetFile.absoluteFile.parentFile ?: return
        if (!parent.exists()) {
            runCatching { parent.mkdirs() }
        }
        val tmpFile = File(parent, "${targetFile.name}.${System.nanoTime()}.tmp")
        try {
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(rawPic, 0, rawPic.size, boundsOptions)
            val origW = boundsOptions.outWidth
            val origH = boundsOptions.outHeight

            // Fast zero-decode passthrough for clean standard artwork <= 1024px and <= 2 MB
            if (origW in 1..MAX_ARTWORK_DIM && origH in 1..MAX_ARTWORK_DIM && rawPic.size <= MAX_RAW_ARTWORK_PASSTHROUGH_BYTES) {
                FileOutputStream(tmpFile).use { out ->
                    out.write(rawPic)
                    out.flush()
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                return
            }

            if (origW <= 0 || origH <= 0) {
                // Invalid/corrupted image header — skip writing junk to cache
                return
            }

            // Downscale oversized embedded art safely to <= 1024px using RGB_565 (half RAM)
            var sampleSize = 1
            if (origW > MAX_ARTWORK_DIM || origH > MAX_ARTWORK_DIM) {
                val halfW = origW / 2
                val halfH = origH / 2
                while ((halfW / sampleSize) >= MAX_ARTWORK_DIM || (halfH / sampleSize) >= MAX_ARTWORK_DIM) {
                    sampleSize *= 2
                }
            }

            val decoded = try {
                BitmapFactory.decodeByteArray(
                    rawPic,
                    0,
                    rawPic.size,
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inScaled = false
                    }
                )
            } catch (_: OutOfMemoryError) {
                runCatching {
                    BitmapFactory.decodeByteArray(
                        rawPic,
                        0,
                        rawPic.size,
                        BitmapFactory.Options().apply {
                            inSampleSize = (sampleSize * 2).coerceAtLeast(4)
                            inPreferredConfig = Bitmap.Config.RGB_565
                            inScaled = false
                        }
                    )
                }.getOrNull()
            }

            if (decoded != null) {
                try {
                    java.io.BufferedOutputStream(FileOutputStream(tmpFile), 32 * 1024).use { out ->
                        decoded.compress(Bitmap.CompressFormat.JPEG, 92, out)
                        out.flush()
                    }
                } finally {
                    if (!decoded.isRecycled) decoded.recycle()
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
            } else if (rawPic.size <= 4 * 1024 * 1024) {
                FileOutputStream(tmpFile).use { it.write(rawPic); it.flush() }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
            }
        } catch (e: Throwable) {
            ObsidianCrashLogger.logWarning(TAG, "saveOptimizedAlbumArt skipped due to error: ${e.message}")
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    /**
     * Extracts full audio metadata and embedded lyrics from FLAC, MP3, M4A, WAV, etc.
     */
    fun extract(
        context: Context,
        uri: Uri,
        fallbackName: String = "",
        docFile: DocumentFile? = null,
        localFilePath: String? = null
    ): ExtractedAudioInfo {
        var title = fallbackName.substringBeforeLast(".").ifBlank { "Unknown Track" }
        var artist = "Unknown Artist"
        var album = "Unknown Album"
        var genre = "Audio"
        var durationSeconds = 0
        var bitDepth = ""
        var sampleRate = ""
        var bitrateKbps = 0
        var albumArtPath = ""
        var embeddedLyrics = ""
        var trackNumber = 1
        var year = "2024"

        val ext = fallbackName.substringAfterLast(".", "").lowercase()

        // Smart name fallback: Check for "Artist - Title" or "01 - Artist - Title" pattern
        val rawBaseName = fallbackName.substringBeforeLast(".")
        if (rawBaseName.contains(" - ")) {
            val parts = rawBaseName.split(" - ")
            if (parts.size >= 3 && parts[0].trim().toIntOrNull() != null) {
                // "01 - Artist - Title"
                trackNumber = parts[0].trim().toIntOrNull() ?: 1
                artist = parts[1].trim()
                title = parts.drop(2).joinToString(" - ").trim()
            } else if (parts.size == 2) {
                // "Artist - Title"
                artist = parts[0].trim()
                title = parts[1].trim()
            }
        }

        val localFile = localFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
        val uriString by lazy(LazyThreadSafetyMode.NONE) { uri.toString() }
        val artHash by lazy(LazyThreadSafetyMode.NONE) { (localFilePath ?: uriString).hashCode() }

        // 1. JAudioTagger extraction for FLAC Vorbis / ID3 tags & Artwork (never decode UI Bitmap here)
        try {
            val targetPathOrUri = localFile?.path ?: uriString
            val jAudioInfo = JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = targetPathOrUri,
                decodeArtworkBitmap = false,
                extractArtworkBytes = true
            )
            if (jAudioInfo.title.isNotBlank()) title = sanitizeTag(jAudioInfo.title)
            if (jAudioInfo.artist.isNotBlank()) artist = sanitizeTag(jAudioInfo.artist)
            if (jAudioInfo.album.isNotBlank()) album = sanitizeTag(jAudioInfo.album)
            if (jAudioInfo.genre.isNotBlank()) genre = jAudioInfo.genre
            if (jAudioInfo.year.isNotBlank()) year = jAudioInfo.year
            if (jAudioInfo.trackNumber.isNotBlank()) trackNumber = jAudioInfo.trackNumber.toIntOrNull() ?: trackNumber
            if (jAudioInfo.sampleRateFormatted.isNotBlank()) sampleRate = jAudioInfo.sampleRateFormatted
            if (jAudioInfo.bitDepthFormatted.isNotBlank()) bitDepth = jAudioInfo.bitDepthFormatted
            if (jAudioInfo.bitrateKbps > 0) bitrateKbps = jAudioInfo.bitrateKbps
            if (jAudioInfo.durationSeconds > 0) durationSeconds = jAudioInfo.durationSeconds
            if (jAudioInfo.lyrics.isNotBlank()) embeddedLyrics = jAudioInfo.lyrics

            val rawArt = jAudioInfo.rawArtworkBytes
            if (rawArt != null && rawArt.isNotEmpty() && rawArt.size <= MAX_EMBEDDED_ARTWORK_BYTES) {
                val artDir = File(context.cacheDir, "DirectArtCache")
                if (!artDir.exists()) artDir.mkdirs()
                val thumb = File(artDir, "art_${artHash}.jpg")
                if (!thumb.exists() || thumb.length() <= 64L) {
                    saveOptimizedAlbumArt(rawArt, thumb)
                }
                if (thumb.exists() && thumb.length() > 64L) {
                    albumArtPath = thumb.absolutePath
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Jaudiotagger extraction notice: ${e.message}")
        }

        // 2. Android MediaMetadataRetriever (only when essential fields or artwork are still missing)
        val needsMmrFallback = title == "Unknown Track" ||
            title == rawBaseName ||
            artist == "Unknown Artist" ||
            album == "Unknown Album" ||
            durationSeconds <= 0 ||
            albumArtPath.isBlank()
        if (needsMmrFallback) {
            var mmr: MediaMetadataRetriever? = null
            try {
                mmr = MediaMetadataRetriever()
                if (localFile != null) {
                    var opened = false
                    try {
                        java.io.FileInputStream(localFile).use { fis ->
                            mmr.setDataSource(fis.fd)
                            opened = true
                        }
                    } catch (_: Throwable) {
                    }
                    if (!opened) {
                        mmr.setDataSource(localFile.path)
                    }
                } else if (uri.scheme == "content" || uri.scheme == "file") {
                    mmr.setDataSource(context, uri)
                }
                val mmrTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                if (!mmrTitle.isNullOrBlank() && (title == "Unknown Track" || title == rawBaseName)) {
                    title = sanitizeTag(mmrTitle)
                }
                val mmrArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                if (!mmrArtist.isNullOrBlank() && (artist == "Unknown Artist" || artist.isBlank())) {
                    artist = sanitizeTag(mmrArtist)
                }
                val mmrAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                if (!mmrAlbum.isNullOrBlank() && (album == "Unknown Album" || album.isBlank())) {
                    album = sanitizeTag(mmrAlbum)
                }
                val mmrGenre = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
                if (!mmrGenre.isNullOrBlank() && (genre == "Audio" || genre.isBlank())) {
                    genre = mmrGenre
                }
                val mmrYear = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                if (!mmrYear.isNullOrBlank() && (year == "2024" || year.isBlank())) {
                    year = mmrYear
                }
                val mmrTrackNum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                if (!mmrTrackNum.isNullOrBlank()) {
                    mmrTrackNum.toIntOrNull()?.let { trackNumber = it }
                }
                val mmrDuration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                if (mmrDuration != null && mmrDuration > 0) {
                    val extractedSec = (mmrDuration / 1000).toInt()
                    if (extractedSec > 0 && durationSeconds <= 0) {
                        durationSeconds = extractedSec
                    }
                }
                val mmrBitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                if (mmrBitrate != null && mmrBitrate > 0 && (bitrateKbps <= 0 || bitrateKbps == 1411)) {
                    bitrateKbps = mmrBitrate / 1000
                }
                if (albumArtPath.isBlank()) {
                    val pic = try { mmr.embeddedPicture } catch (_: Throwable) { null }
                    if (pic != null && pic.isNotEmpty() && pic.size <= MAX_EMBEDDED_ARTWORK_BYTES) {
                        val artDir = File(context.cacheDir, "DirectArtCache")
                        if (!artDir.exists()) artDir.mkdirs()
                        val thumb = File(artDir, "art_${artHash}.jpg")
                        if (!thumb.exists() || thumb.length() <= 64L) {
                            saveOptimizedAlbumArt(pic, thumb)
                        }
                        if (thumb.exists() && thumb.length() > 64L) {
                            albumArtPath = thumb.absolutePath
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "MediaMetadataRetriever fallback note: ${e.message}")
            } finally {
                try {
                    mmr?.release()
                } catch (e: Throwable) {
                    ObsidianCrashLogger.logWarning(TAG, "Failed to release MMR: ${e.message}")
                }
            }
        }

        // 3. MediaStore system correlation query for missing metadata fields or system album artwork
        if (artist == "Unknown Artist" || album == "Unknown Album" || durationSeconds <= 0 || albumArtPath.isBlank()) {
            try {
                val projection = arrayOf(
                    android.provider.MediaStore.Audio.Media.TITLE,
                    android.provider.MediaStore.Audio.Media.ARTIST,
                    android.provider.MediaStore.Audio.Media.ALBUM,
                    android.provider.MediaStore.Audio.Media.DURATION,
                    android.provider.MediaStore.Audio.Media.YEAR,
                    android.provider.MediaStore.Audio.Media.ALBUM_ID
                )
                val searchPath = localFilePath ?: if (uri.scheme == "file") uri.path else null
                val cursor = if (!searchPath.isNullOrBlank()) {
                    context.contentResolver.query(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${android.provider.MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(searchPath),
                        null
                    )
                } else if (fallbackName.isNotBlank()) {
                    context.contentResolver.query(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${android.provider.MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                        arrayOf(fallbackName),
                        null
                    )
                } else null

                cursor?.use { c ->
                    if (c.moveToFirst()) {
                        val titleIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.TITLE)
                        val artistIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.ARTIST)
                        val albumIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.ALBUM)
                        val durIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.DURATION)
                        val yearIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.YEAR)
                        val albumIdIdx = c.getColumnIndex(android.provider.MediaStore.Audio.Media.ALBUM_ID)

                        if (titleIdx != -1 && (title == "Unknown Track" || title == fallbackName.substringBeforeLast("."))) {
                            c.getString(titleIdx)?.takeIf { it.isNotBlank() }?.let { title = sanitizeTag(it) }
                        }
                        if (artistIdx != -1 && (artist == "Unknown Artist" || artist.isBlank())) {
                            c.getString(artistIdx)?.takeIf { it.isNotBlank() }?.let { artist = sanitizeTag(it) }
                        }
                        if (albumIdx != -1 && (album == "Unknown Album" || album.isBlank())) {
                            c.getString(albumIdx)?.takeIf { it.isNotBlank() }?.let { album = sanitizeTag(it) }
                        }
                        if (durIdx != -1 && durationSeconds <= 0) {
                            val durMs = c.getLong(durIdx)
                            if (durMs > 0) durationSeconds = (durMs / 1000).toInt()
                        }
                        if (yearIdx != -1 && (year == "2024" || year.isBlank())) {
                            c.getString(yearIdx)?.takeIf { it.isNotBlank() }?.let { year = it }
                        }
                        if (albumIdIdx != -1 && albumArtPath.isBlank()) {
                            val albId = c.getLong(albumIdIdx)
                            if (albId > 0) {
                                val sArtworkUri = Uri.parse("content://media/external/audio/albumart/$albId")
                                albumArtPath = sArtworkUri.toString()
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AudioMetadataExtractor.extract - mediastore")
            }
        }

        // 4. MediaExtractor verification (only when audio stream spec or duration is still missing)
        val needsExtractorCheck = sampleRate.isBlank() ||
            durationSeconds <= 0 ||
            (ext in BIT_DEPTH_CHECK_EXTS && bitDepth.isBlank())
        if (needsExtractorCheck) {
            var extractor: android.media.MediaExtractor? = null
            try {
                extractor = android.media.MediaExtractor()
                if (localFilePath != null && File(localFilePath).exists()) {
                    extractor.setDataSource(localFilePath)
                } else {
                    extractor.setDataSource(context, uri, null)
                }
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        if (format.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) {
                            val sr = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                            if (sr > 0) {
                                sampleRate = formatSampleRateKhz(sr)
                            }
                        }
                        if (durationSeconds <= 0 && format.containsKey(android.media.MediaFormat.KEY_DURATION)) {
                            val durUs = format.getLong(android.media.MediaFormat.KEY_DURATION)
                            val durSec = (durUs / 1_000_000L).toInt()
                            if (durSec > 0) {
                                durationSeconds = durSec
                            }
                        }
                        if (format.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING)) {
                            val enc = format.getInteger(android.media.MediaFormat.KEY_PCM_ENCODING)
                            val bits = when (enc) {
                                android.media.AudioFormat.ENCODING_PCM_16BIT -> 16
                                android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                                android.media.AudioFormat.ENCODING_PCM_32BIT -> 32
                                else -> 0
                            }
                            if (bits > 0) {
                                bitDepth = "$bits-bit"
                            }
                        }
                        if (format.containsKey("bits-per-sample")) {
                            val bps = format.getInteger("bits-per-sample")
                            if (bps > 0) {
                                bitDepth = "$bps-bit"
                            }
                        }
                        break
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "MediaExtractor verification note: ${e.message}")
            } finally {
                try { extractor?.release() } catch (e: Throwable) {
                    Log.d(TAG, "extractor release failed: ${e.message}")
                }
            }
        }
        val fileSizeLength = try {
            if (localFilePath != null && localFilePath.isNotBlank() && !localFilePath.startsWith("content://")) {
                java.io.File(localFilePath).length()
            } else if (docFile != null) {
                docFile.length()
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
            }
        } catch (e: Exception) {
            ObsidianCrashLogger.logWarning(TAG, "Failed to determine file size: ${e.message}")
            0L 
        }

        if (durationSeconds > 0 && fileSizeLength > 0) {
            bitrateKbps = ((fileSizeLength * 8L) / durationSeconds / 1000L).toInt()
        }

        val mayBeAlac = ext in ALAC_CANDIDATE_EXTS
        val alacProbeSource = if (localFilePath != null && File(localFilePath).exists()) localFilePath else uri.toString()
        val inspectedAlacInfo = if (mayBeAlac) {
            (AlacAudioDecoder.inspectAlacFile(context, alacProbeSource) as? com.anuj.obsidian.util.AlacInspectResult.Alac)?.info
        } else null
        val isAlacDetected = inspectedAlacInfo != null || (ext == "alac" && localFilePath == null)

        val detectedFormat = when {
            isAlacDetected -> "ALAC"
            ext.isNotBlank() -> ext.uppercase()
            else -> "FLAC"
        }

        val isCompressed = !isAlacDetected && (ext == "m4a" || ext == "aac" || ext == "mp3" || ext == "ogg" || ext == "opus" || ext == "3gp")
        val isLossless = isAlacDetected || ext == "flac" || ext == "alac" || ext == "wav" || ext == "aiff" || ext == "aif" || ext == "dsf" || ext == "dff"

        if (inspectedAlacInfo != null) {
            val cfg = inspectedAlacInfo.config
            bitDepth = "${cfg.bitDepth}-bit"
            sampleRate = if (cfg.sampleRate >= 1000) {
                "${com.anuj.obsidian.util.formatFixed(cfg.sampleRate / 1000.0, 1)} kHz"
            } else {
                "${cfg.sampleRate} Hz"
            }
            if (durationSeconds <= 0 && inspectedAlacInfo.durationMs > 0L) {
                durationSeconds = (inspectedAlacInfo.durationMs / 1000L).toInt()
            }
        } else if (isCompressed) {
            bitDepth = "" // Lossy compressed audio formats do NOT have a bit depth
            if (sampleRate.isBlank() || sampleRate.contains("96") || sampleRate.contains("192")) {
                sampleRate = when (ext) {
                    "ogg", "opus" -> "48.0 kHz"
                    else -> "44.1 kHz"
                }
            }
        } else if (isLossless) {
            if (bitDepth.isBlank() || bitDepth.equals("UNKNOWN", ignoreCase = true)) {
                bitDepth = when {
                    ext in DSD_EXTS -> "1-bit DSD"
                    isAlacDetected -> "16-bit" // Default baseline for lossless ALAC
                    else -> "16-bit" // Authentic baseline for lossless audio is standard 16-bit
                }
            }
            if (sampleRate.isBlank() || sampleRate.equals("UNKNOWN", ignoreCase = true)) {
                sampleRate = when (ext) {
                    "dsf", "dff" -> "2.8224 MHz (DSD64)"
                    "ogg", "opus" -> "48.0 kHz"
                    else -> "44.1 kHz"
                }
            }
        } else {
            bitDepth = ""
            if (sampleRate.isBlank()) sampleRate = "44.1 kHz"
        }

        if (bitrateKbps <= 0) {
            bitrateKbps = when {
                isAlacDetected -> 900
                ext == "flac" -> 956
                ext in PCM_LOSSLESS_EXTS -> 1411
                ext in DSD_EXTS -> 5645
                ext in HIGH_BITRATE_LOSSY_EXTS -> 320
                ext in OGG_OPUS_EXTS -> 256
                else -> 320
            }
        }

        // 3. Read embedded Vorbis Comments from FLAC stream only if still needed
        if (embeddedLyrics.isBlank() && (ext == "flac" || ext.isBlank())) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val flacTags = parseFlacVorbisComments(stream)
                    if (flacTags.isNotEmpty()) {
                        flacTags["TITLE"]?.takeIf { it.isNotBlank() }?.let { title = sanitizeTag(it) }
                        flacTags["ARTIST"]?.takeIf { it.isNotBlank() }?.let { artist = sanitizeTag(it) }
                        flacTags["ALBUM"]?.takeIf { it.isNotBlank() }?.let { album = sanitizeTag(it) }
                        flacTags["GENRE"]?.takeIf { it.isNotBlank() }?.let { genre = sanitizeTag(it) }
                        flacTags["DATE"]?.takeIf { it.isNotBlank() }?.let { year = sanitizeTag(it) }
                        flacTags["YEAR"]?.takeIf { it.isNotBlank() }?.let { year = sanitizeTag(it) }
                        flacTags["TRACKNUMBER"]?.toIntOrNull()?.let { trackNumber = it }

                        val vorbisLyrics = flacTags["LYRICS"]
                            ?: flacTags["UNSYNCEDLYRICS"]
                            ?: flacTags["SYNCEDLYRICS"]
                            ?: flacTags["UNSYNCED LYRICS"]
                            ?: flacTags["LYRICS_SYNCHRONIZED"]
                            ?: flacTags["DESCRIPTION"]

                        if (!vorbisLyrics.isNullOrBlank()) {
                            embeddedLyrics = vorbisLyrics.trim()
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "Vorbis comment parse notice: ${e.message}")
            }
        }

        // 4. Look for companion .lrc file if still no lyrics found
        if (embeddedLyrics.isBlank()) {
            embeddedLyrics = findCompanionLrcLyrics(context, uri, fallbackName, docFile, localFilePath)
        }

        return ExtractedAudioInfo(
            title = sanitizeExtractedText(title, MAX_TAG_FIELD_CHARS).ifBlank { "Unknown Track" },
            artist = sanitizeExtractedText(artist, MAX_TAG_FIELD_CHARS).ifBlank { "Unknown Artist" },
            album = sanitizeExtractedText(album, MAX_TAG_FIELD_CHARS).ifBlank { "Unknown Album" },
            genre = sanitizeExtractedText(genre, 128).ifBlank { "Audio" },
            durationSeconds = durationSeconds.coerceAtLeast(0),
            bitDepth = sanitizeExtractedText(bitDepth, 64),
            sampleRate = sanitizeExtractedText(sampleRate, 64),
            bitrateKbps = bitrateKbps.coerceAtLeast(0),
            albumArtPath = sanitizeExtractedText(albumArtPath, 1024),
            lyrics = sanitizeExtractedText(embeddedLyrics, MAX_LYRICS_CHARS),
            trackNumber = trackNumber.coerceAtLeast(0),
            year = sanitizeExtractedText(year, 32),
            format = sanitizeExtractedText(detectedFormat, 32)
        )
    }

    /**
     * Efficient FLAC Vorbis Comment block parser without loading full audio into memory.
     * Strictly bounded against malformed headers, huge comment counts, and OOM allocations.
     */
    private fun parseFlacVorbisComments(inputStream: InputStream): Map<String, String> =
        parseFlacVorbisCommentsFromStream(inputStream)

    internal fun parseFlacVorbisCommentsFromStream(inputStream: InputStream): Map<String, String> {
        val result = mutableMapOf<String, String>()
        try {
            val header = ByteArray(4)
            if (inputStream.read(header) != 4) return result
            if (String(header, StandardCharsets.US_ASCII) != "fLaC") return result

            var isLast = false
            var blocksVisited = 0
            while (!isLast && blocksVisited++ < MAX_FLAC_METADATA_BLOCKS) {
                val blockHeader = ByteArray(4)
                if (inputStream.read(blockHeader) != 4) break

                val firstByte = blockHeader[0].toInt() and 0xFF
                isLast = (firstByte and 0x80) != 0
                val blockType = firstByte and 0x7F
                val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                        ((blockHeader[2].toInt() and 0xFF) shl 8) or
                        (blockHeader[3].toInt() and 0xFF)

                if (length < 0 || length > MAX_FLAC_VORBIS_BLOCK_BYTES) {
                    break
                }

                if (blockType == 4) { // VORBIS_COMMENT block
                    val buffer = ByteArray(length)
                    var readTotal = 0
                    while (readTotal < length) {
                        val r = inputStream.read(buffer, readTotal, length - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    if (readTotal == length && length >= 4) {
                        val byteBuf = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                        val vendorLen = byteBuf.int
                        if (vendorLen in 0..byteBuf.remaining()) {
                            byteBuf.position(byteBuf.position() + vendorLen)
                            if (byteBuf.remaining() >= 4) {
                                val rawCommentCount = byteBuf.int
                                if (rawCommentCount <= 0) break
                                val safeCount = rawCommentCount.coerceAtMost(MAX_FLAC_VORBIS_COMMENTS)
                                for (i in 0 until safeCount) {
                                    if (byteBuf.remaining() < 4) break
                                    val len = byteBuf.int
                                    if (len < 0 || len > byteBuf.remaining()) break
                                    if (len > MAX_FLAC_SINGLE_COMMENT_BYTES) {
                                        byteBuf.position(byteBuf.position() + len)
                                        continue
                                    }
                                    val commentBytes = ByteArray(len)
                                    byteBuf.get(commentBytes)
                                    val comment = String(commentBytes, StandardCharsets.UTF_8)
                                    val eqIdx = comment.indexOf('=')
                                    if (eqIdx > 0) {
                                        val key = comment.substring(0, eqIdx).uppercase().trim()
                                        val isLyricsKey = key.contains("LYRIC") || key == "DESCRIPTION"
                                        val value = sanitizeExtractedText(
                                            comment.substring(eqIdx + 1),
                                            if (isLyricsKey) MAX_LYRICS_CHARS else MAX_TAG_FIELD_CHARS
                                        )
                                        if (key.isNotBlank() && value.isNotBlank()) {
                                            result[key] = value
                                        }
                                    }
                                }
                            }
                        }
                    }
                    break
                } else {
                    var skipped = 0L
                    while (skipped < length) {
                        val s = inputStream.skip(length - skipped)
                        if (s <= 0) break
                        skipped += s
                    }
                    if (skipped < length) break
                }
            }
        } catch (e: Throwable) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AudioMetadataExtractor.parseFlacVorbisComments - attempt")
        }
        return result
    }

    /**
     * Finds companion .lrc or .txt in the same directory for direct DocumentFiles or filesystem Files
     */
    private fun findCompanionLrcLyrics(
        context: Context,
        uri: Uri,
        fallbackName: String,
        docFile: DocumentFile?,
        localFilePath: String? = null
    ): String {
        try {
            val directPath = if (!localFilePath.isNullOrBlank() && !localFilePath.startsWith("content://")) {
                localFilePath
            } else if (uri.scheme == "file") {
                uri.path
            } else if (!uri.toString().startsWith("content://")) {
                uri.path
            } else null

            if (directPath != null) {
                val file = File(directPath)
                val baseName = file.nameWithoutExtension
                val dir = file.parentFile
                if (dir != null && dir.exists()) {
                    val lrcFile1 = File(dir, "$baseName.lrc")
                    val lrcFile2 = File(dir, "${file.name}.lrc")
                    val txtFile = File(dir, "$baseName.txt")
                    if (lrcFile1.exists() && lrcFile1.length() in 6..MAX_COMPANION_LYRICS_BYTES) return lrcFile1.readText(StandardCharsets.UTF_8).trim()
                    if (lrcFile2.exists() && lrcFile2.length() in 6..MAX_COMPANION_LYRICS_BYTES) return lrcFile2.readText(StandardCharsets.UTF_8).trim()
                    if (txtFile.exists() && txtFile.length() in 6..MAX_COMPANION_LYRICS_BYTES) {
                        val txt = txtFile.readText(StandardCharsets.UTF_8).trim()
                        if (txt.contains("[0") || txt.lines().size > 3) return txt
                    }
                }
            }

            val parent = docFile?.parentFile
            if (parent != null) {
                val baseName = fallbackName.substringBeforeLast(".")
                val lrcName1 = "$baseName.lrc"
                val lrcName2 = "$fallbackName.lrc"
                val txtName = "$baseName.txt"

                val match = parent.findFile(lrcName1) ?: parent.findFile(lrcName2) ?: parent.findFile(txtName)
                if (match != null && match.isFile) {
                    context.contentResolver.openInputStream(match.uri)?.use { input ->
                        val byteBuffer = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        var read: Int
                        var totalRead = 0
                        while (input.read(buffer).also { read = it } != -1) {
                            byteBuffer.write(buffer, 0, read)
                            totalRead += read
                            if (totalRead >= MAX_COMPANION_LYRICS_BYTES) break
                        }
                        val text = sanitizeExtractedText(String(byteBuffer.toByteArray(), StandardCharsets.UTF_8), MAX_LYRICS_CHARS)
                        if (text.isNotBlank()) return text
                    }
                }
            }
        } catch (e: Throwable) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AudioMetadataExtractor.findCompanionLrcLyrics - attempt")
        }
        return ""
    }
}
