package com.anuj.obsidian.util

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.documentfile.provider.DocumentFile
import coil.Coil
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.ui.util.ArtworkPaletteCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Data class representing real-time storage metrics for the cleanup tool.
 */
data class StorageCleanupStats(
    val cachedArtworkBytes: Long = 0L,
    val downloadTempBytes: Long = 0L,
    val downloadedAudioBytes: Long = 0L,
    val totalAppCacheBytes: Long = 0L,
    val maxArtworkLimitBytes: Long = 500L * 1024L * 1024L, // 500 MB
    val isAutoResetActive: Boolean = true,
    val lastAutoResetTimestamp: Long = 0L,
    val autoResetCount: Int = 0
) {
    val totalRecoverableBytes: Long get() = cachedArtworkBytes + downloadTempBytes
    val artworkUsageRatio: Float get() = if (maxArtworkLimitBytes > 0) {
        (cachedArtworkBytes.toFloat() / maxArtworkLimitBytes).coerceIn(0f, 1f)
    } else 0f

    val cachedArtworkFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(cachedArtworkBytes)
    val downloadTempFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(downloadTempBytes)
    val totalRecoverableFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(totalRecoverableBytes)
    val downloadedAudioFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(downloadedAudioBytes)
    val totalAppCacheFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(totalAppCacheBytes)
    val maxArtworkLimitFormatted: String get() = ObsidianStorageCleanupManager.formatBytes(maxArtworkLimitBytes)
}

/**
 * Detailed outcome of the most recent cleanup operation so traversal failures and failed deletions
 * are tracked accurately rather than misreported as complete cleanup.
 */
data class StorageCleanupOutcome(
    val operation: String,
    val freedBytes: Long,
    val traversalErrors: Int = 0,
    val failedDeletions: Int = 0
) {
    val completedCleanly: Boolean get() = traversalErrors == 0 && failedDeletions == 0
}

/**
 * Storage Cleanup Manager:
 * Handles clearing cached album art, download manager temp files (.downloading, buffers, TempMusic),
 * and enforces auto cache reset when online songs artwork reaches the 500 MB limit.
 */
object ObsidianStorageCleanupManager {

    private const val TAG = "StorageCleanup"
    const val MAX_ONLINE_ARTWORK_CACHE_BYTES = 500L * 1024L * 1024L // 500 MB

    private val _lastAutoResetTime = MutableStateFlow<Long>(0L)
    val lastAutoResetTime: StateFlow<Long> = _lastAutoResetTime.asStateFlow()

    private val _autoResetCount = MutableStateFlow<Int>(0)
    val autoResetCount: StateFlow<Int> = _autoResetCount.asStateFlow()

    private val _latestCleanupNotification = MutableStateFlow<String?>(null)
    val latestCleanupNotification: StateFlow<String?> = _latestCleanupNotification.asStateFlow()

    private val _lastCleanupOutcome = MutableStateFlow<StorageCleanupOutcome?>(null)
    val lastCleanupOutcome: StateFlow<StorageCleanupOutcome?> = _lastCleanupOutcome.asStateFlow()

    // Serializes automatic and forced cache-limit resets so forced resets never race destructively
    // with an already-running cleanup.
    private val cleanupExecutionMutex = Mutex()
    private const val ACTIVE_TAG_EXTRACT_PROTECT_MS = 120_000L

    @VisibleForTesting
    @Volatile
    internal var fileDeleteHookForTesting: ((File) -> Boolean?)? = null

    @VisibleForTesting
    @Volatile
    internal var listFilesHookForTesting: ((File) -> Array<File>?)? = null

    @VisibleForTesting
    @Volatile
    internal var beforeCleanupStepHookForTesting: (suspend () -> Unit)? = null

    private fun rethrowIfFatalOrCancelled(t: Throwable) {
        if (t is CancellationException || t is VirtualMachineError || t is LinkageError) {
            throw t
        }
    }

    private fun deleteFileVerified(file: File): Pair<Long, Boolean> {
        val len = runCatching { file.length() }.getOrDefault(0L)
        val deleted = try {
            val hook = fileDeleteHookForTesting
            val hookResult = hook?.invoke(file)
            hookResult ?: file.delete()
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            false
        }
        return if (deleted) {
            len to true
        } else {
            0L to !file.exists()
        }
    }

    private fun listDirChildren(dir: File): Array<File>? {
        listFilesHookForTesting?.let { hook ->
            return hook.invoke(dir)
        }
        return dir.listFiles()
    }

    private fun isProtectedActiveExtractionTemp(file: File): Boolean {
        val path = file.absolutePath
        if (!path.contains("obsidian_tag_extract") && !path.contains("obsidian_tag_work")) {
            return false
        }
        val ageMs = System.currentTimeMillis() - file.lastModified()
        return ageMs in 0L..ACTIVE_TAG_EXTRACT_PROTECT_MS
    }

    /**
     * Authoritative guard protecting active temporary artifacts across all cleanup entry points:
     * - Active metadata tagger scratch files (`obsidian_tag_extract` / `obsidian_tag_work`)
     * - Active playback / write / stage files tracked by [TempAudioCacheManager]
     * - Active permanent download staging files (`obsidian_dl_<taskId>_<ts>.<ext>`) tracked by
     *   [ProgressiveDownloadSessionRegistry] while in DOWNLOADING or AVAILABLE_FOR_PLAYBACK states.
     */
    internal fun isProtectedActiveFile(file: File): Boolean {
        return isProtectedActiveExtractionTemp(file) ||
            com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.isFileProtected(file) ||
            com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry.isFileProtected(file)
    }

    private fun isManagedMedia3Cache(context: Context, file: File): Boolean {
        return com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.isManagedCacheFile(context, file)
    }

    private fun isManagedMedia3CacheDir(context: Context, dir: File): Boolean {
        return com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.isManagedCacheDirectory(context, dir)
    }

    fun dismissNotification() {
        _latestCleanupNotification.value = null
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${formatFixed(kb, 1)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${formatFixed(mb, 1)} MB"
        val gb = mb / 1024.0
        return "${formatFixed(gb, 2)} GB"
    }

    /**
     * Calculates storage breakdown metrics for settings screen.
     */
    suspend fun getStorageStats(context: Context, settings: AppSettings): StorageCleanupStats = withContext(Dispatchers.IO) {
        try {
            currentCoroutineContext().ensureActive()
            // 1. Cached Album Art (Coil disk cache + DirectArtCache + image_cache)
            val artDirs = listOf(
                File(context.cacheDir, "obsidian_art_cache"),
                File(context.cacheDir, "DirectArtCache"),
                File(context.cacheDir, "image_cache"),
                context.externalCacheDir?.let { File(it, "obsidian_art_cache") },
                context.externalCacheDir?.let { File(it, "DirectArtCache") }
            ).filterNotNull()

            var artBytes = 0L
            for (dir in artDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    dir.walkTopDown().onFail { failed, ex ->
                        Log.w(TAG, "Stats artwork traversal failed at ${failed.path}: ${ex.message}")
                    }.forEach { f ->
                        if (f.isFile) artBytes += f.length()
                    }
                }
            }

            // 2. Download Manager Temp Files (.downloading, TempMusic, StreamMasterBuffer, stream_cache)
            var tempBytes = 0L
            val tempDirs = listOf(
                File(context.cacheDir, "TempMusic"),
                File(context.cacheDir, "StreamMasterBuffer"),
                File(context.cacheDir, "stream_cache"),
                context.externalCacheDir?.let { File(it, "TempMusic") }
            ).filterNotNull()

            for (dir in tempDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    dir.walkTopDown().onFail { failed, ex ->
                        Log.w(TAG, "Stats temp traversal failed at ${failed.path}: ${ex.message}")
                    }.forEach { f ->
                        if (f.isFile) tempBytes += f.length()
                    }
                }
            }

            // Scan download folders for orphaned .downloading or .tmp files
            val downloadDirs = mutableListOf<File>()
            if (settings.storagePath.isNotBlank()) {
                downloadDirs.add(File(settings.storagePath))
            }
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { downloadDirs.add(it) }
            File(context.filesDir, "Music").let { downloadDirs.add(it) }

            val tempExtensions = setOf("downloading", "tmp", "temp", "part", "crdownload")
            for (dir in downloadDirs.distinct()) {
                currentCoroutineContext().ensureActive()
                if (dir.exists() && dir.isDirectory) {
                    listDirChildren(dir)?.forEach { file ->
                        if (file.isFile) {
                            val nameLower = file.name.lowercase()
                            val ext = file.extension.lowercase()
                            if (tempExtensions.contains(ext) || nameLower.contains(".downloading")) {
                                tempBytes += file.length()
                            }
                        }
                    }
                }
            }

            // SAF custom folder check
            val customUri = settings.customDownloadFolderUri
            if (!customUri.isNullOrBlank()) {
                try {
                    val parsedUri = Uri.parse(customUri)
                    val doc = DocumentFile.fromTreeUri(context, parsedUri)
                    if (doc != null && doc.exists()) {
                        doc.listFiles().forEach { child ->
                            if (child.isFile) {
                                val nameLower = (child.name ?: "").lowercase()
                                val ext = nameLower.substringAfterLast('.', "")
                                if (tempExtensions.contains(ext) || nameLower.contains(".downloading")) {
                                    tempBytes += child.length()
                                }
                            }
                        }
                    }
                } catch (e: SecurityException) {
                    Log.w("ObsidianStorageCleanupManager", "Permission to custom download folder revoked: ${e.message}")
                } catch (e: Throwable) {
                    rethrowIfFatalOrCancelled(e)
                    ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.safTempScan")
                }
            }

            // 3. Downloaded Audio Tracks
            var audioBytes = 0L
            val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus")
            for (dir in downloadDirs.distinct()) {
                currentCoroutineContext().ensureActive()
                if (dir.exists() && dir.isDirectory) {
                    listDirChildren(dir)?.forEach { file ->
                        if (file.isFile && audioExtensions.contains(file.extension.lowercase())) {
                            audioBytes += file.length()
                        }
                    }
                }
            }

            // 4. Total App Cache
            var totalCache = 0L
            context.cacheDir?.walkTopDown()?.onFail { failed, ex ->
                Log.w(TAG, "Stats cache traversal failed at ${failed.path}: ${ex.message}")
            }?.forEach { if (it.isFile) totalCache += it.length() }

            StorageCleanupStats(
                cachedArtworkBytes = artBytes,
                downloadTempBytes = tempBytes,
                downloadedAudioBytes = audioBytes,
                totalAppCacheBytes = totalCache,
                maxArtworkLimitBytes = MAX_ONLINE_ARTWORK_CACHE_BYTES,
                isAutoResetActive = true,
                lastAutoResetTimestamp = _lastAutoResetTime.value,
                autoResetCount = _autoResetCount.value
            )
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.getStorageStats")
            StorageCleanupStats()
        }
    }

    /**
     * Clears all cached album art (Coil disk/memory cache, DirectArtCache, and palette cache).
     * Returns total bytes actually freed (counted only after verified deletion).
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearCachedAlbumArt(context: Context): Long = withContext(Dispatchers.IO) {
        val outcome = clearCachedAlbumArtInternal(context)
        _lastCleanupOutcome.value = outcome
        outcome.freedBytes
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private suspend fun clearCachedAlbumArtInternal(context: Context): StorageCleanupOutcome {
        var freedBytes = 0L
        var traversalErrors = 0
        var failedDeletions = 0
        try {
            currentCoroutineContext().ensureActive()
            beforeCleanupStepHookForTesting?.invoke()

            // 1. Clear Coil Disk & Memory Caches
            try {
                val imageLoader = Coil.imageLoader(context)
                imageLoader.diskCache?.clear()
                imageLoader.memoryCache?.clear()
            } catch (e: Throwable) {
                rethrowIfFatalOrCancelled(e)
                failedDeletions++
                ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearCoil")
            }

            // 2. Clear Palette in-memory cache
            ArtworkPaletteCache.clear()

            // 3. Clear direct art directories
            val artDirs = listOf(
                File(context.cacheDir, "obsidian_art_cache"),
                File(context.cacheDir, "DirectArtCache"),
                File(context.cacheDir, "image_cache"),
                context.externalCacheDir?.let { File(it, "obsidian_art_cache") },
                context.externalCacheDir?.let { File(it, "DirectArtCache") }
            ).filterNotNull()

            for (dir in artDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    if (dir.isDirectory && listDirChildren(dir) == null) {
                        traversalErrors++
                        Log.w(TAG, "Unable to list artwork directory: ${dir.path}")
                        continue
                    }
                    dir.walkBottomUp()
                        .onFail { failed, ex ->
                            traversalErrors++
                            Log.w(TAG, "Artwork traversal failed at ${failed.path}: ${ex.message}")
                        }
                        .forEach { f ->
                            currentCoroutineContext().ensureActive()
                            if (f.isFile) {
                                val (freed, ok) = deleteFileVerified(f)
                                freedBytes += freed
                                if (!ok) failedDeletions++
                            } else if (f.isDirectory && f != dir) {
                                runCatching { f.delete() }
                            }
                        }
                    if (failedDeletions == 0 && traversalErrors == 0) {
                        runCatching {
                            dir.delete()
                            dir.mkdirs()
                        }
                    }
                }
            }

            val summary = if (traversalErrors == 0 && failedDeletions == 0) {
                "StorageCleanup: Cleared cached album art (${formatBytes(freedBytes)} freed)"
            } else {
                "StorageCleanup: Partially cleared cached album art (${formatBytes(freedBytes)} freed; " +
                    "$traversalErrors traversal errors, $failedDeletions failed deletions)"
            }
            ObsidianCrashLogger.logMessage(summary)
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            traversalErrors++
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearCachedAlbumArt")
        }
        return StorageCleanupOutcome(
            operation = "clearCachedAlbumArt",
            freedBytes = freedBytes,
            traversalErrors = traversalErrors,
            failedDeletions = failedDeletions
        )
    }

    /**
     * Clears download manager temporary files (.downloading, buffers, TempMusic chunks).
     * Returns total bytes actually freed (counted only after verified deletion).
     */
    suspend fun clearDownloadTempFiles(context: Context, settings: AppSettings): Long = withContext(Dispatchers.IO) {
        val outcome = clearDownloadTempFilesInternal(context, settings)
        _lastCleanupOutcome.value = outcome
        outcome.freedBytes
    }

    private suspend fun clearDownloadTempFilesInternal(context: Context, settings: AppSettings): StorageCleanupOutcome {
        var freedBytes = 0L
        var traversalErrors = 0
        var failedDeletions = 0
        try {
            currentCoroutineContext().ensureActive()
            beforeCleanupStepHookForTesting?.invoke()

            // 1. Clear TempMusic & Buffer dirs
            val tempDirs = listOf(
                File(context.cacheDir, "TempMusic"),
                File(context.cacheDir, "ytdlp_playback_stage"),
                File(context.cacheDir, "StreamMasterBuffer"),
                File(context.cacheDir, "stream_cache"),
                context.externalCacheDir?.let { File(it, "TempMusic") }
            ).filterNotNull()

            for (dir in tempDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    if (dir.isDirectory && listDirChildren(dir) == null) {
                        traversalErrors++
                        Log.w(TAG, "Unable to list temp directory: ${dir.path}")
                        continue
                    }
                    var keptProtected = false
                    var dirHadErrors = false
                    dir.walkBottomUp()
                        .onFail { failed, ex ->
                            traversalErrors++
                            dirHadErrors = true
                            Log.w(TAG, "Temp traversal failed at ${failed.path}: ${ex.message}")
                        }
                        .forEach { f ->
                            currentCoroutineContext().ensureActive()
                            if (f.isFile) {
                                if (isProtectedActiveFile(f) || isManagedMedia3Cache(context, f)) {
                                    keptProtected = true
                                } else {
                                    val (freed, ok) = deleteFileVerified(f)
                                    freedBytes += freed
                                    if (!ok) {
                                        failedDeletions++
                                        dirHadErrors = true
                                    }
                                }
                            } else if (f.isDirectory && f != dir) {
                                runCatching { f.delete() }
                            }
                        }
                    if (!keptProtected && !dirHadErrors) {
                        runCatching {
                            dir.delete()
                            dir.mkdirs()
                        }
                    }
                }
            }

            // 1b. Clean abandoned download staging files (`obsidian_dl_*`) in app cacheDir while strictly
            // protecting any canonical path currently owned by an active ProgressiveDownloadSession.
            val cacheRoot = context.cacheDir
            if (cacheRoot != null && cacheRoot.exists()) {
                val rootChildren = listDirChildren(cacheRoot)
                if (rootChildren == null) {
                    traversalErrors++
                    Log.w(TAG, "Unable to list root cache directory: ${cacheRoot.path}")
                } else {
                    for (file in rootChildren) {
                        currentCoroutineContext().ensureActive()
                        if (file.isFile &&
                            file.name.startsWith("obsidian_dl_") &&
                            !isProtectedActiveFile(file) &&
                            !isManagedMedia3Cache(context, file)
                        ) {
                            val (freed, ok) = deleteFileVerified(file)
                            freedBytes += freed
                            if (!ok) failedDeletions++
                        }
                    }
                }
            }

            // 2. Clean temporary files in destination folders
            val targetDirs = mutableListOf<File>()
            if (settings.storagePath.isNotBlank()) {
                targetDirs.add(File(settings.storagePath))
            }
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { targetDirs.add(it) }
            File(context.filesDir, "Music").let { targetDirs.add(it) }

            val tempExtensions = setOf("downloading", "tmp", "temp", "part", "crdownload")
            for (dir in targetDirs.distinct()) {
                currentCoroutineContext().ensureActive()
                if (dir.exists() && dir.isDirectory) {
                    val children = listDirChildren(dir)
                    if (children == null) {
                        traversalErrors++
                        Log.w(TAG, "Unable to list download folder: ${dir.path}")
                        continue
                    }
                    for (file in children) {
                        currentCoroutineContext().ensureActive()
                        if (file.isFile && !isProtectedActiveFile(file)) {
                            val nameLower = file.name.lowercase()
                            val ext = file.extension.lowercase()
                            if (tempExtensions.contains(ext) || nameLower.contains(".downloading")) {
                                val (freed, ok) = deleteFileVerified(file)
                                freedBytes += freed
                                if (!ok) failedDeletions++
                            }
                        }
                    }
                }
            }

            // 3. Clear SAF document files if available (counting bytes ONLY when child.delete() succeeds)
            val customUri = settings.customDownloadFolderUri
            if (!customUri.isNullOrBlank()) {
                try {
                    val parsedUri = Uri.parse(customUri)
                    val doc = DocumentFile.fromTreeUri(context, parsedUri)
                    if (doc != null && doc.exists()) {
                        for (child in doc.listFiles()) {
                            currentCoroutineContext().ensureActive()
                            if (child.isFile) {
                                val nameLower = (child.name ?: "").lowercase()
                                val ext = nameLower.substringAfterLast('.', "")
                                if (tempExtensions.contains(ext) || nameLower.contains(".downloading")) {
                                    val len = runCatching { child.length() }.getOrDefault(0L)
                                    val deleted = try {
                                        child.delete()
                                    } catch (e: Throwable) {
                                        rethrowIfFatalOrCancelled(e)
                                        false
                                    }
                                    if (deleted) {
                                        freedBytes += len
                                    } else {
                                        failedDeletions++
                                    }
                                }
                            }
                        }
                    }
                } catch (e: SecurityException) {
                    traversalErrors++
                    Log.w("ObsidianStorageCleanupManager", "Permission to custom download folder revoked: ${e.message}")
                } catch (e: Throwable) {
                    rethrowIfFatalOrCancelled(e)
                    traversalErrors++
                    ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearSafTemp")
                }
            }

            val summary = if (traversalErrors == 0 && failedDeletions == 0) {
                "StorageCleanup: Cleared download temp files (${formatBytes(freedBytes)} freed)"
            } else {
                "StorageCleanup: Partially cleared download temp files (${formatBytes(freedBytes)} freed; " +
                    "$traversalErrors traversal errors, $failedDeletions failed deletions)"
            }
            ObsidianCrashLogger.logMessage(summary)
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            traversalErrors++
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearDownloadTempFiles")
        }
        return StorageCleanupOutcome(
            operation = "clearDownloadTempFiles",
            freedBytes = freedBytes,
            traversalErrors = traversalErrors,
            failedDeletions = failedDeletions
        )
    }

    /**
     * Quick clean: clears both cached album art and download manager temp files in one operation.
     */
    suspend fun clearAllTemporarySpace(context: Context, settings: AppSettings): Pair<Long, Long> {
        val artFreed = clearCachedAlbumArt(context)
        val tempFreed = clearDownloadTempFiles(context, settings)
        return Pair(artFreed, tempFreed)
    }

    /**
     * Clears general app cache (files in cacheDir, externalCacheDir, codeCacheDir), while strictly:
     * - Excluding Media3's managed `exo_media_cache` directory and its database files (managed by
     *   Media3's 512 MB LRU evictor and coordinated lifecycle reset).
     * - Protecting active permanent downloads (`ProgressiveDownloadSessionRegistry`), active playback
     *   caches (`TempAudioCacheManager`), and active tag-extraction temp files.
     *
     * Returns total bytes actually freed (counted only after verified deletion).
     */
    suspend fun clearGeneralCache(context: Context): Long = withContext(Dispatchers.IO) {
        val outcome = clearGeneralCacheInternal(context, includeAlbumArt = true)
        _lastCleanupOutcome.value = outcome
        outcome.freedBytes
    }

    private suspend fun clearGeneralCacheInternal(
        context: Context,
        includeAlbumArt: Boolean
    ): StorageCleanupOutcome {
        var freedBytes = 0L
        var traversalErrors = 0
        var failedDeletions = 0
        try {
            currentCoroutineContext().ensureActive()
            if (includeAlbumArt) {
                val artOutcome = clearCachedAlbumArtInternal(context)
                freedBytes += artOutcome.freedBytes
                traversalErrors += artOutcome.traversalErrors
                failedDeletions += artOutcome.failedDeletions
            }
            beforeCleanupStepHookForTesting?.invoke()

            val cacheDirs = listOf(context.cacheDir, context.externalCacheDir, context.codeCacheDir).filterNotNull()
            for (dir in cacheDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    if (dir.isDirectory && listDirChildren(dir) == null) {
                        traversalErrors++
                        Log.w(TAG, "Unable to list cache directory: ${dir.path}")
                        continue
                    }
                    dir.walkTopDown()
                        .onEnter { subDir -> !isManagedMedia3CacheDir(context, subDir) }
                        .onFail { failed, ex ->
                            traversalErrors++
                            Log.w(TAG, "General cache traversal failed at ${failed.path}: ${ex.message}")
                        }
                        .forEach { f ->
                            currentCoroutineContext().ensureActive()
                            if (f.isFile &&
                                !isManagedMedia3Cache(context, f) &&
                                !isProtectedActiveFile(f)
                            ) {
                                val (freed, ok) = deleteFileVerified(f)
                                freedBytes += freed
                                if (!ok) failedDeletions++
                            }
                        }
                }
            }
            val summary = if (traversalErrors == 0 && failedDeletions == 0) {
                "StorageCleanup: Cleared general cache (${formatBytes(freedBytes)} freed)"
            } else {
                "StorageCleanup: Partially cleared general cache (${formatBytes(freedBytes)} freed; " +
                    "$traversalErrors traversal errors, $failedDeletions failed deletions)"
            }
            ObsidianCrashLogger.logMessage(summary)
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            traversalErrors++
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearGeneralCache")
        }
        return StorageCleanupOutcome(
            operation = "clearGeneralCache",
            freedBytes = freedBytes,
            traversalErrors = traversalErrors,
            failedDeletions = failedDeletions
        )
    }

    /**
     * Deletes all downloaded audio tracks from app storage directories and custom download paths.
     * Returns total bytes actually freed (counted only after verified deletion).
     */
    suspend fun clearDownloadedTracks(context: Context, settings: AppSettings): Long = withContext(Dispatchers.IO) {
        var freedBytes = 0L
        var traversalErrors = 0
        var failedDeletions = 0
        try {
            currentCoroutineContext().ensureActive()
            beforeCleanupStepHookForTesting?.invoke()

            val downloadDirs = mutableListOf<File>()
            if (settings.storagePath.isNotBlank()) {
                val p = if (settings.storagePath.startsWith("file://")) settings.storagePath.substring(7) else settings.storagePath
                downloadDirs.add(File(p))
            }
            val publicMusicRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            if (publicMusicRoot != null) {
                downloadDirs.add(File(publicMusicRoot, "Auvelis"))
                downloadDirs.add(File(publicMusicRoot, "Obsidian"))
                try {
                    publicMusicRoot.listFiles()?.filter {
                        it.isDirectory && (
                            it.name.startsWith("auvelis", ignoreCase = true) ||
                                it.name.startsWith("obsidian", ignoreCase = true)
                            )
                    }?.forEach { downloadDirs.add(it) }
                } catch (e: Throwable) {
                    rethrowIfFatalOrCancelled(e)
                    Log.d(TAG, "Public music root scan skipped: ${e.message}")
                }
            }
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { downloadDirs.add(it) }
            File(context.filesDir, "Music").let { downloadDirs.add(it) }
            File(context.cacheDir, "TempMusic").let { downloadDirs.add(it) }

            val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "lrc")
            suspend fun deleteRecursively(dir: File) {
                currentCoroutineContext().ensureActive()
                if (!dir.exists() || !dir.isDirectory) return
                val children = listDirChildren(dir)
                if (children == null) {
                    traversalErrors++
                    Log.w(TAG, "Unable to list downloaded tracks folder: ${dir.path}")
                    return
                }
                for (file in children) {
                    currentCoroutineContext().ensureActive()
                    if (file.isDirectory) {
                        deleteRecursively(file)
                    } else if (file.isFile &&
                        audioExtensions.contains(file.extension.lowercase()) &&
                        !isProtectedActiveFile(file) &&
                        !isManagedMedia3Cache(context, file)
                    ) {
                        val (freed, ok) = deleteFileVerified(file)
                        freedBytes += freed
                        if (!ok) failedDeletions++
                    }
                }
            }

            for (dir in downloadDirs.distinct()) {
                deleteRecursively(dir)
            }
            val summary = if (traversalErrors == 0 && failedDeletions == 0) {
                "StorageCleanup: Cleared downloaded audio tracks (${formatBytes(freedBytes)} freed)"
            } else {
                "StorageCleanup: Partially cleared downloaded audio tracks (${formatBytes(freedBytes)} freed; " +
                    "$traversalErrors traversal errors, $failedDeletions failed deletions)"
            }
            ObsidianCrashLogger.logMessage(summary)
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            traversalErrors++
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.clearDownloadedTracks")
        }
        _lastCleanupOutcome.value = StorageCleanupOutcome(
            operation = "clearDownloadedTracks",
            freedBytes = freedBytes,
            traversalErrors = traversalErrors,
            failedDeletions = failedDeletions
        )
        freedBytes
    }

    /**
     * Auto Cache Reset for Online Songs Artwork & Temporary Media Cache:
     * When the total cache (artwork, stream master buffers, temporary chunks, image cache)
     * reaches or exceeds the 500 MB limit, this automatically triggers a complete reset
     * to protect user device storage and maintain optimum playback performance.
     *
     * Serialized via [cleanupExecutionMutex]:
     * - Non-forced auto checks skip immediately if a cleanup is already executing.
     * - Forced resets suspend cooperatively on [cleanupExecutionMutex] so a forced reset never
     *   races destructively with an already-running cleanup.
     */
    suspend fun checkAndEnforceOnlineArtworkLimit(
        context: Context,
        limitBytes: Long = MAX_ONLINE_ARTWORK_CACHE_BYTES,
        force: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (force) {
            cleanupExecutionMutex.lock()
        } else if (!cleanupExecutionMutex.tryLock()) {
            return@withContext false
        }
        try {
            currentCoroutineContext().ensureActive()
            beforeCleanupStepHookForTesting?.invoke()

            val artDirs = listOf(
                File(context.cacheDir, "obsidian_art_cache"),
                File(context.cacheDir, "DirectArtCache"),
                File(context.cacheDir, "image_cache"),
                File(context.cacheDir, "StreamMasterBuffer"),
                File(context.cacheDir, "stream_cache"),
                File(context.cacheDir, "TempMusic"),
                File(context.cacheDir, "alac_pcm"),
                File(context.cacheDir, "obsidian_tag_work"),
                context.externalCacheDir?.let { File(it, "obsidian_art_cache") },
                context.externalCacheDir?.let { File(it, "DirectArtCache") },
                context.externalCacheDir?.let { File(it, "TempMusic") }
            ).filterNotNull()

            var totalArtBytes = 0L
            var scanTraversalErrors = 0
            val visitedPaths = mutableSetOf<String>()
            for (dir in artDirs) {
                currentCoroutineContext().ensureActive()
                if (dir.exists()) {
                    dir.walkTopDown()
                        .onFail { failed, ex ->
                            scanTraversalErrors++
                            Log.w(TAG, "Auto-limit scan failed at ${failed.path}: ${ex.message}")
                        }
                        .forEach { f ->
                            if (f.isFile && visitedPaths.add(f.absolutePath)) {
                                totalArtBytes += f.length()
                            }
                        }
                }
            }

            // Also check root cache directories for any loose temp files, excluding Media3's
            // independently LRU-managed `exo_media_cache` and active protected downloads.
            listOfNotNull(context.cacheDir, context.externalCacheDir).forEach { rootDir ->
                currentCoroutineContext().ensureActive()
                if (rootDir.exists()) {
                    rootDir.walkTopDown()
                        .onEnter { subDir -> !isManagedMedia3CacheDir(context, subDir) }
                        .onFail { failed, ex ->
                            scanTraversalErrors++
                            Log.w(TAG, "Auto-limit root scan failed at ${failed.path}: ${ex.message}")
                        }
                        .forEach { f ->
                            if (f.isFile &&
                                !isManagedMedia3Cache(context, f) &&
                                !isProtectedActiveFile(f) &&
                                visitedPaths.add(f.absolutePath)
                            ) {
                                totalArtBytes += f.length()
                            }
                        }
                }
            }

            if (force || totalArtBytes >= limitBytes) {
                val sizeBeforeStr = formatBytes(totalArtBytes)
                val artOutcome = clearCachedAlbumArtInternal(context)
                val tempOutcome = clearDownloadTempFilesInternal(context, AppSettings())
                val generalOutcome = clearGeneralCacheInternal(context, includeAlbumArt = false)

                var freed = artOutcome.freedBytes + tempOutcome.freedBytes + generalOutcome.freedBytes
                val totalTraversalErrors = scanTraversalErrors +
                    artOutcome.traversalErrors +
                    tempOutcome.traversalErrors +
                    generalOutcome.traversalErrors
                val totalFailedDeletions = artOutcome.failedDeletions +
                    tempOutcome.failedDeletions +
                    generalOutcome.failedDeletions

                // On an explicit forced full cache reset, coordinate Media3 SimpleCache reset ONLY
                // when no player or active DataSource holds it open; never interrupt live playback.
                if (force) {
                    val media3Reset = com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
                        .resetSharedCacheSafely(
                            context = context,
                            recreateAfterReset = true
                        )
                    if (media3Reset.performed) {
                        freed += media3Reset.freedBytes
                    }
                }

                val outcome = StorageCleanupOutcome(
                    operation = if (force) "forcedCacheReset" else "autoCacheReset",
                    freedBytes = freed,
                    traversalErrors = totalTraversalErrors,
                    failedDeletions = totalFailedDeletions
                )
                _lastCleanupOutcome.value = outcome

                val now = System.currentTimeMillis()
                _lastAutoResetTime.value = now
                _autoResetCount.value += 1
                val message = if (outcome.completedCleanly) {
                    "Auto cache reset executed: App media cache reached $sizeBeforeStr (500 MB limit). ${formatBytes(freed)} freed."
                } else {
                    "Cache reset completed with warnings: ${formatBytes(freed)} freed " +
                        "($totalTraversalErrors traversal errors, $totalFailedDeletions files skipped)."
                }
                _latestCleanupNotification.value = message
                ObsidianCrashLogger.logMessage(message)
                Log.d(TAG, message)
                return@withContext true
            }
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit")
        } finally {
            cleanupExecutionMutex.unlock()
        }
        false
    }

    /**
     * Startup sweep for download orphans left by process death (a kill mid-publish never reaches
     * the failure-path cleanup in DownloadRepository): `.part` staging files (`publishFileAtomically`
     * siblings and yt-dlp partials) and zero-byte reservation placeholders in the app download dirs
     * and public Music/Auvelis, `obsidian_dl_*` staging temps in cacheDir, top-level leftovers in a
     * persisted SAF custom folder, and stuck MediaStore IS_PENDING rows under Music/Auvelis.
     * Never deletes non-empty completed files; active sessions are protected via
     * [isProtectedActiveFile], and the MediaStore pass is skipped entirely while any download
     * is active (on cold start nothing is in flight yet).
     */
    suspend fun sweepDownloadOrphansAtStartup(context: Context, settings: AppSettings) = withContext(Dispatchers.IO) {
        // Robolectric unit tests reset the Android environment per test; this background
        // MediaStore/disk sweep races those resets and can poison class initialisation for
        // every later test. It only matters on a real device.
        if (android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) return@withContext
        var deleted = 0
        var freedBytes = 0L
        try {
            currentCoroutineContext().ensureActive()
            val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "webm")
            fun isOrphanFile(file: File, isCacheRoot: Boolean): Boolean {
                val nameLower = file.name.lowercase()
                if (nameLower.endsWith(".part")) return true
                if (isCacheRoot && nameLower.startsWith("obsidian_dl_")) return true
                return file.length() == 0L && file.extension.lowercase() in audioExtensions
            }

            val dirs = mutableListOf<File>()
            context.cacheDir?.let { dirs.add(it) }
            if (settings.storagePath.isNotBlank()) {
                val p = if (settings.storagePath.startsWith("file://")) settings.storagePath.substring(7) else settings.storagePath
                dirs.add(File(p))
            }
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { dirs.add(it) }
            dirs.add(File(context.filesDir, "Music"))
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)?.let {
                dirs.add(File(it, "Auvelis"))
            }

            val cacheRootPath = context.cacheDir?.absolutePath
            for (dir in dirs.distinct()) {
                currentCoroutineContext().ensureActive()
                if (!dir.exists() || !dir.isDirectory) continue
                val children = listDirChildren(dir) ?: continue
                val isCacheRoot = dir.absolutePath == cacheRootPath
                for (file in children) {
                    currentCoroutineContext().ensureActive()
                    if (!file.isFile || isProtectedActiveFile(file) || isManagedMedia3Cache(context, file)) continue
                    if (!isOrphanFile(file, isCacheRoot)) continue
                    val (freed, ok) = deleteFileVerified(file)
                    if (ok) {
                        deleted++
                        freedBytes += freed
                    }
                }
            }

            // SAF custom folder: same top-level orphan rules, only when the persisted grant is alive.
            val customUri = settings.customDownloadFolderUri
            if (!customUri.isNullOrBlank()) {
                try {
                    val doc = DocumentFile.fromTreeUri(context, Uri.parse(customUri))
                    if (doc != null && doc.exists()) {
                        for (child in doc.listFiles()) {
                            currentCoroutineContext().ensureActive()
                            if (!child.isFile) continue
                            val nameLower = (child.name ?: "").lowercase()
                            val ext = nameLower.substringAfterLast('.', "")
                            val orphan = nameLower.endsWith(".part") ||
                                (child.length() == 0L && ext in audioExtensions)
                            if (!orphan) continue
                            val len = runCatching { child.length() }.getOrDefault(0L)
                            if (runCatching { child.delete() }.getOrDefault(false)) {
                                deleted++
                                freedBytes += len
                            }
                        }
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "Startup sweep: SAF folder permission revoked, skipped: ${e.message}")
                } catch (e: Throwable) {
                    rethrowIfFatalOrCancelled(e)
                    Log.w(TAG, "Startup sweep: SAF folder skipped: ${e.message}")
                }
            }

            // MediaStore: rows inserted IS_PENDING=1 whose process died before finalize/deletion.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                !com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry.hasActiveDownloads()
            ) {
                val pendingIds = mutableListOf<Long>()
                try {
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Audio.Media._ID),
                        "${MediaStore.Audio.Media.IS_PENDING}=? AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                        arrayOf("1", "${Environment.DIRECTORY_MUSIC}/Auvelis%"),
                        null
                    )?.use { cursor ->
                        val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        while (cursor.moveToNext()) pendingIds.add(cursor.getLong(idIdx))
                    }
                } catch (e: Throwable) {
                    rethrowIfFatalOrCancelled(e)
                    Log.w(TAG, "Startup sweep: MediaStore pending query failed: ${e.message}")
                }
                for (id in pendingIds) {
                    currentCoroutineContext().ensureActive()
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    if (runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)) {
                        deleted++
                    }
                }
            }

            if (deleted > 0) {
                val msg = "StorageCleanup: Startup sweep removed $deleted download orphan(s) (${formatBytes(freedBytes)} freed)"
                Log.d(TAG, msg)
                ObsidianCrashLogger.logMessage(msg)
            }
        } catch (e: Throwable) {
            rethrowIfFatalOrCancelled(e)
            ObsidianCrashLogger.logException(e, "ObsidianStorageCleanupManager.sweepDownloadOrphansAtStartup")
        }
    }

    /**
     * Performs a single deferred cache limit check after startup so the app never wastes
     * background wakeups walking cache directories every 30 seconds; ongoing enforcement is
     * triggered adaptively and debounced by [com.anuj.obsidian.data.local.TrackArtworkInterceptor].
     */
    fun startAutoCacheWatcher(scope: kotlinx.coroutines.CoroutineScope, context: Context) {
        scope.launch(Dispatchers.IO) {
            delay(12_000L)
            try {
                checkAndEnforceOnlineArtworkLimit(context)
            } catch (e: Throwable) {
                rethrowIfFatalOrCancelled(e)
                Log.w(TAG, "Deferred startup cache check error: ${e.message}")
            }
        }
    }
}
