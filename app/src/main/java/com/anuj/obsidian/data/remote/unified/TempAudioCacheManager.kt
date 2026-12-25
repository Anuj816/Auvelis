package com.anuj.obsidian.data.remote.unified

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Manages temporary audio cache inside `File(context.cacheDir, "TempMusic")` so playback
 * of extracted streams (especially yt-dlp audio) reuses validated cached files, protects
 * actively playing files from eviction, deduplicates concurrent downloads for the same track,
 * and cleans up abandoned temp artifacts safely without ever touching permanent user downloads.
 */
object TempAudioCacheManager {
    private const val TAG = "TempAudioCacheManager"
    private const val TEMP_DIR_NAME = "TempMusic"
    private const val PLAYBACK_STAGE_DIR_NAME = "ytdlp_playback_stage"
    private const val MAX_CACHE_BYTES = 250L * 1024L * 1024L // 250 MB
    private const val MAX_CACHE_FILES = 40
    private const val MAX_ENTRY_AGE_MS = 48L * 60L * 60L * 1000L
    const val DEFAULT_STALE_ARTIFACT_AGE_MS = 15L * 60L * 1000L // 15 minutes
    private const val MIN_VALID_AUDIO_BYTES = 24_576L
    private val KNOWN_EXTENSIONS = listOf("m4a", "flac", "mp3", "opus", "ogg", "webm", "wav")

    // commitToCache may also write container-detected extensions (aac/aiff/caf).
    private val PROBE_EXTENSIONS = KNOWN_EXTENSIONS + listOf("aac", "aiff", "caf")

    data class MediaProbeResult(
        val probed: Boolean,
        val hasAudioTrack: Boolean,
        val durationSeconds: Int,
        val mimeType: String = ""
    )

    @VisibleForTesting
    @Volatile
    internal var mediaProbeOverrideForTesting: ((File) -> MediaProbeResult)? = null

    @VisibleForTesting
    @Volatile
    internal var atomicMoveOverrideForTesting: ((File, File) -> Boolean?)? = null

    private class RefCountedMutex(
        val mutex: Mutex = Mutex(),
        var refCount: Int = 0
    )

    private val activePlaybackPath = AtomicReference<String?>(null)
    private val pinnedPathCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val activeWritePathCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val activeStageStemCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val keyMutexLock = Any()
    private val keyMutexes = HashMap<String, RefCountedMutex>()
    private val sha256ThreadLocal = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun getTempMusicDir(context: Context): File {
        return File(context.cacheDir, TEMP_DIR_NAME).apply { mkdirs() }
    }

    fun getPlaybackStageDir(context: Context): File {
        return File(context.cacheDir, PLAYBACK_STAGE_DIR_NAME).apply { mkdirs() }
    }

    private fun normalizeLocalFilePath(uriOrPath: String?): String? {
        val raw = uriOrPath?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val file = when {
            raw.startsWith("file:", ignoreCase = true) -> runCatching { File(URI(raw)) }.getOrNull()
                ?: File(raw.removePrefix("file://").removePrefix("file:"))
            raw.startsWith("/") -> File(raw)
            else -> return null
        }
        return runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
    }

    /**
     * Updates the currently playing file path so eviction and temp cleanup never delete
     * a temporary cache file actively open in Media3/ExoPlayer.
     */
    fun setActivePlaybackUri(uriOrPath: String?) {
        activePlaybackPath.set(normalizeLocalFilePath(uriOrPath))
    }

    fun acquirePlaybackPin(uriOrPath: String?): String? {
        val canonical = normalizeLocalFilePath(uriOrPath) ?: return null
        pinnedPathCounts.computeIfAbsent(canonical) { AtomicInteger(0) }.incrementAndGet()
        return canonical
    }

    fun releasePlaybackPin(uriOrPath: String?) {
        val canonical = normalizeLocalFilePath(uriOrPath) ?: return
        pinnedPathCounts[canonical]?.let { counter ->
            if (counter.decrementAndGet() <= 0) {
                pinnedPathCounts.remove(canonical, counter)
            }
        }
    }

    /**
     * Marks a file path as actively being written (e.g. staging copy during cache commit)
     * so concurrent cleanup or pruning never deletes it mid-write.
     */
    fun acquireActiveWrite(file: File): String {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        activeWritePathCounts.computeIfAbsent(canonical) { AtomicInteger(0) }.incrementAndGet()
        return canonical
    }

    fun releaseActiveWrite(file: File) {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        activeWritePathCounts[canonical]?.let { counter ->
            if (counter.decrementAndGet() <= 0) {
                activeWritePathCounts.remove(canonical, counter)
            }
        }
    }

    /**
     * Marks a staging filename stem (e.g. `play_<key>_<ts>`) as actively downloading/extracting
     * so `.part`, `.ytdl`, `.tmp`, or intermediate files created by `yt-dlp` under that stem are
     * protected from concurrent cleanup.
     */
    fun acquireActiveStageStem(stem: String) {
        if (stem.isBlank()) return
        activeStageStemCounts.computeIfAbsent(stem) { AtomicInteger(0) }.incrementAndGet()
    }

    fun releaseActiveStageStem(stem: String) {
        if (stem.isBlank()) return
        activeStageStemCounts[stem]?.let { counter ->
            if (counter.decrementAndGet() <= 0) {
                activeStageStemCounts.remove(stem, counter)
            }
        }
    }

    fun isFileProtected(file: File): Boolean {
        val activePath = activePlaybackPath.get()
        val hasPathProtections = activePath != null || pinnedPathCounts.isNotEmpty() || activeWritePathCounts.isNotEmpty()
        val hasStemProtections = activeStageStemCounts.isNotEmpty()
        if (!hasPathProtections && !hasStemProtections) return false

        if (hasStemProtections) {
            val fileName = file.name
            if (activeStageStemCounts.entries.any { (stem, count) ->
                    count.get() > 0 && fileName.startsWith(stem)
                }
            ) {
                return true
            }
        }
        if (!hasPathProtections) return false

        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (activePath == canonical) return true
        if ((pinnedPathCounts[canonical]?.get() ?: 0) > 0) return true
        if ((activeWritePathCounts[canonical]?.get() ?: 0) > 0) return true
        return false
    }

    private fun isPlaybackProtected(file: File): Boolean {
        val activePath = activePlaybackPath.get()
        if (activePath == null && pinnedPathCounts.isEmpty()) return false
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (activePath == canonical) return true
        return (pinnedPathCounts[canonical]?.get() ?: 0) > 0
    }

    private fun isTempOrPartialArtifact(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".part") ||
            lower.endsWith(".ytdl") ||
            lower.endsWith(".tmp") ||
            lower.contains(".staging") ||
            lower.contains(".bak_")
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        activePlaybackPath.set(null)
        pinnedPathCounts.clear()
        activeWritePathCounts.clear()
        activeStageStemCounts.clear()
        synchronized(keyMutexLock) {
            keyMutexes.clear()
        }
        mediaProbeOverrideForTesting = null
        atomicMoveOverrideForTesting = null
    }

    @VisibleForTesting
    internal fun activeSingleFlightLockCount(): Int = synchronized(keyMutexLock) {
        keyMutexes.size
    }

    /**
     * Serializes concurrent extraction/download attempts for the same [cacheKey] using a
     * reference-counted keyed mutex so a lock is never evicted while any caller holds or awaits
     * it, cancelled waiters release their reference cleanly, and idle entries are reclaimed.
     */
    suspend fun <T> withSingleFlight(cacheKey: String, block: suspend () -> T): T {
        if (cacheKey.isBlank()) return block()
        val entry = synchronized(keyMutexLock) {
            val existing = keyMutexes[cacheKey]
            if (existing != null) {
                existing.refCount++
                existing
            } else {
                RefCountedMutex(refCount = 1).also { keyMutexes[cacheKey] = it }
            }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            synchronized(keyMutexLock) {
                entry.refCount--
                if (entry.refCount <= 0 && keyMutexes[cacheKey] === entry) {
                    keyMutexes.remove(cacheKey)
                }
            }
        }
    }

    fun buildCacheKey(
        videoId: String = "",
        title: String = "",
        artist: String = "",
        qualityId: String = "hi_res_96",
        durationSeconds: Int = 0
    ): String {
        val raw = if (videoId.isNotBlank()) {
            "yt_${videoId.trim()}_${qualityId.trim().lowercase()}"
        } else {
            val core = UnifiedTrackNormalizer.normalizeCoreTitle(title)
            val art = UnifiedTrackNormalizer.normalizePrimaryArtist(artist)
            val dur = durationSeconds.coerceAtLeast(0)
            "trk_${core}_${art}_${dur}_${qualityId.trim().lowercase()}"
        }
        return sha256Short(raw)
    }

    private fun looksLikeTextErrorPayload(file: File): Boolean {
        return runCatching {
            val header = ByteArray(16)
            val bytesRead = file.inputStream().use { it.read(header) }
            if (bytesRead <= 0) return@runCatching true
            val trimmed = String(header, 0, bytesRead, Charsets.ISO_8859_1).trimStart()
            trimmed.startsWith("<") || trimmed.startsWith("{") || trimmed.startsWith("[")
        }.getOrDefault(true)
    }

    /**
     * Strictly validates a candidate cached audio file without relying on filename extensions:
     * 1) file existence & non-partial filename,
     * 2) minimum file size & rejection of HTML/XML/JSON error payloads,
     * 3) binary container magic-byte signature OR verified MediaMetadataRetriever audio probe
     *    (so unknown extensions are neither automatically valid nor automatically invalid),
     * 4) MediaMetadataRetriever audio-track & duration sanity checks where available.
     */
    fun validateCachedAudioFile(file: File, expectedDurationSec: Int = 0): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (isTempOrPartialArtifact(file.name)) return false
        if (file.length() < MIN_VALID_AUDIO_BYTES) return false
        val detectedByMagic = FlacStreamBufferManager.detectAudioContainerByMagicBytes(file)
        if (detectedByMagic == FlacStreamBufferManager.AudioContainerType.UNKNOWN && looksLikeTextErrorPayload(file)) {
            return false
        }
        val probe = probeAudioMetadata(file)

        if (probe.probed) {
            if (!probe.hasAudioTrack) {
                Log.w(TAG, "Rejecting cached file without audio track: ${file.name}")
                return false
            }
            if (probe.durationSeconds <= 0) {
                Log.w(TAG, "Rejecting cached file with zero probed duration: ${file.name}")
                return false
            }
            if (expectedDurationSec > 30) {
                val tolerance = (expectedDurationSec * 0.55).toInt().coerceAtLeast(20)
                if (abs(probe.durationSeconds - expectedDurationSec) > tolerance) {
                    Log.w(TAG, "Rejecting duration-mismatched cached file ${file.name} (${probe.durationSeconds}s vs expected ${expectedDurationSec}s)")
                    return false
                }
            }
            return true
        }

        // When MMR cannot probe (e.g., headless JVM), require recognized audio container magic bytes.
        return detectedByMagic != FlacStreamBufferManager.AudioContainerType.UNKNOWN
    }

    fun findReusableCachedFile(
        context: Context,
        cacheKey: String,
        expectedDurationSec: Int = 0
    ): File? {
        if (cacheKey.isBlank()) return null
        val dir = getTempMusicDir(context)
        val now = System.currentTimeMillis()
        // Fast path: committed files are named "$cacheKey.$ext" (see
        // commitToCache) — probe those names directly instead of listing +
        // stat-ing the whole TempMusic directory on every lookup (which
        // runs on every playback resolution). Full scan only on a probe miss.
        val probed = (listOf(File(dir, cacheKey)) + PROBE_EXTENSIONS.map { ext ->
            File(dir, "$cacheKey.$ext")
        }).filter { f ->
            f.isFile && !isTempOrPartialArtifact(f.name)
        }
        val matchingFiles = (probed.ifEmpty {
            dir.listFiles()
                ?.filter { f ->
                    f.isFile &&
                        !isTempOrPartialArtifact(f.name) &&
                        (f.name == cacheKey || f.name.startsWith("$cacheKey."))
                }
                .orEmpty()
        }).sortedByDescending { it.lastModified() }

        for (candidate in matchingFiles) {
            if ((now - candidate.lastModified()) > MAX_ENTRY_AGE_MS) {
                if (!isFileProtected(candidate)) {
                    runCatching { candidate.delete() }
                }
                continue
            }
            if (!validateCachedAudioFile(candidate, expectedDurationSec)) {
                if (!isFileProtected(candidate)) {
                    Log.w(TAG, "Deleting invalid/corrupt temp cache file: ${candidate.name}")
                    runCatching { candidate.delete() }
                }
                continue
            }
            runCatching { candidate.setLastModified(now) }
            return candidate
        }
        return null
    }

    /**
     * Promotes a validated [staging] file onto [target] atomically without ever overwriting
     * [target] in-place or destroying an existing valid [target] if promotion fails.
     */
    private fun promoteStagingAtomically(staging: File, target: File): Boolean {
        if (!staging.exists() || !staging.isFile || staging.length() < MIN_VALID_AUDIO_BYTES) {
            return false
        }
        if (target.exists() && isPlaybackProtected(target)) {
            return false
        }
        atomicMoveOverrideForTesting?.let { override ->
            override.invoke(staging, target)?.let { return it }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(
                    staging.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                return target.exists() && target.length() >= MIN_VALID_AUDIO_BYTES
            } catch (_: AtomicMoveNotSupportedException) {
                try {
                    Files.move(
                        staging.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    return target.exists() && target.length() >= MIN_VALID_AUDIO_BYTES
                } catch (e: Throwable) {
                    if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                    Log.w(TAG, "Files.move replacement failed for ${target.name}: ${e.message}")
                }
            } catch (e: Throwable) {
                if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                Log.w(TAG, "Atomic Files.move failed for ${target.name}: ${e.message}")
            }
        }

        // Safe non-NIO fallback: atomic rename when target doesn't exist, or backup-and-swap with rollback.
        if (!target.exists()) {
            return staging.renameTo(target) && target.exists()
        }
        val parentDir = target.parentFile ?: return false
        val backup = File(parentDir, "${target.name}.bak_${System.nanoTime()}")
        if (!target.renameTo(backup)) {
            return false
        }
        return if (staging.renameTo(target) && target.exists()) {
            runCatching { backup.delete() }
            true
        } else {
            // Roll back the original valid cache file if promotion failed
            runCatching { backup.renameTo(target) }
            false
        }
    }

    fun commitToCache(
        context: Context,
        sourceFile: File,
        cacheKey: String,
        preferredExt: String = "m4a",
        expectedDurationSec: Int = 0,
        alreadyValidated: Boolean = false,
        moveSource: Boolean = false
    ): File? {
        if (!alreadyValidated && !validateCachedAudioFile(sourceFile, expectedDurationSec)) {
            Log.w(TAG, "Refusing to commit invalid audio file to TempMusic: ${sourceFile.name}")
            return null
        }
        pruneIfNeeded(context)
        val dir = getTempMusicDir(context)
        val detected = FlacStreamBufferManager.detectAudioContainerByMagicBytes(sourceFile)
        val ext = when {
            detected != FlacStreamBufferManager.AudioContainerType.UNKNOWN -> detected.extension
            preferredExt.lowercase() in KNOWN_EXTENSIONS -> preferredExt.lowercase()
            else -> "m4a"
        }
        val target = File(dir, "$cacheKey.$ext")
        if (target.exists() && isPlaybackProtected(target)) {
            // Active playback is using this exact target file; avoid overwriting under ExoPlayer.
            return target
        }

        // Fast path: atomic same-directory move avoids copying multi-MB audio files twice on flash
        // while preserving any existing valid target if the atomic move cannot be performed.
        if (moveSource && sourceFile.parentFile?.let {
                runCatching { it.canonicalPath == dir.canonicalPath }.getOrDefault(false)
            } == true
        ) {
            acquireActiveWrite(target)
            try {
                if (target.exists() && isPlaybackProtected(target)) {
                    return target
                }
                if (promoteStagingAtomically(sourceFile, target)) {
                    runCatching { target.setLastModified(System.currentTimeMillis()) }
                    return target
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                Log.w(TAG, "Fast-path atomic move failed for ${target.name}: ${e.message}")
            } finally {
                releaseActiveWrite(target)
            }
        }

        val expectedSourceLen = sourceFile.length()
        val staging = File(dir, "${cacheKey}.${ext}.staging_${System.nanoTime()}")
        acquireActiveWrite(staging)
        acquireActiveWrite(target)
        return try {
            sourceFile.inputStream().use { input ->
                FileOutputStream(staging).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
            if (!staging.exists() || staging.length() != expectedSourceLen || staging.length() < MIN_VALID_AUDIO_BYTES) {
                Log.w(TAG, "Staging verification failed for ${target.name} (got ${staging.length()} vs expected $expectedSourceLen)")
                runCatching { staging.delete() }
                return null
            }
            if (target.exists() && isPlaybackProtected(target)) {
                runCatching { staging.delete() }
                return target
            }
            if (!promoteStagingAtomically(staging, target)) {
                Log.w(TAG, "Atomic promotion failed for ${target.name}; preserving any existing entry")
                runCatching { staging.delete() }
                return null
            }
            runCatching { target.setLastModified(System.currentTimeMillis()) }
            if (moveSource && sourceFile.exists() &&
                runCatching { sourceFile.canonicalPath != target.canonicalPath }.getOrDefault(true)
            ) {
                runCatching { sourceFile.delete() }
            }
            target
        } catch (ce: CancellationException) {
            runCatching { staging.delete() }
            throw ce
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            Log.w(TAG, "commitToCache failed: ${t.message}")
            runCatching { staging.delete() }
            null
        } finally {
            releaseActiveWrite(target)
            releaseActiveWrite(staging)
        }
    }

    /**
     * Cleans up genuinely abandoned partial/staging temp files older than [staleStageAgeMs]
     * without touching fresh in-progress downloads, protected active playback/write files,
     * or permanent user downloads.
     */
    fun cleanupAbandonedTempFiles(
        context: Context,
        staleStageAgeMs: Long = DEFAULT_STALE_ARTIFACT_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val minAgeMs = staleStageAgeMs.coerceAtLeast(1L)
        val tempDir = getTempMusicDir(context)
        tempDir.listFiles()?.forEach { f ->
            if (!f.isFile || !isTempOrPartialArtifact(f.name) || isFileProtected(f)) return@forEach
            val ageMs = nowMs - f.lastModified()
            if (ageMs >= minAgeMs) {
                runCatching { f.delete() }
            }
        }

        val stageDir = getPlaybackStageDir(context)
        stageDir.listFiles()?.forEach { f ->
            if (!f.isFile || isFileProtected(f)) return@forEach
            val ageMs = nowMs - f.lastModified()
            if (ageMs >= minAgeMs) {
                runCatching { f.delete() }
            }
        }
    }

    /**
     * Resolves device-adaptive temporary audio cache limits based on hardware tier (RAM/CPU/Power Saver)
     * and available flash storage so low-RAM / low-storage devices stay lean while flagship devices
     * maximize instant replay cache hits.
     */
    fun resolveAdaptiveCacheLimits(context: Context): Pair<Long, Int> {
        val tier = runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(context)
        }.getOrDefault(com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED)
        val availBytes = runCatching {
            val dir = getTempMusicDir(context)
            android.os.StatFs(dir.absolutePath).availableBytes
        }.getOrDefault(2L * 1024L * 1024L * 1024L)

        if (availBytes < 512L * 1024L * 1024L) {
            return (64L * 1024L * 1024L) to 12
        }
        return when (tier) {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO -> (80L * 1024L * 1024L) to 16
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> (140L * 1024L * 1024L) to 24
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED -> MAX_CACHE_BYTES to MAX_CACHE_FILES
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.HIGH -> {
                if (availBytes >= 2L * 1024L * 1024L * 1024L) {
                    (320L * 1024L * 1024L) to 50
                } else {
                    MAX_CACHE_BYTES to MAX_CACHE_FILES
                }
            }
        }
    }

    @Volatile
    private var lastAdaptivePruneElapsedMs: Long = -1L

    fun pruneIfNeeded(
        context: Context,
        maxBytes: Long = -1L,
        maxFiles: Int = -1,
        stalePartialAgeMs: Long = DEFAULT_STALE_ARTIFACT_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val dir = getTempMusicDir(context)
        if (!dir.exists()) return
        // Throttle adaptive prunes (the per-commit path in commitToCache):
        // a full scan+sort of TempMusic on every commit is wasted IO when
        // one ran seconds ago. Limits are soft, so a <=60s overshoot is
        // harmless. Explicit-limit calls (tests/manual) always run.
        if (maxBytes <= 0L || maxFiles <= 0) {
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val lastPrune = lastAdaptivePruneElapsedMs
            if (lastPrune >= 0L && nowElapsed - lastPrune < 60_000L) return
            lastAdaptivePruneElapsedMs = nowElapsed
        }
        val (adaptiveBytes, adaptiveFiles) = if (maxBytes <= 0L || maxFiles <= 0) {
            resolveAdaptiveCacheLimits(context)
        } else {
            maxBytes to maxFiles
        }
        val effectiveMaxBytes = if (maxBytes > 0L) maxBytes else adaptiveBytes
        val effectiveMaxFiles = if (maxFiles > 0) maxFiles else adaptiveFiles
        val minPartialAgeMs = stalePartialAgeMs.coerceAtLeast(1L)
        val files = dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.lastModified() }
            ?.toMutableList()
            ?: return

        // Remove expired entries and genuinely stale partial/corrupt files (never deleting fresh in-progress writes or active playback)
        val it = files.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (isFileProtected(f)) continue
            val age = nowMs - f.lastModified()
            val isPartial = isTempOrPartialArtifact(f.name)
            val shouldDelete = when {
                isPartial -> age >= minPartialAgeMs
                age > MAX_ENTRY_AGE_MS -> true
                f.length() < MIN_VALID_AUDIO_BYTES && age >= minPartialAgeMs -> true
                else -> false
            }
            if (shouldDelete) {
                runCatching { f.delete() }
                it.remove()
            }
        }

        var totalBytes = files.sumOf { it.length() }
        var idx = 0
        while (idx < files.size && (totalBytes > effectiveMaxBytes || files.size > effectiveMaxFiles)) {
            val candidate = files[idx]
            val candidateAge = nowMs - candidate.lastModified()
            val isFreshPartial = isTempOrPartialArtifact(candidate.name) && candidateAge < minPartialAgeMs
            if (isFileProtected(candidate) || isFreshPartial) {
                idx++
                continue
            }
            files.removeAt(idx)
            totalBytes -= candidate.length()
            runCatching { candidate.delete() }
        }
    }

    fun clearKey(context: Context, cacheKey: String) {
        if (cacheKey.isBlank()) return
        val dir = getTempMusicDir(context)
        dir.listFiles()?.forEach { candidate ->
            if (!candidate.isFile) return@forEach
            if (candidate.name == cacheKey || candidate.name.startsWith("$cacheKey.")) {
                if (!isFileProtected(candidate)) {
                    runCatching { candidate.delete() }
                }
            }
        }
    }

    internal fun probeAudioMetadata(file: File): MediaProbeResult {
        mediaProbeOverrideForTesting?.let { override ->
            return override(file)
        }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudioRaw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            val mime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            val hasAudio = when {
                hasAudioRaw != null -> hasAudioRaw.equals("yes", ignoreCase = true) || hasAudioRaw == "1"
                mime.startsWith("audio/", ignoreCase = true) -> true
                durationMs > 0L -> true
                else -> false
            }
            // In JVM/Robolectric without native Stagefright codecs, MMR yields all-null metadata.
            val gotAnyMetadata = durationMs > 0L || hasAudioRaw != null || mime.isNotBlank()
            MediaProbeResult(
                probed = gotAnyMetadata,
                hasAudioTrack = hasAudio,
                durationSeconds = if (durationMs > 0L) (durationMs / 1000L).toInt() else 0,
                mimeType = mime
            )
        } catch (_: Throwable) {
            MediaProbeResult(probed = false, hasAudioTrack = false, durationSeconds = 0)
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun sha256Short(input: String): String {
        val md = sha256ThreadLocal.get() ?: MessageDigest.getInstance("SHA-256")
        md.reset()
        val digest = md.digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(32)
        for (i in 0 until 16) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
