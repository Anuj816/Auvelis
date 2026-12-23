package com.anuj.obsidian.data.remote

import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.providers.JioSaavnProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object FlacStreamBufferManager {
    private const val TAG = "FlacStreamBufferManager"
    private const val MAX_STREAM_DOWNLOAD_BYTES = 1536L * 1024L * 1024L // ~1.5 GiB hard ceiling

    enum class AudioContainerType(val extension: String, val mimeType: String) {
        FLAC("flac", "audio/flac"),
        MP3("mp3", "audio/mpeg"),
        M4A("m4a", "audio/mp4"),
        AAC("aac", "audio/aac"),
        OGG("ogg", "audio/ogg"),
        OPUS("opus", "audio/opus"),
        WEBM("webm", "audio/webm"),
        WAV("wav", "audio/wav"),
        AIFF("aiff", "audio/aiff"),
        CAF("caf", "audio/x-caf"),
        UNKNOWN("flac", "audio/flac")
    }

    data class StreamDownloadAttemptResult(
        val success: Boolean,
        val file: File? = null,
        val httpCode: Int = 0,
        val errorCategory: com.anuj.obsidian.data.remote.unified.DownloadErrorCategory =
            com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE,
        val diagnosticMessage: String = "",
        val contentType: String = ""
    )

    fun isDisallowedNonAudioContentType(contentType: String?): Boolean {
        val lower = contentType?.trim()?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return lower.contains("text/html") ||
            lower.contains("application/xhtml") ||
            lower.contains("application/json") ||
            lower.contains("application/xml") ||
            lower.contains("text/xml") ||
            lower.contains("text/plain")
    }

    private val httpClient: OkHttpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Strictly detects audio container format by binary magic header bytes only (never trusting
     * filename extensions). Rejects HTML/JSON/text error pages and unknown binary blobs.
     */
    fun detectAudioContainerByMagicBytes(file: File): AudioContainerType {
        if (!file.exists() || !file.isFile || file.length() < 12L) return AudioContainerType.UNKNOWN
        return try {
            val header = ByteArray(16)
            val bytesRead = FileInputStream(file).use { it.read(header) }
            if (bytesRead < 12) return AudioContainerType.UNKNOWN

            // Reject obvious HTML / XML / JSON / plain-text payloads without allocating Strings
            var firstNonWsIdx = 0
            while (firstNonWsIdx < bytesRead) {
                val c = header[firstNonWsIdx].toInt() and 0xFF
                if (c != 0x20 && c != 0x09 && c != 0x0A && c != 0x0D) break
                firstNonWsIdx++
            }
            if (firstNonWsIdx < bytesRead) {
                val firstByte = header[firstNonWsIdx].toInt() and 0xFF
                if (firstByte == '<'.code || firstByte == '{'.code || firstByte == '['.code) {
                    return AudioContainerType.UNKNOWN
                }
            }

            // "fLaC"
            if (header[0] == 0x66.toByte() && header[1] == 0x4C.toByte() && header[2] == 0x61.toByte() && header[3] == 0x43.toByte()) {
                return AudioContainerType.FLAC
            }
            // "OggS" (Vorbis / Opus in Ogg container)
            if (header[0] == 0x4F.toByte() && header[1] == 0x67.toByte() && header[2] == 0x67.toByte() && header[3] == 0x53.toByte()) {
                return AudioContainerType.OGG
            }
            // "RIFF" ... "WAVE"
            if (header[0] == 0x52.toByte() && header[1] == 0x49.toByte() && header[2] == 0x46.toByte() && header[3] == 0x46.toByte() &&
                header[8] == 0x57.toByte() && header[9] == 0x41.toByte() && header[10] == 0x56.toByte() && header[11] == 0x45.toByte()
            ) {
                return AudioContainerType.WAV
            }
            // "FORM" ... "AIFF" or "AIFC"
            if (header[0] == 0x46.toByte() && header[1] == 0x4F.toByte() && header[2] == 0x52.toByte() && header[3] == 0x4D.toByte() &&
                header[8] == 0x41.toByte() && header[9] == 0x49.toByte() && header[10] == 0x46.toByte() &&
                (header[11] == 0x46.toByte() || header[11] == 0x43.toByte())
            ) {
                return AudioContainerType.AIFF
            }
            // "caff" (Core Audio Format)
            if (header[0] == 0x63.toByte() && header[1] == 0x61.toByte() && header[2] == 0x66.toByte() && header[3] == 0x66.toByte()) {
                return AudioContainerType.CAF
            }
            // ISO BMFF "ftyp" / "styp" at offset 4 (M4A / MP4 / DASH AAC / ALAC)
            if ((header[4] == 0x66.toByte() || header[4] == 0x73.toByte()) &&
                header[5] == 0x74.toByte() && header[6] == 0x79.toByte() && header[7] == 0x70.toByte()
            ) {
                return AudioContainerType.M4A
            }
            // ID3v2 ("ID3") or valid MPEG audio frame sync (11 sync bits + valid version != 01 + valid layer != 00)
            if (header[0] == 0x49.toByte() && header[1] == 0x44.toByte() && header[2] == 0x33.toByte()) {
                return AudioContainerType.MP3
            }
            if (header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0) {
                // ADTS AAC frame header: 12-bit sync 0xFFF, layer == 00, valid profile & sample rate index
                if ((header[1].toInt() and 0xF6) == 0xF0) {
                    val profileBits = (header[2].toInt() ushr 6) and 0x03
                    val sampleRateIdx = (header[2].toInt() ushr 2) and 0x0F
                    if (profileBits != 3 && sampleRateIdx < 13) {
                        return AudioContainerType.AAC
                    }
                }
                val versionBits = (header[1].toInt() ushr 3) and 0x03
                val layerBits = (header[1].toInt() ushr 1) and 0x03
                val bitrateIdx = (header[2].toInt() ushr 4) and 0x0F
                if (versionBits != 1 && layerBits != 0 && bitrateIdx != 0x0F) {
                    return AudioContainerType.MP3
                }
            }
            // EBML / WebM / Matroska: 1A 45 DF A3
            if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() && header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()) {
                return AudioContainerType.WEBM
            }
            AudioContainerType.UNKNOWN
        } catch (_: Exception) {
            AudioContainerType.UNKNOWN
        }
    }

    fun detectAudioContainer(file: File): AudioContainerType {
        val byMagic = detectAudioContainerByMagicBytes(file)
        if (byMagic != AudioContainerType.UNKNOWN) return byMagic
        if (!file.exists() || file.length() < 12L) return AudioContainerType.UNKNOWN
        val ext = file.extension.lowercase()
        return when (ext) {
            "flac" -> AudioContainerType.FLAC
            "mp3" -> AudioContainerType.MP3
            "aac" -> AudioContainerType.AAC
            "m4a", "mp4", "alac", "m4b", "m4p" -> AudioContainerType.M4A
            "ogg", "oga" -> AudioContainerType.OGG
            "opus" -> AudioContainerType.OPUS
            "webm", "weba", "mka" -> AudioContainerType.WEBM
            "wav" -> AudioContainerType.WAV
            "aiff", "aif", "aifc" -> AudioContainerType.AIFF
            "caf" -> AudioContainerType.CAF
            else -> AudioContainerType.UNKNOWN
        }
    }

    fun isValidAudioFile(file: File): Boolean {
        return file.exists() && file.isFile && file.length() > 16_384L &&
            detectAudioContainerByMagicBytes(file) != AudioContainerType.UNKNOWN
    }

    suspend fun streamAndRecoverFullAudio(
        client: OkHttpClient = httpClient,
        streamUrl: String,
        destinationFile: File,
        trackTitle: String = "",
        trackArtist: String = "",
        trackAlbum: String = "",
        durationSeconds: Int = 210,
        sampleRate: Int = 44100,
        bitDepth: Int = 16,
        channels: Int = 2,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit = { _, _, _ -> }
    ): File? = withContext(Dispatchers.IO) {
        val searchItem = SearchResultItem(
            id = streamUrl.hashCode().toString(),
            title = trackTitle,
            artist = trackArtist,
            album = trackAlbum,
            durationSeconds = durationSeconds,
            coverUrl = "",
            bitDepth = "${bitDepth}-bit",
            sampleRate = "${sampleRate / 1000f} kHz",
            provider = "Direct Stream",
            streamUrl = streamUrl
        )
        val ok = streamAndRecoverFullAudio(
            item = searchItem,
            outputFile = destinationFile,
            onProgress = { _, speedKbps, downloadedBytes, totalBytes ->
                onProgress(downloadedBytes, totalBytes, speedKbps)
            }
        )
        if (ok && destinationFile.exists() && destinationFile.length() > 0L) {
            destinationFile
        } else {
            null
        }
    }

    /**
     * Downloads a single extracted media URL while strictly preserving required per-format
     * HTTP headers (e.g., User-Agent, Referer, Origin, Accept) returned by the extractor,
     * classifying HTTP/network/storage/format failures accurately, and redacting signed URLs in logs.
     */
    suspend fun downloadUrlWithHeaders(
        targetUrl: String,
        outputFile: File,
        httpHeaders: Map<String, String> = emptyMap(),
        client: OkHttpClient = httpClient,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit = { _, _, _ -> }
    ): StreamDownloadAttemptResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val trimmed = targetUrl.trim()
        if (trimmed.isBlank() || (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true))) {
            return@withContext StreamDownloadAttemptResult(
                success = false,
                errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL,
                diagnosticMessage = "Invalid media URL scheme"
            )
        }
        val safeLogUrl = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.redactUrlForLog(trimmed)
        outputFile.parentFile?.mkdirs()
        val tmpFile = File(outputFile.parentFile, "${outputFile.name}.hdr.tmp")
        try {
            if (tmpFile.exists()) tmpFile.delete()
            var downloadedBytes = 0L
            var knownTotalBytes = 0L
            val startTimeNs = System.nanoTime()
            var lastProgressEmitNs = 0L
            var lastHttpCode = 0

            val maxResumeAttempts = 2 // Attempt 0 = initial transfer; Attempt 1 = optional HTTP Range resume on mid-stream IO drop
            var attempt = 0
            while (attempt < maxResumeAttempts) {
                coroutineContext.ensureActive()
                val resumeOffset = if (attempt > 0 && tmpFile.exists() && tmpFile.length() >= 65_536L) {
                    tmpFile.length()
                } else {
                    if (tmpFile.exists()) tmpFile.delete()
                    downloadedBytes = 0L
                    0L
                }

                val reqBuilder = Request.Builder().url(trimmed)
                var hasUserAgent = false
                var hasAccept = false
                for ((k, v) in httpHeaders) {
                    val key = k.trim()
                    val value = v.trim()
                    if (key.isBlank() || value.isBlank()) continue
                    if (key.equals("Range", ignoreCase = true) && resumeOffset > 0L) continue
                    if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                    if (key.equals("Accept", ignoreCase = true)) hasAccept = true
                    reqBuilder.header(key, value)
                }
                if (!hasUserAgent) {
                    reqBuilder.header(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    )
                }
                if (!hasAccept) {
                    reqBuilder.header("Accept", "*/*")
                }
                if (resumeOffset > 0L) {
                    reqBuilder.header("Range", "bytes=$resumeOffset-")
                }

                val call = client.newCall(reqBuilder.build())
                val cancelHandle = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        runCatching { call.cancel() }
                    }
                }
                try {
                    val completedCleanly = call.execute().use { response ->
                        lastHttpCode = response.code
                        val respContentType = response.header("Content-Type").orEmpty().trim()
                        if (!response.isSuccessful) {
                            val cat = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyHttpStatus(response.code)
                            Log.w(TAG, "HTTP ${response.code} (${cat.code}, contentType='${respContentType.ifBlank { "none" }}') for $safeLogUrl")
                            return@withContext StreamDownloadAttemptResult(
                                success = false,
                                httpCode = response.code,
                                errorCategory = cat,
                                diagnosticMessage = "HTTP Error ${response.code}: ${response.message.ifBlank { cat.shortBannerLabel }}",
                                contentType = respContentType
                            )
                        }
                        if (isDisallowedNonAudioContentType(respContentType)) {
                            Log.w(TAG, "Rejected non-audio stream response (HTTP ${response.code}, contentType='$respContentType') for $safeLogUrl")
                            return@withContext StreamDownloadAttemptResult(
                                success = false,
                                httpCode = response.code,
                                errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL,
                                diagnosticMessage = "Invalid content type ($respContentType): non-audio response received instead of audio stream",
                                contentType = respContentType
                            )
                        }
                        val body = response.body ?: return@withContext StreamDownloadAttemptResult(
                            success = false,
                            httpCode = response.code,
                            errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.EXTRACTION_FAILURE,
                            diagnosticMessage = "Empty audio response body",
                            contentType = respContentType
                        )
                        val isPartialAppend = resumeOffset > 0L && response.code == 206
                        val contentLen = body.contentLength().coerceAtLeast(0L)
                        if (isPartialAppend) {
                            downloadedBytes = resumeOffset
                            if (contentLen > 0L) {
                                knownTotalBytes = maxOf(knownTotalBytes, resumeOffset + contentLen)
                            }
                        } else {
                            downloadedBytes = 0L
                            knownTotalBytes = contentLen
                        }

                        body.byteStream().use { input ->
                            BufferedOutputStream(FileOutputStream(tmpFile, isPartialAppend), 64 * 1024).use { output ->
                                val buf = ByteArray(64 * 1024)
                                var read: Int
                                while (input.read(buf).also { read = it } != -1) {
                                    coroutineContext.ensureActive()
                                    output.write(buf, 0, read)
                                    downloadedBytes += read
                                    if (downloadedBytes > MAX_STREAM_DOWNLOAD_BYTES) {
                                        throw java.io.IOException("Download exceeded maximum allowed file size")
                                    }
                                    val nowNs = System.nanoTime()
                                    if (nowNs - lastProgressEmitNs >= 100_000_000L) {
                                        lastProgressEmitNs = nowNs
                                        val elapsedSec = ((nowNs - startTimeNs) / 1_000_000_000f).coerceAtLeast(0.1f)
                                        val speedKbps = (downloadedBytes / 1024f) / elapsedSec
                                        onProgress(downloadedBytes, knownTotalBytes.coerceAtLeast(downloadedBytes), speedKbps)
                                    }
                                }
                                output.flush()
                            }
                        }
                        true
                    }
                    if (completedCleanly) break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ioEx: java.io.IOException) {
                    coroutineContext.ensureActive()
                    val cat = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyThrowable(ioEx)
                    val canResume = attempt == 0 &&
                        cat != com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INSUFFICIENT_STORAGE &&
                        downloadedBytes <= MAX_STREAM_DOWNLOAD_BYTES &&
                        tmpFile.exists() &&
                        tmpFile.length() >= 65_536L
                    if (canResume) {
                        Log.i(TAG, "Mid-stream interruption at ${tmpFile.length()} bytes for $safeLogUrl; attempting Range resume")
                        attempt++
                        continue
                    }
                    throw ioEx
                } finally {
                    cancelHandle?.dispose()
                }
                attempt++
            }

            if (downloadedBytes > 0L) {
                val elapsedSec = ((System.nanoTime() - startTimeNs) / 1_000_000_000f).coerceAtLeast(0.1f)
                val speedKbps = (downloadedBytes / 1024f) / elapsedSec
                onProgress(downloadedBytes, knownTotalBytes.coerceAtLeast(downloadedBytes), speedKbps)
            }

            if (!tmpFile.exists() || !isValidAudioFile(tmpFile)) {
                Log.w(TAG, "Stream validation failed (unsupported/corrupt container) for $safeLogUrl")
                return@withContext StreamDownloadAttemptResult(
                    success = false,
                    httpCode = lastHttpCode,
                    errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNSUPPORTED_FORMAT,
                    diagnosticMessage = "Downloaded audio stream failed container validation"
                )
            }
            if (outputFile.exists()) outputFile.delete()
            val moved = tmpFile.renameTo(outputFile) || run {
                tmpFile.copyTo(outputFile, overwrite = true)
                tmpFile.delete()
                true
            }
            if (moved && outputFile.exists() && isValidAudioFile(outputFile)) {
                StreamDownloadAttemptResult(
                    success = true,
                    file = outputFile,
                    httpCode = lastHttpCode,
                    errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE
                )
            } else {
                StreamDownloadAttemptResult(
                    success = false,
                    httpCode = lastHttpCode,
                    errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INSUFFICIENT_STORAGE,
                    diagnosticMessage = "Unable to commit validated audio stream to temporary file"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            coroutineContext.ensureActive()
            val cat = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyThrowable(t)
            val safeDiag = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.sanitizeDiagnosticMessage(t.message)
            Log.w(TAG, "Header-preserving transfer failed (${cat.code}) for $safeLogUrl: $safeDiag")
            StreamDownloadAttemptResult(
                success = false,
                errorCategory = cat,
                diagnosticMessage = safeDiag.ifBlank { cat.userMessage }
            )
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    suspend fun streamAndRecoverFullAudio(
        item: SearchResultItem,
        outputFile: File,
        onProgress: (Float, Float, Long, Long) -> Unit,
        isBackgroundPrefetch: Boolean = false,
        shouldPauseDownload: () -> Boolean = { false }
    ): Boolean = withContext(Dispatchers.IO) {
        val previousPriority = if (isBackgroundPrefetch) {
            runCatching {
                val cur = android.os.Process.getThreadPriority(android.os.Process.myTid())
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                cur
            }.getOrNull()
        } else null
        try {
            fun normalizeCandidates(raw: List<String>): List<String> = raw
                .map { url ->
                    val trimmed = url.trim()
                    if (trimmed.startsWith("http://", ignoreCase = true)) {
                        "https://" + trimmed.substring(7)
                    } else trimmed
                }
                .filter { it.startsWith("https://", ignoreCase = true) && MusicApiService.isSafeFullLengthUrl(it) }
                .distinct()

            suspend fun tryDownloadFromCandidates(candidates: List<String>): Boolean {
                for (targetUrl in candidates) {
                    coroutineContext.ensureActive()
                    if (isBackgroundPrefetch) {
                        var pauseLoops = 0
                        while (shouldPauseDownload() && pauseLoops < 80) {
                            coroutineContext.ensureActive()
                            kotlinx.coroutines.delay(120L)
                            pauseLoops++
                        }
                    }
                    val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
                    try {
                        if (tmpFile.exists()) tmpFile.delete()
                        val request = Request.Builder()
                            .url(targetUrl)
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                            .header("Accept", "*/*")
                            .build()

                        val call = httpClient.newCall(request)
                        val cancelHandle = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                            if (cause != null) {
                                runCatching { call.cancel() }
                            }
                        }
                        val success = try {
                            call.execute().use { response ->
                                if (!response.isSuccessful) {
                                    val safeUrl = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.redactUrlForLog(targetUrl)
                                    Log.w(TAG, "HTTP ${response.code} for candidate URL: $safeUrl")
                                    return@use false
                                }

                                val body = response.body ?: return@use false
                                val totalBytes = body.contentLength().coerceAtLeast(3_000_000L)
                                var downloadedBytes = 0L
                                var bytesSincePace = 0L
                                val startTimeNs = System.nanoTime()
                                var lastProgressEmitNs = 0L

                                body.byteStream().use { input ->
                                    BufferedOutputStream(FileOutputStream(tmpFile), 64 * 1024).use { output ->
                                        val buffer = ByteArray(if (isBackgroundPrefetch) 32 * 1024 else 64 * 1024)
                                        var read: Int
                                        while (input.read(buffer).also { read = it } != -1) {
                                            coroutineContext.ensureActive()
                                            output.write(buffer, 0, read)
                                            downloadedBytes += read
                                            bytesSincePace += read
                                            val nowNs = System.nanoTime()
                                            if (nowNs - lastProgressEmitNs >= 100_000_000L) {
                                                lastProgressEmitNs = nowNs
                                                val elapsedSec = ((nowNs - startTimeNs) / 1_000_000_000f).coerceAtLeast(0.1f)
                                                val speedKbps = (downloadedBytes / 1024f) / elapsedSec
                                                val progress = if (totalBytes > 0) {
                                                    (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 0.99f)
                                                } else 0.5f
                                                onProgress(progress, speedKbps, downloadedBytes, totalBytes)
                                            }

                                            // Playback-first cooperative pacing: yield network/flash I/O back to active playback & UI scrolling
                                            if (isBackgroundPrefetch && bytesSincePace >= 131_072L) {
                                                bytesSincePace = 0L
                                                var pauseLoops = 0
                                                while (shouldPauseDownload() && pauseLoops < 60) {
                                                    coroutineContext.ensureActive()
                                                    kotlinx.coroutines.delay(120L)
                                                    pauseLoops++
                                                }
                                                kotlinx.coroutines.delay(6L)
                                            }
                                        }
                                        output.flush()
                                    }
                                }

                                if (tmpFile.exists() && tmpFile.length() > 32_768L) {
                                    if (outputFile.exists()) outputFile.delete()
                                    val moved = tmpFile.renameTo(outputFile) || run {
                                        tmpFile.copyTo(outputFile, overwrite = true)
                                        tmpFile.delete()
                                        true
                                    }
                                    if (moved && outputFile.exists() && outputFile.length() > 32_768L) {
                                        onProgress(1f, 0f, downloadedBytes, downloadedBytes)
                                        true
                                    } else {
                                        false
                                    }
                                } else {
                                    false
                                }
                            }
                        } finally {
                            cancelHandle?.dispose()
                        }

                        if (success) {
                            return true
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (innerEx: Exception) {
                        coroutineContext.ensureActive()
                        val safeUrl = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.redactUrlForLog(targetUrl)
                        val safeErr = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.sanitizeDiagnosticMessage(innerEx.message)
                        Log.w(TAG, "Candidate stream download error for $safeUrl: $safeErr")
                    } finally {
                        if (tmpFile.exists()) tmpFile.delete()
                    }
                }
                return false
            }

            outputFile.parentFile?.mkdirs()

            // Phase 1: Try direct candidate URLs immediately without an extra network round-trip
            val directRaw = mutableListOf<String>()
            if (item.streamUrl.isNotBlank()) {
                item.streamUrl.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { url ->
                    directRaw.addAll(JioSaavnProvider.getFallbackCandidateUrls(url))
                }
            }
            val directCandidates = normalizeCandidates(directRaw)
            if (directCandidates.isNotEmpty() && tryDownloadFromCandidates(directCandidates)) {
                return@withContext true
            }

            // Phase 2: Resolve fresh full-length stream URLs if direct URLs were absent or failed
            if (item.title.isNotBlank()) {
                coroutineContext.ensureActive()
                val resolved = MusicApiService.resolveFullLengthStreamUrl(
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    artistId = item.artistId,
                    trackId = item.id,
                    isrc = item.isrc,
                    providerSource = item.provider
                )
                if (resolved.isNotBlank()) {
                    val fallbackRaw = mutableListOf<String>()
                    resolved.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { url ->
                        fallbackRaw.addAll(JioSaavnProvider.getFallbackCandidateUrls(url))
                    }
                    val triedSet = directCandidates.toHashSet()
                    val fallbackCandidates = normalizeCandidates(fallbackRaw).filter { it !in triedSet }
                    if (fallbackCandidates.isNotEmpty() && tryDownloadFromCandidates(fallbackCandidates)) {
                        return@withContext true
                    }
                }
            }

            Log.e(TAG, "No stream URL resolved or downloaded for ${item.title}")
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Download error for ${item.title}: ${e.message}", e)
            false
        } finally {
            if (previousPriority != null) {
                runCatching { android.os.Process.setThreadPriority(previousPriority) }
            }
        }
    }

    fun generateMelodicAudioMaster(
        destinationFile: File,
        title: String = "",
        artist: String = "",
        durationSeconds: Int = 1,
        sampleRate: Int = 44100,
        channels: Int = 2,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit = { _, _, _ -> }
    ): File {
        destinationFile.parentFile?.mkdirs()
        val safeSec = durationSeconds.coerceIn(1, 10)
        val totalFrames = sampleRate * safeSec
        val dataBytes = totalFrames * channels * 2
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1.toShort()) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * channels * 2)
        header.putShort((channels * 2).toShort())
        header.putShort(16.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)

        BufferedOutputStream(FileOutputStream(destinationFile), 32 * 1024).use { out ->
            out.write(header.array())
            val frameBuf = ByteArray(16 * 1024)
            var remaining = dataBytes
            var written = 0L
            while (remaining > 0) {
                val chunk = minOf(remaining, frameBuf.size)
                out.write(frameBuf, 0, chunk)
                remaining -= chunk
                written += chunk
                onProgress(written, dataBytes.toLong(), 1024f)
            }
            out.flush()
        }
        return destinationFile
    }
}

