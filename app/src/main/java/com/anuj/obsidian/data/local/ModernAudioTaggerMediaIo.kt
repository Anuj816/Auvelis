package com.anuj.obsidian.data.local

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.remote.MusicApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder

/**
 * Container magic-byte inspection, sandbox file I/O, MediaStore atomic writeback,
 * verification, and artwork fetch/transcode helpers for [ModernAudioTagger].
 */
internal object ModernAudioTaggerMediaIo {
    private const val TAG = "ModernAudioTagger"
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_ART_BYTES = 12 * 1024 * 1024

    /** Bounded read: returns null past [maxBytes] instead of OOMing on huge/malicious bodies. */
    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int = MAX_ART_BYTES): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            if (out.size() + read > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun detectTrueAudioFormat(context: Context, filePathOrUri: String): String {
        try {
            val bytes = ByteArray(32)
            val read = if (filePathOrUri.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(filePathOrUri))?.use { it.read(bytes) } ?: 0
            } else {
                val f = File(filePathOrUri)
                if (f.exists() && f.length() > 0) {
                    FileInputStream(f).use { it.read(bytes) }
                } else 0
            }

            if (read >= 4) {
                // FLAC: "fLaC"
                if (bytes[0] == 0x66.toByte() && bytes[1] == 0x4C.toByte() && bytes[2] == 0x61.toByte() && bytes[3] == 0x43.toByte()) {
                    return "flac"
                }
                // MP3: "ID3" or MPEG sync frame
                if (bytes[0] == 0x49.toByte() && bytes[1] == 0x44.toByte() && bytes[2] == 0x33.toByte()) {
                    return "mp3"
                }
                if (bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0) {
                    val layer = (bytes[1].toInt() and 0x06) shr 1
                    return if (layer == 0) "m4a" else "mp3"
                }
                // OGG: "OggS"
                if (bytes[0] == 0x4F.toByte() && bytes[1] == 0x67.toByte() && bytes[2] == 0x67.toByte() && bytes[3] == 0x53.toByte()) {
                    return "ogg"
                }
                // WAV: "RIFF....WAVE"
                if (bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte()) {
                    if (read >= 12 && bytes[8] == 0x57.toByte() && bytes[9] == 0x41.toByte() && bytes[10] == 0x56.toByte() && bytes[11] == 0x45.toByte()) {
                        return "wav"
                    }
                }
                // MP4 / M4A: "....ftyp"
                if (read >= 8 && bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() && bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte()) {
                    return "m4a"
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Magic byte detection failed for $filePathOrUri: ${e.message}")
        }

        val lower = filePathOrUri.lowercase()
        return when {
            lower.endsWith(".flac") -> "flac"
            lower.endsWith(".mp3") -> "mp3"
            lower.endsWith(".m4a") || lower.endsWith(".alac") || lower.endsWith(".aac") -> "m4a"
            lower.endsWith(".ogg") || lower.endsWith(".opus") -> "ogg"
            lower.endsWith(".wav") -> "wav"
            else -> "flac"
        }
    }

    fun getWorkingSandboxFile(context: Context, format: String): File {
        val workDir = File(context.cacheDir, "obsidian_tag_work").apply { mkdirs() }
        return File(workDir, "sandbox_${System.currentTimeMillis()}_${(1000..9999).random()}.$format")
    }

    fun copySourceToSandbox(context: Context, filePathOrUri: String, sandboxFile: File): Boolean {
        return try {
            if (filePathOrUri.startsWith("http://", ignoreCase = true) || filePathOrUri.startsWith("https://", ignoreCase = true)) {
                val safeUrl = if (filePathOrUri.startsWith("http://", ignoreCase = true)) {
                    "https://" + filePathOrUri.substring(7)
                } else filePathOrUri
                val request = Request.Builder()
                    .url(safeUrl)
                    .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                    .build()
                MusicApiService.apiClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        response.body?.byteStream()?.buffered(BUFFER_SIZE)?.use { inStream ->
                            sandboxFile.outputStream().buffered(BUFFER_SIZE).use { outStream ->
                                inStream.copyTo(outStream, bufferSize = BUFFER_SIZE)
                            }
                        }
                    }
                }
            } else if (filePathOrUri.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(filePathOrUri))?.buffered(BUFFER_SIZE)?.use { inStream ->
                    sandboxFile.outputStream().buffered(BUFFER_SIZE).use { outStream ->
                        inStream.copyTo(outStream, bufferSize = BUFFER_SIZE)
                    }
                }
            } else {
                val originalFile = File(filePathOrUri)
                if (originalFile.exists() && originalFile.length() > 0) {
                    originalFile.inputStream().buffered(BUFFER_SIZE).use { inStream ->
                        sandboxFile.outputStream().buffered(BUFFER_SIZE).use { outStream ->
                            inStream.copyTo(outStream, bufferSize = BUFFER_SIZE)
                        }
                    }
                } else {
                    val uri = Uri.parse(filePathOrUri)
                    if (uri.scheme == "content" || uri.scheme == "android.resource") {
                        context.contentResolver.openInputStream(uri)?.buffered(BUFFER_SIZE)?.use { inStream ->
                            sandboxFile.outputStream().buffered(BUFFER_SIZE).use { outStream ->
                                inStream.copyTo(outStream, bufferSize = BUFFER_SIZE)
                            }
                        }
                    } else return false
                }
            }
            sandboxFile.exists() && sandboxFile.length() > 0
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ModernAudioTagger.copySourceToSandbox")
            Log.e(TAG, "Failed to copy source to sandbox: ${e.message}")
            false
        }
    }

    suspend fun searchOnlineCoverArt(artist: String, title: String): List<String> = withContext(Dispatchers.IO) {
        if (artist.isBlank() && title.isBlank()) return@withContext emptyList()
        val results = mutableListOf<String>()
        val query = "${artist.trim()} ${title.trim()}".trim()

        // 1. iTunes Search API (1200x1200bb high-res)
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=3"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            MusicApiService.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val json = JSONObject(resp.body?.string() ?: "")
                    val items = json.optJSONArray("results")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val item = items.optJSONObject(i) ?: continue
                            val art100 = item.optString("artworkUrl100", "")
                            if (art100.isNotBlank()) {
                                val highRes = art100.replace("100x100bb.jpg", "1200x1200bb.jpg")
                                    .replace("100x100bb", "1200x1200bb")
                                results.add(highRes)
                                results.add(art100)
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "iTunes cover search failed for $query: ${e.message}")
        }

        // 2. Deezer Search API (cover_xl)
        if (results.isEmpty()) {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = "https://api.deezer.com/search?q=$encoded&limit=3"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                    .build()
                MusicApiService.apiClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string() ?: "")
                        val data = json.optJSONArray("data")
                        if (data != null) {
                            for (i in 0 until data.length()) {
                                val item = data.optJSONObject(i) ?: continue
                                val albumObj = item.optJSONObject("album")
                                val coverXl = albumObj?.optString("cover_xl", "") ?: ""
                                val coverBig = albumObj?.optString("cover_big", "") ?: ""
                                if (coverXl.isNotBlank()) results.add(coverXl)
                                if (coverBig.isNotBlank()) results.add(coverBig)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Deezer cover search failed for $query: ${e.message}")
            }
        }

        results.filter { it.isNotBlank() && !it.contains("picsum.photos") && it != "NO_ART" }
    }

    suspend fun resolveArtworkBytes(
        context: Context,
        artworkUrlOrPath: String,
        fallbackUrls: List<String> = emptyList(),
        artist: String = "",
        title: String = ""
    ): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<String>()
        if (artworkUrlOrPath.isNotBlank() && !artworkUrlOrPath.contains("picsum.photos") && artworkUrlOrPath != "NO_ART") {
            candidates.add(artworkUrlOrPath)
        }
        candidates.addAll(fallbackUrls.filter { it.isNotBlank() && !it.contains("picsum.photos") && it != "NO_ART" })

        for (candidate in candidates) {
            val bytes = fetchArtworkBytes(context, candidate)
            if (bytes != null && bytes.isNotEmpty()) {
                val processed = processAndOptimizeArtworkBytes(bytes)
                if (processed != null) return@withContext processed
            }
        }

        if (artist.isNotBlank() || title.isNotBlank()) {
            val onlineUrls = searchOnlineCoverArt(artist, title)
            for (candidate in onlineUrls) {
                val bytes = fetchArtworkBytes(context, candidate)
                if (bytes != null && bytes.isNotEmpty()) {
                    val processed = processAndOptimizeArtworkBytes(bytes)
                    if (processed != null) return@withContext processed
                }
            }
        }

        null
    }

    private fun fetchArtworkBytes(context: Context, urlOrPath: String): ByteArray? {
        if (urlOrPath.isBlank()) return null
        return when {
            urlOrPath.startsWith("http://", ignoreCase = true) || urlOrPath.startsWith("https://", ignoreCase = true) -> {
                val candidateUrls = FastAlbumArtOnlineAndFallbackHelper.buildArtworkFallbackUrls(urlOrPath)
                    .ifEmpty {
                        val rawUpgraded = FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(urlOrPath)
                        listOf(if (rawUpgraded.startsWith("http://", ignoreCase = true)) "https://" + rawUpgraded.substring(7) else rawUpgraded)
                    }
                for (candidateUrl in candidateUrls) {
                    for (attempt in 1..2) {
                        try {
                            val request = Request.Builder()
                                .url(candidateUrl)
                                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                                .header("Accept", "image/jpeg,image/png,image/webp,image/*;q=0.9")
                                .build()
                            val data = MusicApiService.apiClient.newCall(request).execute().use { response ->
                                if (response.isSuccessful) response.body?.byteStream()?.let { readBoundedBytes(it) } else null
                            }
                            if (data != null && data.isNotEmpty()) return data
                        } catch (e: Exception) {
                            Log.w(TAG, "Fetch artwork attempt $attempt failed for $candidateUrl: ${e.message}")
                        }
                    }
                }
                val fallbackUrl = candidateUrls.firstOrNull() ?: return null
                try {
                    val request = Request.Builder()
                        .url(fallbackUrl)
                        .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                        .build()
                    MusicApiService.apiClient.newCall(request).execute().use { response ->
                        if (response.isSuccessful) response.body?.byteStream()?.let { readBoundedBytes(it) } else null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            urlOrPath.startsWith("content://") -> {
                try {
                    context.contentResolver.openInputStream(Uri.parse(urlOrPath))?.use { readBoundedBytes(it) }
                } catch (_: Exception) { null }
            }
            urlOrPath.startsWith("/") || urlOrPath.startsWith("file://") -> {
                try {
                    val p = if (urlOrPath.startsWith("file://")) {
                        Uri.parse(urlOrPath).path ?: urlOrPath.removePrefix("file://")
                    } else urlOrPath
                    val f = File(p)
                    if (f.exists() && f.length() in 1..MAX_ART_BYTES) f.inputStream().use { readBoundedBytes(it) } else null
                } catch (_: Exception) { null }
            }
            else -> null
        }
    }

    fun processAndOptimizeArtworkBytes(rawBytes: ByteArray): Pair<ByteArray, String>? {
        if (rawBytes.isEmpty()) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, options)
        val mime = options.outMimeType ?: "image/jpeg"
        val origWidth = options.outWidth
        val origHeight = options.outHeight

        val needsRescale = origWidth > 4096 || origHeight > 4096
        val isWebp = mime.contains("webp", ignoreCase = true)

        if (isWebp || needsRescale || origWidth <= 0) {
            try {
                var sampleSize = 1
                while (origWidth / (sampleSize * 2) >= 2048 && origHeight / (sampleSize * 2) >= 2048) {
                    sampleSize *= 2
                }
                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inScaled = false
                }
                val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
                if (bmp != null) {
                    try {
                        val bos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 100, bos)
                        return Pair(bos.toByteArray(), "image/jpeg")
                    } finally {
                        bmp.recycle()
                    }
                }
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "OOM transcoding artwork; using raw bytes: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "Transcoding artwork failed: ${e.message}")
            }
        }
        return Pair(rawBytes, if (isWebp) "image/jpeg" else mime)
    }

    fun verifyFinalFileTags(context: Context, filePathOrUri: String, expectedTitle: String, expectedArtist: String): Pair<Boolean, String> {
        if (expectedTitle.isBlank() && expectedArtist.isBlank()) return Pair(true, "No critical tags required")
        val mmr = MediaMetadataRetriever()
        return try {
            if (filePathOrUri.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(filePathOrUri))
            } else {
                val f = File(filePathOrUri)
                if (!f.exists() || f.length() == 0L) {
                    return Pair(false, "Final file does not exist or is empty ($filePathOrUri)")
                }
                mmr.setDataSource(filePathOrUri)
            }
            val readTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim() ?: ""
            val readArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim() ?: ""

            val titleOk = expectedTitle.isBlank() || readTitle.isNotBlank()
            val artistOk = expectedArtist.isBlank() || readArtist.isNotBlank()

            if (titleOk && artistOk) {
                Pair(true, "Verified TITLE='$readTitle', ARTIST='$readArtist'")
            } else {
                Pair(false, "Verification failed via MediaMetadataRetriever: TITLE='$readTitle' (expected '$expectedTitle'), ARTIST='$readArtist' (expected '$expectedArtist')")
            }
        } catch (e: Exception) {
            Log.w(TAG, "MediaMetadataRetriever verification error on $filePathOrUri: ${e.message}")
            Pair(false, "MediaMetadataRetriever error on final file: ${e.message}")
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    fun writeSandboxBackToSource(context: Context, sandboxFile: File, filePathOrUri: String): Boolean {
        if (!sandboxFile.exists() || sandboxFile.length() == 0L) {
            Log.e(TAG, "Sandbox file is empty or does not exist, aborting writeback")
            return false
        }
        val expectedLength = sandboxFile.length()

        // 1. Direct File atomic replacement (stream-copied to avoid loading large lossless FLACs into heap!)
        if (!filePathOrUri.startsWith("content://")) {
            val originalFile = File(filePathOrUri)
            val parent = originalFile.parentFile ?: context.cacheDir
            val stamp = System.nanoTime()
            val siblingTmp = File(parent, "${originalFile.name}.obsidian_tmp_$stamp")
            val siblingBak = File(parent, "${originalFile.name}.obsidian_bak_$stamp")
            var replaced = false
            try {
                sandboxFile.inputStream().buffered(BUFFER_SIZE).use { input ->
                    val fos = FileOutputStream(siblingTmp)
                    try {
                        val output = fos.buffered(BUFFER_SIZE)
                        input.copyTo(output, bufferSize = BUFFER_SIZE)
                        output.flush()
                        // fsync before close/rename: without it a crash can rename a
                        // zero-filled file over the original on journaling filesystems.
                        fos.fd.sync()
                    } finally {
                        fos.close()
                    }
                }
                if (siblingTmp.exists() && siblingTmp.length() == expectedLength) {
                    // POSIX atomic replace in-place without deleting originalFile first
                    if (siblingTmp.renameTo(originalFile)) {
                        replaced = true
                        notifyMediaScanner(context, filePathOrUri)
                        return true
                    }
                    // Fallback for FUSE/FAT mounts that reject rename over existing target:
                    // move original to sibling backup first so it can be restored on failure.
                    val hadOriginal = originalFile.exists() && originalFile.length() > 0L
                    val backedUp = hadOriginal && originalFile.renameTo(siblingBak)
                    try {
                        if (backedUp || !originalFile.exists()) {
                            if (siblingTmp.renameTo(originalFile) && originalFile.length() == expectedLength) {
                                replaced = true
                                runCatching { if (siblingBak.exists()) siblingBak.delete() }
                                notifyMediaScanner(context, filePathOrUri)
                                return true
                            }
                        }
                        // Last-resort direct stream overwrite without prior deletion
                        siblingTmp.inputStream().buffered(BUFFER_SIZE).use { input ->
                            FileOutputStream(originalFile).buffered(BUFFER_SIZE).use { output ->
                                input.copyTo(output, bufferSize = BUFFER_SIZE)
                                output.flush()
                            }
                        }
                        if (originalFile.exists() && originalFile.length() == expectedLength) {
                            replaced = true
                            runCatching { if (siblingBak.exists()) siblingBak.delete() }
                            notifyMediaScanner(context, filePathOrUri)
                            return true
                        }
                    } catch (swapErr: Exception) {
                        Log.w(TAG, "Fallback sibling swap failed: ${swapErr.message}")
                    }
                    if (!replaced && backedUp && siblingBak.exists()) {
                        runCatching {
                            if (originalFile.exists()) originalFile.delete()
                            siblingBak.renameTo(originalFile)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Atomic sibling file write failed: ${e.message}")
            } finally {
                if (siblingTmp.exists()) runCatching { siblingTmp.delete() }
                if (replaced && siblingBak.exists()) runCatching { siblingBak.delete() }
            }
        }

        // 2. ContentResolver write via MediaStore or SAF URI (streamed directly from sandbox)
        val uri = if (filePathOrUri.startsWith("content://")) {
            Uri.parse(filePathOrUri)
        } else {
            findMediaStoreUriForPath(context, filePathOrUri)
        }

        if (uri != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !filePathOrUri.startsWith("content://")) {
                    try {
                        val values = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 1) }
                        context.contentResolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        Log.d(TAG, "IS_PENDING=1 update note: ${e.message}")
                    }
                }

                // SAF truncates in place; keep a cache backup so a mid-copy failure can restore the original.
                val isSafDocument = filePathOrUri.startsWith("content://") && uri.authority != MediaStore.AUTHORITY
                val safBackup = if (isSafDocument) File(context.cacheDir, "tag_restore_${System.nanoTime()}.bak") else null
                var safBackupReady = false
                if (safBackup != null) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            safBackup.outputStream().use { output -> input.copyTo(output, bufferSize = BUFFER_SIZE) }
                        }
                        safBackupReady = safBackup.exists() && safBackup.length() > 0L
                    }
                }
                var written = false
                try {
                    if (safBackup != null && !safBackupReady) {
                        Log.w(TAG, "SAF safety backup failed; refusing to overwrite $filePathOrUri")
                    } else {
                        for (mode in arrayOf("rwt", "wt", "w")) {
                            try {
                                val rawOut = context.contentResolver.openOutputStream(uri, mode) ?: continue
                                rawOut.buffered(BUFFER_SIZE).use { outStream ->
                                    sandboxFile.inputStream().buffered(BUFFER_SIZE).use { inStream ->
                                        inStream.copyTo(outStream, bufferSize = BUFFER_SIZE)
                                    }
                                    outStream.flush()
                                }
                                written = true
                            } catch (e: Exception) {
                                Log.w(TAG, "ContentResolver mode '$mode' failed: ${e.message}")
                            }
                            if (written) break
                        }
                    }
                } finally {
                    val restored = if (!written && safBackupReady && safBackup != null) {
                        runCatching {
                            val out = context.contentResolver.openOutputStream(uri, "wt")
                                ?: error("null output stream")
                            out.use { stream ->
                                safBackup.inputStream().use { input -> input.copyTo(stream, bufferSize = BUFFER_SIZE) }
                            }
                            true
                        }.getOrElse { err ->
                            Log.w(TAG, "SAF restore failed: ${err.message}; backup kept at ${safBackup.absolutePath}")
                            false
                        }
                    } else {
                        false
                    }
                    if (written || restored) safBackup?.delete()
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !filePathOrUri.startsWith("content://")) {
                    try {
                        val values = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                        context.contentResolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        Log.d(TAG, "IS_PENDING=0 update note: ${e.message}")
                    }
                }

                if (written) {
                    notifyMediaScanner(context, filePathOrUri)
                    return true
                }
            } catch (e: Exception) {
                Log.w(TAG, "ContentResolver write failed: ${e.message}")
            }
        }

        // 3. Final copyTo fallback
        if (!filePathOrUri.startsWith("content://")) {
            try {
                val originalFile = File(filePathOrUri)
                sandboxFile.copyTo(originalFile, overwrite = true)
                notifyMediaScanner(context, filePathOrUri)
                return originalFile.exists() && originalFile.length() > 0
            } catch (e: Exception) {
                Log.e(TAG, "Final copyTo fallback failed: ${e.message}")
            }
        }

        return false
    }

    private fun findMediaStoreUriForPath(context: Context, path: String): Uri? {
        try {
            val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                try {
                    val selection = "${MediaStore.Audio.Media.DATA} = ?"
                    val selectionArgs = arrayOf(path)
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        selection,
                        selectionArgs,
                        null
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                        if (idCol != -1 && cursor.moveToFirst()) {
                            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Legacy MediaStore DATA query failed for $path: ${e.message}")
                }
            }

            val file = File(path)
            val selection = "${MediaStore.Audio.Media.DISPLAY_NAME} = ?"
            val selectionArgs = arrayOf(file.name)
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                if (idCol == -1) return null
                while (cursor.moveToNext()) {
                    if (dataCol != -1) {
                        if (cursor.getString(dataCol) == path) {
                            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                        }
                    } else {
                        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "findMediaStoreUriForPath failed: ${e.message}")
        }
        return null
    }

    fun updateMediaStoreMetadata(
        context: Context,
        filePathOrUri: String,
        title: String = "",
        artist: String = "",
        album: String = "",
        genre: String = "",
        year: String = ""
    ) {
        try {
            val uri = if (filePathOrUri.startsWith("content://")) Uri.parse(filePathOrUri) else findMediaStoreUriForPath(context, filePathOrUri)
            if (uri != null) {
                val values = ContentValues()
                if (title.isNotBlank()) values.put(MediaStore.Audio.Media.TITLE, title)
                if (artist.isNotBlank()) values.put(MediaStore.Audio.Media.ARTIST, artist)
                if (album.isNotBlank()) values.put(MediaStore.Audio.Media.ALBUM, album)
                if (year.isNotBlank()) values.put(MediaStore.Audio.Media.YEAR, year)
                if (values.size() > 0) {
                    context.contentResolver.update(uri, values, null, null)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "updateMediaStoreMetadata failed for $filePathOrUri: ${e.message}")
        }
    }

    fun notifyMediaScanner(context: Context, filePathOrUri: String) {
        if (!filePathOrUri.startsWith("content://")) {
            try {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(filePathOrUri),
                    null
                ) { path, uri -> Log.d(TAG, "MediaScanner indexed: $path -> $uri") }
            } catch (e: Exception) {
                Log.w(TAG, "MediaScanner notification failed: ${e.message}")
            }
        }
    }
}
