package com.anuj.obsidian.data.repository

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AudioMetadataExtractor
import com.anuj.obsidian.data.local.DownloadDao
import com.anuj.obsidian.data.local.ModernAudioTagger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry
import com.anuj.obsidian.data.model.ProgressiveSession
import com.anuj.obsidian.data.model.ProgressiveSessionState
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class DynamicDownloadConcurrencyGate(
    private val maxConcurrencyProvider: () -> Int
) {
    private val mutex = Mutex()
    private var activeCount = 0
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    private fun currentLimit(): Int = maxConcurrencyProvider().coerceIn(1, 5)

    private fun dispatchWaitersLocked() {
        val limit = currentLimit()
        while (activeCount < limit && waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            if (next.complete(Unit)) {
                activeCount++
            }
        }
    }

    private fun releaseLocked() {
        if (activeCount > 0) {
            activeCount--
        }
        dispatchWaitersLocked()
    }

    suspend fun acquire() {
        currentCoroutineContext().ensureActive()
        val waiter: CompletableDeferred<Unit> = run {
            mutex.lock()
            try {
                val limit = currentLimit()
                if (waiters.isEmpty() && activeCount < limit) {
                    activeCount++
                    return
                }
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            } finally {
                mutex.unlock()
            }
        }

        try {
            waiter.await()
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                mutex.lock()
                try {
                    val removedPending = waiters.remove(waiter)
                    if (!removedPending) {
                        // A slot was already handed off to this waiter concurrently with cancellation.
                        // Release it immediately so activeCount never leaks and the next waiter wakes.
                        releaseLocked()
                    }
                } finally {
                    mutex.unlock()
                }
            }
            throw t
        }
    }

    suspend fun release() = withContext(NonCancellable) {
        mutex.lock()
        try {
            releaseLocked()
        } finally {
            mutex.unlock()
        }
    }

    suspend fun onLimitChanged() = withContext(NonCancellable) {
        mutex.lock()
        try {
            dispatchWaitersLocked()
        } finally {
            mutex.unlock()
        }
    }

    @VisibleForTesting
    internal suspend fun activeCountForTesting(): Int {
        mutex.lock()
        return try {
            activeCount
        } finally {
            mutex.unlock()
        }
    }

    @VisibleForTesting
    internal suspend fun waiterCountForTesting(): Int {
        mutex.lock()
        return try {
            waiters.size
        } finally {
            mutex.unlock()
        }
    }
}

private data class DownloadRequestParams(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtUrl: String,
    val quality: String,
    val lyrics: String,
    val isrc: String,
    val streamUrl: String,
    val durationSeconds: Int,
    val isTemp: Boolean,
    val releaseDate: String,
    val genre: String,
    val trackNumber: Int,
    val providerSource: String,
    val sourceTrackId: String = ""
)

private class WifiOnlyBlockedException(message: String) : IllegalStateException(message)
private class StoragePreflightException(message: String) : java.io.IOException(message)

internal data class WifiPolicyCheckResult(
    val allowed: Boolean,
    val blockedReason: String? = null
)

internal data class StorageProbeResult(
    val accessible: Boolean,
    val availableBytes: Long,
    val totalBytes: Long,
    val failureReason: String? = null
)

internal data class StoragePreflightResult(
    val allowed: Boolean,
    val requiredTempBytes: Long,
    val requiredDestBytes: Long,
    val tempAvailableBytes: Long,
    val destAvailableBytes: Long,
    val failureReason: String? = null
)

/**
 * DownloadRepository: Manages studio master & lossless audio download engine,
 * progressive download session registry, tag embedding, and storage synchronization.
 */
class DownloadRepository(
    private val context: Context,
    private val downloadDao: DownloadDao,
    private val trackDao: TrackDao,
    private val settingsRepository: SettingsRepository,
    private val lyricsRepository: LyricsRepository,
    private val libraryScannerRepository: LibraryScannerRepository,
    private val scope: CoroutineScope,
    private val ytDlpEngineProvider: (Context) -> com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine = {
        com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(it)
    }
) {
    val downloadTasks: Flow<List<DownloadTask>> = downloadDao.getAllTasks()
    val activeTasks: Flow<List<DownloadTask>> = downloadDao.getActiveTasks()

    private val activeDownloadJobs = ConcurrentHashMap<Long, Job>()
    private val recentDownloadRequests = ConcurrentHashMap<Long, DownloadRequestParams>()
    private val inFlightRetryTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private val downloadConcurrencyGate = DynamicDownloadConcurrencyGate {
        val requested = settingsRepository.settings.value.downloadConcurrentThreads.coerceIn(1, 5)
        val tier = runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(context)
        }.getOrDefault(com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED)
        when (tier) {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO -> requested.coerceAtMost(2)
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> requested.coerceAtMost(3)
            else -> requested
        }
    }
    private val downloadNotificationChannelId = "obsidian_download_channel"

    companion object {
        private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[/\\\\:*?\"<>|]")
        private const val DOWNLOAD_NOTIFICATION_BASE_ID = 30_000
        private const val DOWNLOAD_NOTIFICATION_DIRECT_MAX_TASK_ID = 2_000_000_000L
        private const val STORAGE_SAFETY_RESERVE_BYTES = 12L * 1024L * 1024L
        private const val SAME_VOLUME_PUBLISH_OVERHEAD_CAP_BYTES = 32L * 1024L * 1024L
        private const val STREAMING_EXHAUSTION_FLOOR_BYTES = 2L * 1024L * 1024L

        internal fun notificationIdForTask(taskId: Long): Int {
            return if (taskId in 1L..DOWNLOAD_NOTIFICATION_DIRECT_MAX_TASK_ID) {
                DOWNLOAD_NOTIFICATION_BASE_ID + taskId.toInt()
            } else {
                val folded = ((taskId xor (taskId ushr 32)).toInt() and 0x07FF_FFFF)
                2_000_030_001 + folded
            }
        }

        /**
         * Publishes [source] to [dest] without ever exposing a partial file: the payload is staged in
         * a sibling `.part` file on the same filesystem, length-verified, fsynced, then atomically
         * renamed. Returns true only when [dest] exists with exactly [expectedBytes].
         */
        @VisibleForTesting
        internal fun publishFileAtomically(source: File, dest: File, expectedBytes: Long): Boolean {
            if (!source.exists() || source.length() != expectedBytes) return false
            val parent = dest.parentFile ?: return false
            if (!parent.exists() && !parent.mkdirs()) return false
            val staging = File(parent, "${dest.name}.${System.nanoTime()}.part")
            try {
                source.copyTo(staging, overwrite = true)
                if (staging.length() != expectedBytes) {
                    runCatching { staging.delete() }
                    return false
                }
                java.io.FileOutputStream(staging, true).use { it.fd.sync() }
                if (!staging.renameTo(dest)) {
                    runCatching { staging.delete() }
                    return false
                }
                return dest.exists() && dest.length() == expectedBytes
            } catch (t: Throwable) {
                runCatching { staging.delete() }
                throw t
            }
        }

        /**
         * Atomically claims a unique destination filename in [dir] with [File.createNewFile]
         * (O_CREAT|O_EXCL semantics), skipping names that already exist in [alsoCheck]. Concurrent
         * downloads of the same track therefore can never select the same target and overwrite
         * each other. The placeholder is zero bytes: a successful publish renames over it, and
         * every failure/cancel path must delete it.
         */
        @VisibleForTesting
        internal fun reserveUniqueTargetFile(
            dir: File,
            baseFilename: String,
            alsoCheck: List<File> = emptyList()
        ): File {
            val base = baseFilename.substringBeforeLast(".")
            val ext = baseFilename.substringAfterLast(".", "")
            var counter = 1
            while (true) {
                val candidate = if (counter == 1) {
                    File(dir, baseFilename)
                } else {
                    val suffix = if (ext.isBlank()) "$base (${counter - 1})" else "$base (${counter - 1}).$ext"
                    File(dir, suffix)
                }
                val takenElsewhere = alsoCheck.any { other -> other != dir && File(other, candidate.name).exists() }
                if (!takenElsewhere) {
                    try {
                        if (candidate.createNewFile()) return candidate
                    } catch (e: java.io.IOException) {
                        Log.w("DownloadRepo", "Could not reserve $candidate: ${e.message}")
                        // Retry with the next suffix instead of returning the unreserved base
                        // name (a later rename could overwrite an existing track). Bounded so
                        // an unwritable directory cannot loop forever.
                        if (counter >= 1000) return File(dir, baseFilename)
                    }
                }
                counter++
            }
        }

        /**
         * Explicit Wi-Fi-only download network policy:
         * - Unmetered Wi-Fi and unmetered wired Ethernet are permitted (matches "avoid cellular data").
         * - Cellular connections (including cellular-only VPNs), missing/unknown network states,
         *   and metered Wi-Fi/Ethernet hotspots are blocked with an explicit user-facing reason.
         */
        internal fun evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport: Boolean,
            hasEthernetTransport: Boolean,
            hasCellularTransport: Boolean,
            isActiveNetworkMetered: Boolean
        ): WifiPolicyCheckResult {
            if (hasCellularTransport && !hasWifiTransport && !hasEthernetTransport) {
                return WifiPolicyCheckResult(
                    allowed = false,
                    blockedReason = "Wi-Fi Only downloads blocked: connected on mobile cellular data"
                )
            }
            if (!hasWifiTransport && !hasEthernetTransport) {
                return WifiPolicyCheckResult(
                    allowed = false,
                    blockedReason = "Wi-Fi Only downloads blocked: active network is neither Wi-Fi nor unmetered Ethernet"
                )
            }
            if (isActiveNetworkMetered) {
                val transportLabel = if (hasEthernetTransport && !hasWifiTransport) "Ethernet" else "Wi-Fi"
                return WifiPolicyCheckResult(
                    allowed = false,
                    blockedReason = "Wi-Fi Only downloads blocked: active $transportLabel connection is marked metered"
                )
            }
            return WifiPolicyCheckResult(allowed = true)
        }

        internal fun estimateRequiredAudioBytes(
            quality: String,
            durationSeconds: Int,
            targetExt: String
        ): Long {
            val effectiveSec = durationSeconds.coerceIn(30, 7200).toLong()
            val extLower = targetExt.trim().lowercase()
            val qLower = quality.trim().lowercase()
            val isLossyExt = extLower in setOf("mp3", "m4a", "aac", "ogg", "opus", "webm")
            val isLossyQuality = qLower.contains("128") || qLower.contains("320")
            return when {
                isLossyExt || isLossyQuality -> {
                    val bytesPerSec = if (qLower.contains("128")) 20_000L else 44_000L
                    (effectiveSec * bytesPerSec).coerceAtLeast(6L * 1024L * 1024L)
                }
                qLower.contains("192") -> {
                    (effectiveSec * 320_000L).coerceAtLeast(36L * 1024L * 1024L)
                }
                qLower.contains("96") -> {
                    (effectiveSec * 200_000L).coerceAtLeast(24L * 1024L * 1024L)
                }
                else -> {
                    (effectiveSec * 140_000L).coerceAtLeast(16L * 1024L * 1024L)
                }
            }
        }
    }

    init {
        scope.safeLaunch("DownloadRepository.concurrencyLimitObserver") {
            settingsRepository.settings
                .map { it.downloadConcurrentThreads }
                .distinctUntilChanged()
                .collect {
                    downloadConcurrencyGate.onLimitChanged()
                }
        }
    }

    @VisibleForTesting
    internal fun probeStorageDirectory(targetDir: File, label: String): StorageProbeResult {
        return try {
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }
            if (!targetDir.exists() || !targetDir.isDirectory) {
                return StorageProbeResult(
                    accessible = false,
                    availableBytes = 0L,
                    totalBytes = 0L,
                    failureReason = "$label storage path is inaccessible (${targetDir.absolutePath})"
                )
            }
            if (!targetDir.canWrite()) {
                return StorageProbeResult(
                    accessible = false,
                    availableBytes = 0L,
                    totalBytes = 0L,
                    failureReason = "$label storage path is not writable (${targetDir.absolutePath})"
                )
            }
            val stat = android.os.StatFs(targetDir.absolutePath)
            StorageProbeResult(
                accessible = true,
                availableBytes = stat.availableBytes.coerceAtLeast(0L),
                totalBytes = stat.totalBytes.coerceAtLeast(0L)
            )
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "probeStorageDirectory($label) failed: ${e.message}")
            StorageProbeResult(
                accessible = false,
                availableBytes = 0L,
                totalBytes = 0L,
                failureReason = "Unable to inspect $label storage: ${e.message ?: "storage unavailable"}"
            )
        }
    }

    @VisibleForTesting
    internal fun checkStoragePreflight(
        tempDir: File,
        destDir: File,
        quality: String,
        durationSeconds: Int,
        targetExt: String,
        isTemp: Boolean
    ): StoragePreflightResult {
        val estimatedAudioBytes = estimateRequiredAudioBytes(quality, durationSeconds, targetExt)
        val requiredTempBytes = estimatedAudioBytes + STORAGE_SAFETY_RESERVE_BYTES
        val tempProbe = probeStorageDirectory(tempDir, "temporary cache")
        if (!tempProbe.accessible) {
            return StoragePreflightResult(
                allowed = false,
                requiredTempBytes = requiredTempBytes,
                requiredDestBytes = requiredTempBytes,
                tempAvailableBytes = tempProbe.availableBytes,
                destAvailableBytes = 0L,
                failureReason = tempProbe.failureReason
            )
        }

        val destProbe = probeStorageDirectory(destDir, "destination")
        if (!destProbe.accessible) {
            return StoragePreflightResult(
                allowed = false,
                requiredTempBytes = requiredTempBytes,
                requiredDestBytes = requiredTempBytes,
                tempAvailableBytes = tempProbe.availableBytes,
                destAvailableBytes = destProbe.availableBytes,
                failureReason = destProbe.failureReason
            )
        }

        val sharesVolume = !isTemp &&
            tempProbe.totalBytes > 0L &&
            tempProbe.totalBytes == destProbe.totalBytes &&
            (tempDir.canonicalPath == destDir.canonicalPath ||
                kotlin.math.abs(tempProbe.availableBytes - destProbe.availableBytes) <= 4L * 1024L * 1024L)
        val sameVolumeCopyMargin = if (sharesVolume) {
            estimatedAudioBytes.coerceAtMost(SAME_VOLUME_PUBLISH_OVERHEAD_CAP_BYTES)
        } else {
            0L
        }
        val requiredDestBytes = estimatedAudioBytes + sameVolumeCopyMargin + STORAGE_SAFETY_RESERVE_BYTES

        if (tempProbe.availableBytes < requiredTempBytes) {
            val needMb = (requiredTempBytes / (1024L * 1024L)).coerceAtLeast(1L)
            val freeMb = tempProbe.availableBytes / (1024L * 1024L)
            return StoragePreflightResult(
                allowed = false,
                requiredTempBytes = requiredTempBytes,
                requiredDestBytes = requiredDestBytes,
                tempAvailableBytes = tempProbe.availableBytes,
                destAvailableBytes = destProbe.availableBytes,
                failureReason = "ENOSPC: Temporary cache needs ~${needMb} MB free (${freeMb} MB available)"
            )
        }
        if (destProbe.availableBytes < requiredDestBytes) {
            val needMb = (requiredDestBytes / (1024L * 1024L)).coerceAtLeast(1L)
            val freeMb = destProbe.availableBytes / (1024L * 1024L)
            return StoragePreflightResult(
                allowed = false,
                requiredTempBytes = requiredTempBytes,
                requiredDestBytes = requiredDestBytes,
                tempAvailableBytes = tempProbe.availableBytes,
                destAvailableBytes = destProbe.availableBytes,
                failureReason = "ENOSPC: Destination storage needs ~${needMb} MB free (${freeMb} MB available)"
            )
        }
        return StoragePreflightResult(
            allowed = true,
            requiredTempBytes = requiredTempBytes,
            requiredDestBytes = requiredDestBytes,
            tempAvailableBytes = tempProbe.availableBytes,
            destAvailableBytes = destProbe.availableBytes
        )
    }

    private fun isDiskFullError(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            val msg = cur.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space left", ignoreCase = true) ||
                msg.contains("not enough space", ignoreCase = true) ||
                msg.contains("disk full", ignoreCase = true) ||
                msg.contains("EDQUOT", ignoreCase = true)
            ) {
                return true
            }
            if (cur is android.system.ErrnoException && cur.errno == android.system.OsConstants.ENOSPC) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun ensureDownloadNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
                val channel = android.app.NotificationChannel(
                    downloadNotificationChannelId,
                    "Obsidian Downloads",
                    android.app.NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Background lossless audio downloads"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            } catch (e: Throwable) {
                Log.w("DownloadRepo", "ensureDownloadNotificationChannel failed: ${e.message}")
            }
        }
    }

    private fun postDownloadNotification(taskId: Long, title: String, artist: String, progress: Int, completed: Boolean = false, failed: Boolean = false) {
        try {
            ensureDownloadNotificationChannel()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            val notifId = notificationIdForTask(taskId)
            val launchIntent = android.content.Intent(context, com.anuj.obsidian.MainActivity::class.java).apply {
                action = android.content.Intent.ACTION_MAIN
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = android.app.PendingIntent.getActivity(
                context,
                notifId,
                launchIntent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
            )
            val builder = androidx.core.app.NotificationCompat.Builder(context, downloadNotificationChannelId)
                .setSmallIcon(com.anuj.obsidian.R.drawable.ic_notification_obsidian)
                .setContentTitle(
                    when {
                        completed -> "Downloaded: $title"
                        failed -> "Download failed: $title"
                        else -> "Downloading $title"
                    }
                )
                .setContentText(artist)
                .setContentIntent(pendingIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(!completed && !failed)
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
            if (!completed && !failed) {
                builder.setProgress(100, progress.coerceIn(0, 100), progress <= 5)
            } else {
                builder.setProgress(0, 0, false)
                builder.setAutoCancel(true)
            }
            nm.notify(notifId, builder.build())
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "postDownloadNotification failed: ${e.message}")
        }
    }

    private fun cancelDownloadNotification(taskId: Long) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            val notifId = notificationIdForTask(taskId)
            nm.cancel(notifId)
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "cancelDownloadNotification failed: ${e.message}")
        }
    }

    @VisibleForTesting
    internal fun evaluateWifiOnlyNetworkPolicy(): WifiPolicyCheckResult {
        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        }.getOrNull()
            ?: return WifiPolicyCheckResult(
                allowed = false,
                blockedReason = "Wi-Fi Only downloads blocked: connectivity service unavailable"
            )

        return try {
            val activeNetwork = cm.activeNetwork ?: return WifiPolicyCheckResult(
                allowed = false,
                blockedReason = "Wi-Fi Only downloads blocked: no active network connection"
            )
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return WifiPolicyCheckResult(
                allowed = false,
                blockedReason = "Wi-Fi Only downloads blocked: network capabilities unavailable"
            )
            evaluateWifiOnlyNetworkCapabilities(
                hasWifiTransport = capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),
                hasEthernetTransport = capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET),
                hasCellularTransport = capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR),
                isActiveNetworkMetered = cm.isActiveNetworkMetered
            )
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "evaluateWifiOnlyNetworkPolicy failed: ${e.message}")
            WifiPolicyCheckResult(
                allowed = false,
                blockedReason = "Wi-Fi Only downloads blocked: unable to verify network state"
            )
        }
    }

    fun startDownload(
        title: String,
        artist: String,
        album: String,
        albumArtUrl: String,
        quality: String = "Lossless Audio",
        lyrics: String = "",
        isrc: String = "",
        streamUrl: String = "",
        durationSeconds: Int = 210,
        isTemp: Boolean = false,
        releaseDate: String = "2024",
        genre: String = "Lossless",
        trackNumber: Int = 1,
        providerSource: String = "",
        sourceTrackId: String = "",
        onComplete: ((String) -> Unit)? = null
    ) {
        // Ensure foreground service is started so Android OS keeps CPU & network active in background
        try {
            com.anuj.obsidian.ObsidianApplication.playerManager.ensureServiceStarted()
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "ensureServiceStarted failed: ${e.message}")
        }

        val job = scope.safeLaunch("DownloadRepositoryTask", Dispatchers.IO) {
            var wakeLock: android.os.PowerManager.WakeLock? = null
            var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
            var tempDownloadingFile: File? = null
            var reservedTargetFile: File? = null
            val initialArtUrl = albumArtUrl.ifBlank { "" }
            val resolvedProviderTag = providerSource.trim().ifBlank {
                settingsRepository.settings.value.preferredProviderId.ifBlank { "Obsidian Node" }
            }
            val task = DownloadTask(
                title = title,
                artist = artist,
                album = album,
                albumArtUrl = initialArtUrl,
                quality = quality,
                progress = 0.0f,
                speedKbps = 0f,
                status = DownloadStatus.QUEUED,
                provider = resolvedProviderTag,
                lyricsAvailable = true,
                isrc = isrc.trim()
            )
            val taskId = downloadDao.insertTask(task)
            recentDownloadRequests[taskId] = DownloadRequestParams(
                title = title,
                artist = artist,
                album = album,
                albumArtUrl = albumArtUrl,
                quality = quality,
                lyrics = lyrics,
                isrc = isrc,
                streamUrl = streamUrl,
                durationSeconds = durationSeconds,
                isTemp = isTemp,
                releaseDate = releaseDate,
                genre = genre,
                trackNumber = trackNumber,
                providerSource = resolvedProviderTag,
                sourceTrackId = sourceTrackId
            )
            val currentJob = coroutineContext[Job]
            if (currentJob != null) {
                activeDownloadJobs[taskId] = currentJob
            }
            if (!isTemp) {
                postDownloadNotification(taskId, title, artist, 5)
            }

            var acquiredConcurrencyPermit = false
            try {
                // Wait cleanly in QUEUED state until a dynamic concurrent download slot opens
                downloadConcurrencyGate.acquire()
                acquiredConcurrencyPermit = true

                // Acquire WakeLock & WifiLock strictly once an active slot is held and always inside try/finally
                try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Obsidian:DownloadWakeLock")?.apply {
                        setReferenceCounted(false)
                        acquire(30 * 60 * 1000L) // 30 minutes max per active track download
                    }
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                    @Suppress("DEPRECATION")
                    val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm?.createWifiLock(lockMode, "Obsidian:DownloadWifiLock")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                } catch (e: Throwable) {
                    Log.w("DownloadRepo", "WakeLock/WifiLock acquire failed: ${e.message}")
                }

                val preflightSettings = settingsRepository.settings.value
                if (!isTemp && preflightSettings.downloadOverWifiOnly) {
                    val netGate = evaluateWifiOnlyNetworkPolicy()
                    if (!netGate.allowed) {
                        throw WifiOnlyBlockedException(
                            netGate.blockedReason ?: "Wi-Fi Only downloads enabled — connect to Wi-Fi or disable in Settings"
                        )
                    }
                }

                val safeArtist = artist.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
                val safeTitle = title.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
                val safeAlbum = album.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()

                val settings = preflightSettings
                val userNamingPattern = settings.filenameFormat.ifBlank { "{artist} - {title}" }
                val formattedBaseName = userNamingPattern
                    .replace("{artist}", safeArtist)
                    .replace("{title}", safeTitle)
                    .replace("{album}", safeAlbum)
                    .replace("{trackNumber}", trackNumber.coerceAtLeast(1).toString().padStart(2, '0'))
                    .ifBlank { "$safeArtist - $safeTitle" }
                    // The pattern itself is user/backup supplied: sanitize the final name too.
                    .replace(UNSAFE_FILENAME_CHARS_REGEX, "_")
                    .trim()

                val targetExt = settings.downloadFormat.lowercase().ifBlank { "flac" }
                val fullFilename = if (formattedBaseName.endsWith(".$targetExt", ignoreCase = true)) formattedBaseName else "$formattedBaseName.$targetExt"

                val customFolderUri = settings.customDownloadFolderUri
                val customPath = settings.storagePath

                val appSpecificMusicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "Music")
                val publicMusicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Auvelis")
                val destMode = settings.downloadDestinationMode
                val isPublicWritable = if (destMode == "SYSTEM_MUSIC") {
                    try {
                        if (publicMusicDir.mkdirs() || publicMusicDir.exists()) {
                            val testFile = File(publicMusicDir, ".auvelis_test_${System.currentTimeMillis()}")
                            if (testFile.createNewFile()) {
                                testFile.delete()
                                true
                            } else false
                        } else false
                    } catch (e: Throwable) {
                        Log.d("DownloadRepo", "Public Music/Auvelis not directly writable (using MediaStore/app dir): ${e.message}")
                        false
                    }
                } else false

                val defaultMusicDir = if (destMode == "SYSTEM_MUSIC" && isPublicWritable) publicMusicDir else appSpecificMusicDir

                val tempCacheDir = if (isTemp) {
                    File(context.cacheDir, "TempMusic")
                } else {
                    context.cacheDir
                }

                val musicDir = if (isTemp) {
                    tempCacheDir
                } else if (customPath.isNotBlank()) {
                    val pathStr = if (customPath.startsWith("file://")) customPath.substring(7) else customPath
                    val customDir = File(pathStr)
                    val isCustomWritable = try {
                        customDir.mkdirs()
                        val testFile = File(customDir, ".obsidian_test_${System.currentTimeMillis()}")
                        if (testFile.createNewFile()) {
                            testFile.delete()
                            true
                        } else false
                    } catch (e: Throwable) {
                        ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - customDir")
                        false
                    }
                    if (isCustomWritable) customDir else defaultMusicDir
                } else {
                    defaultMusicDir
                }

                // Preflight storage validation for BOTH temporary cache and actual resolved destination.
                val preflightResult = checkStoragePreflight(
                    tempDir = tempCacheDir,
                    destDir = musicDir,
                    quality = quality,
                    durationSeconds = durationSeconds,
                    targetExt = targetExt,
                    isTemp = isTemp
                )
                if (!preflightResult.allowed) {
                    throw StoragePreflightException(
                        preflightResult.failureReason ?: "ENOSPC: Not enough free storage space to download track"
                    )
                }

                downloadDao.updateTask(
                    task.copy(
                        taskId = taskId,
                        status = DownloadStatus.FETCHING_METADATA,
                        progress = 0.05f,
                        speedKbps = 1200f
                    )
                )

                // Step 1: Real lyrics fetching
                val fetchedLyrics = if (lyrics.isNotBlank()) {
                    lyrics
                } else {
                    MusicApiService.fetchLyrics(
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = durationSeconds
                    )
                }

                // Step 2: Provider handshake
                downloadDao.updateTask(
                    task.copy(
                        taskId = taskId,
                        status = DownloadStatus.CONNECTING_PROVIDER,
                        progress = 0.15f,
                        speedKbps = 2400f
                    )
                )

                var uniqueFilename = fullFilename
                var counter = 1
                var localAudioFile = File(musicDir, uniqueFilename)
                while (localAudioFile.exists()) {
                    val base = fullFilename.substringBeforeLast(".")
                    val ext = fullFilename.substringAfterLast(".", targetExt)
                    uniqueFilename = "$base ($counter).$ext"
                    localAudioFile = File(musicDir, uniqueFilename)
                    counter++
                }

                // Step 3: Stream download to an isolated temp file in app cache first
                val estimatedBytes = estimateRequiredAudioBytes(quality, durationSeconds, targetExt)

                val isolatedTempFile = File(context.cacheDir, "obsidian_dl_${taskId}_${System.currentTimeMillis()}.$targetExt")
                tempDownloadingFile = isolatedTempFile
                val session = ProgressiveSession(
                    trackId = taskId,
                    title = title,
                    artist = artist,
                    sourceStreamUrl = streamUrl,
                    tempFile = isolatedTempFile,
                    downloadedBytes = 0,
                    expectedTotalBytes = estimatedBytes,
                    state = ProgressiveSessionState.DOWNLOADING
                )
                ProgressiveDownloadSessionRegistry.registerSession(session)

                var lastDbUpdate = 0L
                var lastSessionUpdateMs = 0L
                var lastPublishedSessionState = ProgressiveSessionState.DOWNLOADING
                val maxStreamAttempts = if (!isTemp && settings.autoRetryFailed) 2 else 1
                var finalDownloadedFile: File? = null
                var downloadedTempFile = isolatedTempFile
                var isValid = false
                var realFileSizeMb = 0f
                var formatString = targetExt.uppercase()
                var finalDestinationPath = ""
                var finalDuration = durationSeconds
                var lastExtractionError = ""
                var lastErrorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE
                var effectiveStreamUrl = streamUrl

                for (attempt in 1..maxStreamAttempts) {
                    if (attempt > 1) {
                        runCatching { if (isolatedTempFile.exists()) isolatedTempFile.delete() }
                        val retryBackoffMs = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.computeBackoffMs(
                            attempt = attempt - 1,
                            baseDelayMs = 600L,
                            maxDelayMs = 4_000L
                        )
                        downloadDao.updateTask(
                            task.copy(
                                taskId = taskId,
                                status = DownloadStatus.CONNECTING_PROVIDER,
                                progress = 0.12f,
                                speedKbps = 0f,
                                errorMessage = "Refreshing stream ($attempt/$maxStreamAttempts)..."
                            )
                        )
                        delay(retryBackoffMs)
                        if (!isTemp && settingsRepository.settings.value.downloadOverWifiOnly) {
                            val retryNetGate = evaluateWifiOnlyNetworkPolicy()
                            if (!retryNetGate.allowed) {
                                throw WifiOnlyBlockedException(
                                    retryNetGate.blockedReason ?: "Wi-Fi Only downloads enabled — connect to Wi-Fi or disable in Settings"
                                )
                            }
                        }
                    }

                    val effectiveQualityId = when {
                        quality.equals("hi_res_192", ignoreCase = true) || quality.contains("192") -> "hi_res_192"
                        quality.equals("hi_res_96", ignoreCase = true) || quality.contains("96") -> "hi_res_96"
                        quality.equals("cd_44", ignoreCase = true) || quality.equals("cd_lossless", ignoreCase = true) || quality.contains("CD", ignoreCase = true) -> "cd_44"
                        quality.equals("high_320", ignoreCase = true) || quality.contains("320") -> "high_320"
                        quality.equals("standard_128", ignoreCase = true) || quality.contains("128") -> "standard_128"
                        else -> settings.audioQualityId.ifBlank { "hi_res_96" }
                    }
                    val streamingStorageExhaustedReason = java.util.concurrent.atomic.AtomicReference<String?>(null)
                    val streamingWifiBlockedReason = java.util.concurrent.atomic.AtomicReference<String?>(null)
                    val lastStreamSpaceCheckMs = java.util.concurrent.atomic.AtomicLong(0L)
                    val lastStreamWifiCheckMs = java.util.concurrent.atomic.AtomicLong(0L)
                    val extractionOutcome = try {
                        kotlinx.coroutines.coroutineScope {
                            val extractionJob = kotlin.coroutines.coroutineContext[Job]
                            val streamWatchJob = Job(extractionJob)
                            try {
                                kotlinx.coroutines.withContext(streamWatchJob) {
                                    com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
                                        context = context,
                                        title = title,
                                        artist = artist,
                                        album = album,
                                        streamUrl = effectiveStreamUrl,
                                        durationSeconds = durationSeconds,
                                        isrc = isrc,
                                        providerSource = providerSource,
                                        sourceTrackId = sourceTrackId,
                                        audioQualityId = effectiveQualityId,
                                        preferredFormat = targetExt,
                                        destinationTempFile = isolatedTempFile,
                                        estimatedTotalBytes = estimatedBytes,
                                        ytDlpEngine = ytDlpEngineProvider(context)
                                    ) { downloadedBytes, totalBytes, speedKbps ->
                                        val now = System.currentTimeMillis()
                                        val effectiveTotal = totalBytes.coerceAtLeast(downloadedBytes.coerceAtLeast(1L))
                                        val prevCheck = lastStreamSpaceCheckMs.get()
                                        if (downloadedBytes > 0L && now - prevCheck >= 1_000L && lastStreamSpaceCheckMs.compareAndSet(prevCheck, now)) {
                                            val streamDir = isolatedTempFile.parentFile ?: context.cacheDir
                                            val liveProbe = probeStorageDirectory(streamDir, "temporary cache")
                                            if (!liveProbe.accessible || liveProbe.availableBytes < STREAMING_EXHAUSTION_FLOOR_BYTES) {
                                                val msg = liveProbe.failureReason
                                                    ?: "ENOSPC: Storage exhausted during download (${liveProbe.availableBytes / (1024L * 1024L)} MB remaining)"
                                                streamingStorageExhaustedReason.set(msg)
                                                streamWatchJob.cancel(CancellationException(msg))
                                                return@downloadTrackUsingUnifiedProviders
                                            }
                                        }
                                        val prevWifiCheck = lastStreamWifiCheckMs.get()
                                        if (!isTemp && downloadedBytes > 0L && now - prevWifiCheck >= 2_000L && lastStreamWifiCheckMs.compareAndSet(prevWifiCheck, now)) {
                                            if (settingsRepository.settings.value.downloadOverWifiOnly) {
                                                val midNetGate = evaluateWifiOnlyNetworkPolicy()
                                                if (!midNetGate.allowed) {
                                                    val msg = midNetGate.blockedReason ?: "Wi-Fi Only downloads enabled — Wi-Fi disconnected mid-download"
                                                    streamingWifiBlockedReason.set(msg)
                                                    streamWatchJob.cancel(CancellationException(msg))
                                                    return@downloadTrackUsingUnifiedProviders
                                                }
                                            }
                                        }
                                        val nextState = if (downloadedBytes > 128 * 1024L) {
                                            ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK
                                        } else {
                                            ProgressiveSessionState.DOWNLOADING
                                        }
                                        // Publish session progress at the same 250ms cadence as the
                                        // DB update below (was: copy + notify per chunk callback),
                                        // but publish immediately on the AVAILABLE_FOR_PLAYBACK
                                        // transition so progressive playback stays prompt.
                                        if (nextState != lastPublishedSessionState || now - lastSessionUpdateMs >= 250L) {
                                            lastSessionUpdateMs = now
                                            lastPublishedSessionState = nextState
                                            ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                                                current.copy(
                                                    downloadedBytes = downloadedBytes,
                                                    expectedTotalBytes = effectiveTotal,
                                                    state = nextState
                                                )
                                            }
                                        }

                                        if (now - lastDbUpdate >= 250) {
                                            lastDbUpdate = now
                                            val currentProg = 0.15f + ((downloadedBytes.toFloat() / effectiveTotal.coerceAtLeast(1L)) * 0.70f).coerceIn(0f, 0.70f)
                                            if (!isTemp) {
                                                postDownloadNotification(taskId, title, artist, (currentProg * 100).toInt())
                                            }
                                            scope.safeLaunch("DownloadProgressUpdate", Dispatchers.IO) {
                                                if (!activeDownloadJobs.containsKey(taskId)) return@safeLaunch
                                                downloadDao.updateDownloadProgressIfActive(
                                                    taskId = taskId,
                                                    progress = currentProg,
                                                    speedKbps = speedKbps,
                                                    downloadedBytes = downloadedBytes,
                                                    totalBytes = effectiveTotal
                                                )
                                            }
                                        }
                                    }
                                }
                            } finally {
                                streamWatchJob.complete()
                            }
                        }
                    } catch (ce: CancellationException) {
                        streamingWifiBlockedReason.get()?.let { throw WifiOnlyBlockedException(it) }
                        val exhaustMsg = streamingStorageExhaustedReason.get()
                        if (exhaustMsg != null) {
                            throw StoragePreflightException(exhaustMsg)
                        }
                        throw ce
                    }.also {
                        streamingWifiBlockedReason.get()?.let { throw WifiOnlyBlockedException(it) }
                        val exhaustMsg = streamingStorageExhaustedReason.get()
                        if (exhaustMsg != null) {
                            throw StoragePreflightException(exhaustMsg)
                        }
                    }
                    val unifiedResult = extractionOutcome

                    if (unifiedResult.success && unifiedResult.downloadedFile != null) {
                        finalDownloadedFile = unifiedResult.downloadedFile
                        tempDownloadingFile = unifiedResult.downloadedFile
                        downloadedTempFile = unifiedResult.downloadedFile
                        if (unifiedResult.downloadedFile.absolutePath != isolatedTempFile.absolutePath) {
                            ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                                current.copy(tempFile = unifiedResult.downloadedFile)
                            }
                        }
                        if (downloadedTempFile.exists() && FlacStreamBufferManager.isValidAudioFile(downloadedTempFile)) {
                            break
                        }
                    } else {
                        val classified = unifiedResult.errorCategory.takeUnless {
                            it == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE ||
                                it == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNKNOWN
                        } ?: com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyFromMessage(unifiedResult.errorMessage)
                        lastErrorCategory = classified
                        lastExtractionError = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.formatUserError(
                            category = classified,
                            rawDetail = unifiedResult.errorMessage
                        )
                        if (effectiveStreamUrl.isNotBlank() &&
                            (classified == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_403 ||
                                classified == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL)
                        ) {
                            com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.invalidateStreamUrl(effectiveStreamUrl)
                            effectiveStreamUrl = ""
                        }
                        if (!classified.isRetryable) {
                            break
                        }
                    }
                }

                if (downloadedTempFile.exists() &&
                    com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.validateCachedAudioFile(
                        downloadedTempFile,
                        durationSeconds
                    )
                ) {
                    val detectedType = FlacStreamBufferManager.detectAudioContainerByMagicBytes(downloadedTempFile)
                    val ext = if (detectedType != FlacStreamBufferManager.AudioContainerType.UNKNOWN) {
                        detectedType.extension
                    } else if (targetExt.isNotBlank()) {
                        targetExt
                    } else {
                        "flac"
                    }
                    formatString = ext.uppercase()

                    val retriever = MediaMetadataRetriever()
                    var decodeSuccess = false
                    try {
                        retriever.setDataSource(downloadedTempFile.absolutePath)
                        val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        val durationMs = durationStr?.toLongOrNull() ?: 0L
                        if (durationMs > 0) {
                            finalDuration = (durationMs / 1000).toInt()
                            decodeSuccess = true
                        } else {
                            decodeSuccess = FlacStreamBufferManager.isValidAudioFile(downloadedTempFile)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - decodeValidation")
                        Log.e("DownloadRepo", "Decoder validation notice: ${e.message}")
                        decodeSuccess = FlacStreamBufferManager.isValidAudioFile(downloadedTempFile)
                    } finally {
                        try { retriever.release() } catch (e: Exception) {
                            ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - retrieverRelease")
                        }
                    }

                    if (decodeSuccess) {
                        isValid = true
                    }
                }

                if (isValid) {
                    // Step 5: Embed ALL tags directly on the isolated temp file BEFORE publishing
                    downloadDao.updateTask(
                        task.copy(
                            taskId = taskId,
                            status = DownloadStatus.EMBEDDING_TAGS,
                            progress = 0.90f,
                            speedKbps = 850f
                        )
                    )

                    var tagResult = com.anuj.obsidian.data.local.TagResult(
                        success = false,
                        criticalTagsVerified = false,
                        artworkEmbedded = false,
                        lyricsEmbedded = false,
                        details = "Not attempted",
                        detectedFormat = formatString.lowercase()
                    )

                    val effectiveArtUrl = if (albumArtUrl.isNotBlank() && !albumArtUrl.contains("picsum.photos") && albumArtUrl != "NO_ART") {
                        albumArtUrl
                    } else {
                        ""
                    }

                    try {
                        val shouldEmbedLyrics = settings.embedLyrics
                        val effectiveLyrics = if (shouldEmbedLyrics) fetchedLyrics else ""

                        tagResult = ModernAudioTagger.embedAllTagsDetailed(
                            context = context,
                            sourceFilePath = downloadedTempFile.absolutePath,
                            title = title,
                            artist = artist,
                            album = album,
                            genre = genre.ifBlank { "Lossless Master" },
                            year = releaseDate.ifBlank { "2024" },
                            lyrics = effectiveLyrics,
                            artworkUrl = effectiveArtUrl,
                            trackNumber = trackNumber,
                            isrc = isrc
                        )

                        Log.d("DownloadRepo", "ModernAudioTagger result for $title: success=${tagResult.success}, critical=${tagResult.criticalTagsVerified}, art=${tagResult.artworkEmbedded}, details=${tagResult.details}")
                    } catch (e: Throwable) {
                        ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - embedTags")
                        Log.e("DownloadRepo", "Metadata embedding exception: ${e.message}")
                        tagResult = tagResult.copy(
                            success = false,
                            criticalTagsVerified = false,
                            details = "Metadata error: ${e.message}"
                        )
                    }

                    // Step 6: Publish the verified tagged file to the final destination without overwriting existing permanent downloads
                    val baseTargetFilename = if (localAudioFile.name.endsWith(".${formatString.lowercase()}", ignoreCase = true)) {
                        localAudioFile.name
                    } else {
                        localAudioFile.nameWithoutExtension + ".${formatString.lowercase()}"
                    }
                    var targetFilename = baseTargetFilename
                    if (!isTemp) {
                        // Reserve the destination name atomically so two concurrent downloads of
                        // the same track cannot both pick it and overwrite each other later.
                        val reserved = reserveUniqueTargetFile(
                            dir = musicDir,
                            baseFilename = baseTargetFilename,
                            alsoCheck = if (destMode == "SYSTEM_MUSIC") listOf(publicMusicDir) else emptyList()
                        )
                        reservedTargetFile = reserved
                        targetFilename = reserved.name
                    }

                    val mimeType = when (formatString.lowercase()) {
                        "flac" -> "audio/flac"
                        "wav" -> "audio/wav"
                        "mp3" -> "audio/mpeg"
                        "m4a" -> "audio/mp4"
                        "ogg" -> "audio/ogg"
                        "opus" -> "audio/opus"
                        "webm" -> "audio/webm"
                        else -> "audio/*"
                    }

                    var safExportWarning: String? = null
                    val expectedPublishedBytes = downloadedTempFile.length()
                    if (!downloadedTempFile.exists() || expectedPublishedBytes <= 0L) {
                        throw IllegalStateException("Downloaded temp file was empty or missing prior to final publish")
                    }

                    if (isTemp) {
                        var tempFinal = File(musicDir, targetFilename)
                        var tempCounter = 1
                        while (com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.isFileProtected(tempFinal) && tempCounter <= 20) {
                            val base = targetFilename.substringBeforeLast(".")
                            val ext = targetFilename.substringAfterLast(".", formatString.lowercase())
                            tempFinal = File(musicDir, "$base ($tempCounter).$ext")
                            tempCounter++
                        }
                        com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.acquireActiveWrite(tempFinal)
                        try {
                            // Stage+fsync+atomic rename: a kill mid-copy must never leave a
                            // partial file at the final cache path.
                            if (!publishFileAtomically(downloadedTempFile, tempFinal, expectedPublishedBytes)) {
                                runCatching { tempFinal.delete() }
                                throw java.io.IOException("Incomplete temporary audio cache write (${tempFinal.length()} / $expectedPublishedBytes bytes)")
                            }
                        } catch (t: Throwable) {
                            // Never leave a partial cache file behind for playback to pick up.
                            runCatching { tempFinal.delete() }
                            throw t
                        } finally {
                            com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.releaseActiveWrite(tempFinal)
                        }
                        finalDestinationPath = tempFinal.absolutePath
                        realFileSizeMb = tempFinal.length() / (1024f * 1024f)
                    } else {
                        var publishedViaMediaStore = false
                        var mediaStorePublishedSize = 0L
                        if (destMode == "SYSTEM_MUSIC" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            var mediaUri: Uri? = null
                            try {
                                val contentValues = ContentValues().apply {
                                    put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, targetFilename)
                                    put(android.provider.MediaStore.Audio.Media.TITLE, title)
                                    put(android.provider.MediaStore.Audio.Media.ARTIST, artist)
                                    put(android.provider.MediaStore.Audio.Media.ALBUM, album)
                                    put(android.provider.MediaStore.Audio.Media.MIME_TYPE, mimeType)
                                    put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Auvelis")
                                    put(android.provider.MediaStore.Audio.Media.IS_PENDING, 1)
                                }
                                mediaUri = context.contentResolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
                                if (mediaUri != null) {
                                    val copiedBytes = context.contentResolver.openOutputStream(mediaUri)?.use { outStream ->
                                        downloadedTempFile.inputStream().use { inStream ->
                                            inStream.copyTo(outStream).also { outStream.flush() }
                                        }
                                    } ?: -1L
                                    if (copiedBytes != expectedPublishedBytes) {
                                        throw java.io.IOException("Incomplete MediaStore stream copy ($copiedBytes / $expectedPublishedBytes bytes)")
                                    }
                                    // Only un-hide the entry once the full payload is written; a failed
                                    // finalize must never leave a half-published file visible as completed.
                                    val finalized = context.contentResolver.update(
                                        mediaUri,
                                        ContentValues().apply {
                                            put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0)
                                        },
                                        null,
                                        null
                                    )
                                    if (finalized <= 0) {
                                        throw java.io.IOException("Failed to finalize MediaStore entry (IS_PENDING not cleared)")
                                    }
                                    mediaStorePublishedSize = copiedBytes

                                    val directPublicFile = File(publicMusicDir, targetFilename)
                                    if (directPublicFile.exists() && directPublicFile.length() == expectedPublishedBytes) {
                                        finalDestinationPath = directPublicFile.absolutePath
                                    } else {
                                        try {
                                            context.contentResolver.query(mediaUri, arrayOf(android.provider.MediaStore.Audio.Media.DATA), null, null, null)?.use { cursor ->
                                                if (cursor.moveToFirst()) {
                                                    val dataIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DATA)
                                                    if (dataIdx != -1) {
                                                        val resolvedPath = cursor.getString(dataIdx)
                                                        if (!resolvedPath.isNullOrBlank()) {
                                                            val resolvedFile = File(resolvedPath)
                                                            if (resolvedFile.exists() && resolvedFile.length() == expectedPublishedBytes) {
                                                                finalDestinationPath = resolvedPath
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (e: Throwable) {
                                            Log.w("DownloadRepo", "Failed to query MediaStore path: ${e.message}")
                                        }
                                    }
                                    publishedViaMediaStore = true
                                }
                            } catch (e: Throwable) {
                                if (mediaUri != null) {
                                    runCatching { context.contentResolver.delete(mediaUri, null, null) }
                                }
                                ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - mediaStorePublish")
                                Log.w("DownloadRepo", "MediaStore scoped storage publish failed, falling back to direct file: ${e.message}")
                            }
                        }

                        // Direct file write fallback or pre-Q: stage next to the destination, verify the
                        // byte count, fsync, then atomically rename so readers never see a partial file.
                        val currentResolved = finalDestinationPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        if (currentResolved == null || !currentResolved.exists() || currentResolved.length() != expectedPublishedBytes) {
                            val targetDestFile = File(musicDir, targetFilename)
                            try {
                                if (publishFileAtomically(downloadedTempFile, targetDestFile, expectedPublishedBytes)) {
                                    finalDestinationPath = targetDestFile.absolutePath
                                } else if (targetDestFile.exists() && targetDestFile.length() != expectedPublishedBytes) {
                                    runCatching { targetDestFile.delete() }
                                }
                            } catch (e: Throwable) {
                                runCatching { if (targetDestFile.exists() && targetDestFile.length() != expectedPublishedBytes) targetDestFile.delete() }
                                ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - directCopy")
                                Log.w("DownloadRepo", "Direct copy to $targetDestFile failed: ${e.message}")
                            }
                        }

                        // App-specific storage ultimate fallback to never lose audio
                        val afterDirect = finalDestinationPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        if (afterDirect == null || !afterDirect.exists() || afterDirect.length() != expectedPublishedBytes) {
                            val appFallbackFile = File(appSpecificMusicDir, targetFilename)
                            try {
                                if (publishFileAtomically(downloadedTempFile, appFallbackFile, expectedPublishedBytes)) {
                                    finalDestinationPath = appFallbackFile.absolutePath
                                } else if (appFallbackFile.exists() && appFallbackFile.length() != expectedPublishedBytes) {
                                    runCatching { appFallbackFile.delete() }
                                }
                            } catch (e: Throwable) {
                                runCatching { if (appFallbackFile.exists() && appFallbackFile.length() != expectedPublishedBytes) appFallbackFile.delete() }
                                Log.w("DownloadRepo", "App-specific storage fallback copy failed: ${e.message}")
                            }
                        }

                        val publishedFile = finalDestinationPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        val hasCompletePublishedFile = (publishedFile != null &&
                            publishedFile.exists() &&
                            publishedFile.length() == expectedPublishedBytes) ||
                            (publishedViaMediaStore && mediaStorePublishedSize == expectedPublishedBytes &&
                                finalDestinationPath.isNotBlank())
                        if (!hasCompletePublishedFile) {
                            throw java.io.IOException("ENOSPC: Published destination file is incomplete or missing ($finalDestinationPath)")
                        }
                        // Publishing may have resolved elsewhere (MediaStore or app fallback):
                        // release the unused placeholder instead of leaving a zero-byte track.
                        reservedTargetFile?.let { reserved ->
                            if (reserved.exists() && reserved.length() == 0L && reserved.absolutePath != finalDestinationPath) {
                                runCatching { reserved.delete() }
                            }
                        }
                        realFileSizeMb = ((publishedFile?.length() ?: mediaStorePublishedSize)) / (1024f * 1024f)

                        // Write sidecar .lrc if requested
                        if (settings.generateLrcFile && fetchedLyrics.isNotBlank()) {
                            try {
                                val lrcParent = publishedFile?.parentFile ?: musicDir
                                val lrcStem = publishedFile?.nameWithoutExtension ?: targetFilename.substringBeforeLast(".")
                                val lrcFile = File(lrcParent, "$lrcStem.lrc")
                                lrcFile.writeText(fetchedLyrics)
                            } catch (e: Throwable) {
                                Log.w("DownloadRepo", "Sidecar .lrc write failed: ${e.message}")
                            }
                        }

                        // Custom SAF Export
                        if (customFolderUri.isNotBlank() && (destMode == "CUSTOM_FOLDER" || destMode == "SYSTEM_MUSIC")) {
                            try {
                                val parsedSafUri = Uri.parse(customFolderUri)
                                val hasPersistedGrant = context.contentResolver.persistedUriPermissions.any {
                                    it.uri == parsedSafUri && it.isWritePermission
                                }
                                val treeDoc = DocumentFile.fromTreeUri(context, parsedSafUri)
                                if (!hasPersistedGrant || treeDoc == null || !treeDoc.exists() || !treeDoc.canWrite()) {
                                    safExportWarning = "Saved to Music/Auvelis; custom SAF folder permission expired — re-pick folder in Settings"
                                    Log.w("DownloadRepo", "Custom SAF folder write permission lost for $customFolderUri")
                                } else {
                                    val exportedDoc = treeDoc.createFile(mimeType, targetFilename)
                                    if (exportedDoc != null) {
                                        try {
                                            val safBytesCopied = context.contentResolver.openOutputStream(exportedDoc.uri)?.use { out ->
                                                downloadedTempFile.inputStream().use { input ->
                                                    input.copyTo(out).also { out.flush() }
                                                }
                                            } ?: -1L
                                            val reportedDocLength = runCatching { exportedDoc.length() }.getOrDefault(0L)
                                            if (safBytesCopied != expectedPublishedBytes ||
                                                (reportedDocLength > 0L && reportedDocLength != expectedPublishedBytes)
                                            ) {
                                                runCatching { exportedDoc.delete() }
                                                safExportWarning = "Saved to Music/Auvelis; custom SAF export incomplete ($safBytesCopied / $expectedPublishedBytes bytes)"
                                            }
                                        } catch (copyErr: Throwable) {
                                            // Never leave a partially written document visible in the user's folder.
                                            runCatching { exportedDoc.delete() }
                                            throw copyErr
                                        }
                                    } else {
                                        safExportWarning = "Saved to Music/Auvelis; unable to create file in custom SAF folder"
                                    }
                                }
                            } catch (e: Throwable) {
                                ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - customSafExport")
                                Log.e("DownloadRepo", "Custom SAF export failed: ${e.message}")
                                safExportWarning = if (isDiskFullError(e)) {
                                    "Custom folder storage full; saved to Music/Auvelis"
                                } else {
                                    "Custom folder access failed — re-pick folder in Settings"
                                }
                            }
                        }

                        // Notify MediaScanner
                        try {
                            MediaScannerConnection.scanFile(context, arrayOf(finalDestinationPath), arrayOf(mimeType), null)
                        } catch (e: Throwable) {
                            Log.w("DownloadRepo", "MediaScanner scanFile failed: ${e.message}")
                        }
                    }

                    // Clean up isolated temp file
                    try {
                        if (downloadedTempFile.exists() && downloadedTempFile.absolutePath != finalDestinationPath) {
                            downloadedTempFile.delete()
                        }
                    } catch (e: Throwable) {
                        Log.w("DownloadRepo", "Temp file deletion failed: ${e.message}")
                    }

                    // Verify TITLE + ARTIST on final published file via MediaMetadataRetriever
                    val (finalVerified, finalVerifyDetails) = ModernAudioTagger.verifyFinalFileTags(context, finalDestinationPath, title, artist)
                    val effectiveCriticalTags = tagResult.criticalTagsVerified && finalVerified

                    // Update task status reflecting embedding outcome & SAF export warnings
                    val finalStatus = if (effectiveCriticalTags) DownloadStatus.COMPLETED else DownloadStatus.COMPLETED_WITHOUT_TAGS
                    val baseError = if (effectiveCriticalTags) {
                        if (!tagResult.artworkEmbedded && effectiveArtUrl.isNotBlank()) "Cover art unavailable; text tags OK" else null
                    } else {
                        if (!finalVerified) {
                            finalVerifyDetails
                        } else {
                            tagResult.details.ifBlank { "Critical metadata (title/artist) could not be verified on final file" }
                        }
                    }
                    val finalError = listOfNotNull(baseError?.takeIf { it.isNotBlank() }, safExportWarning?.takeIf { it.isNotBlank() })
                        .joinToString(" • ")
                        .takeIf { it.isNotBlank() }

                    if (isTemp) {
                        recentDownloadRequests.remove(taskId)
                        downloadDao.deleteTaskById(taskId)
                    } else {
                        downloadDao.updateTask(
                            task.copy(
                                taskId = taskId,
                                status = finalStatus,
                                progress = 1.0f,
                                speedKbps = 0f,
                                errorMessage = finalError
                            )
                        )
                    }

                    var resolvedArtUrl = albumArtUrl
                    if (resolvedArtUrl.isBlank() && finalDestinationPath.isNotBlank()) {
                        try {
                            val mmr = MediaMetadataRetriever()
                            try {
                                mmr.setDataSource(finalDestinationPath)
                                val rawPic = mmr.embeddedPicture
                                if (rawPic != null && rawPic.isNotEmpty()) {
                                    val artCacheDir = File(context.cacheDir, "DirectArtCache").apply { mkdirs() }
                                    val thumbFile = File(artCacheDir, "art_dl_${System.currentTimeMillis()}.jpg")
                                    AudioMetadataExtractor.saveOptimizedAlbumArt(rawPic, thumbFile)
                                    if (thumbFile.exists() && thumbFile.length() > 64L) {
                                        resolvedArtUrl = thumbFile.absolutePath
                                    }
                                }
                            } finally {
                                try { mmr.release() } catch (e: Exception) {
                                    ObsidianCrashLogger.logWarning("DownloadRepo", "Failed to release MMR in startDownload: ${e.message}")
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload.artExtract")
                        }
                    }
                    if (resolvedArtUrl.isBlank()) {
                        resolvedArtUrl = ""
                    }

                    val realExtracted = try {
                        val finalFile = File(finalDestinationPath)
                        if (finalFile.exists()) {
                            AudioMetadataExtractor.extract(
                                context = context,
                                uri = Uri.fromFile(finalFile),
                                fallbackName = finalFile.name,
                                docFile = null,
                                localFilePath = finalDestinationPath
                            )
                        } else null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload.extractRealMetadata")
                        null
                    }

                    val fmtLower = formatString.lowercase()
                    val isLosslessAudio = fmtLower == "flac" || fmtLower == "wav" || fmtLower == "alac" || fmtLower == "dsf" || fmtLower == "dff"

                    val finalSampleRate = realExtracted?.sampleRate?.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) }
                        ?: if (fmtLower == "ogg" || fmtLower == "opus") "48.0 kHz" else "44.1 kHz"

                    val finalBitDepth = if (isLosslessAudio) {
                        realExtracted?.bitDepth?.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) } ?: "16-bit"
                    } else {
                        "" // Lossy compressed audio has NO bit depth
                    }

                    val finalBitrate = if (realExtracted != null && realExtracted.bitrateKbps > 0) {
                        realExtracted.bitrateKbps
                    } else if (isLosslessAudio) {
                        956
                    } else {
                        320
                    }

                    if (realExtracted != null && realExtracted.durationSeconds > 0) {
                        finalDuration = realExtracted.durationSeconds
                    }

                    val finalProviderSource = if (isTemp) "Temp Stream" else if (providerSource.isNotBlank()) providerSource else "Obsidian Library"

                    val downloadedTrack = DownloadedTrack(
                        id = 0L,
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = finalDuration,
                        format = formatString,
                        bitDepth = finalBitDepth,
                        sampleRate = finalSampleRate,
                        bitrateKbps = finalBitrate,
                        albumArtUrl = resolvedArtUrl,
                        localFilePath = finalDestinationPath,
                        fileSizeMb = realFileSizeMb,
                        lyrics = fetchedLyrics,
                        isrc = isrc.trim(),
                        releaseDate = releaseDate.ifBlank { "2024" },
                        genre = genre.ifBlank { "Audio" },
                        providerSource = finalProviderSource,
                        isFavorite = false,
                        dateAddedTimestamp = System.currentTimeMillis()
                    )

                    ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                        current.copy(state = ProgressiveSessionState.COMPLETED)
                    }

                    if (!isTemp) {
                        // Keep request metadata while tags are unverified so retryTagging can reuse genre/year/track number.
                        if (finalStatus == DownloadStatus.COMPLETED) recentDownloadRequests.remove(taskId)
                        trackDao.insertTrack(downloadedTrack)
                        postDownloadNotification(taskId, title, artist, 100, completed = true)
                        try {
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(finalDestinationPath),
                                arrayOf("audio/*"),
                                null
                            )
                        } catch (e: Exception) {
                            ObsidianCrashLogger.logWarning("DownloadRepo", "MediaScanner scanFile notice: ${e.message}")
                        }
                        onComplete?.invoke(finalDestinationPath)
                    } else {
                        onComplete?.invoke(finalDestinationPath)
                    }
                } else {
                    if (!isTemp) {
                        postDownloadNotification(taskId, title, artist, 0, failed = true)
                    }
                    ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                        current.copy(
                            state = ProgressiveSessionState.FAILED,
                            error = "Validation failed"
                        )
                    }
                    try {
                        val tFile = tempDownloadingFile
                        if (tFile != null && tFile.exists()) {
                            tFile.delete()
                        }
                    } catch (e: Exception) {
                        ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - deleteTemp")
                    }

                    if (isTemp) {
                        recentDownloadRequests.remove(taskId)
                        withContext(NonCancellable) {
                            downloadDao.deleteTaskById(taskId)
                        }
                    } else {
                        downloadDao.updateTask(
                            task.copy(
                                taskId = taskId,
                                status = DownloadStatus.FAILED,
                                progress = 0f,
                                speedKbps = 0f,
                                errorMessage = lastExtractionError.ifBlank {
                                    "Unable to fetch or validate complete audio stream. Please retry."
                                }
                            )
                        )
                    }
                }
            } catch (e: Throwable) {
                val diskFull = isDiskFullError(e)
                val errorCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyThrowable(e)
                val sanitizedMessage = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.sanitizeDiagnosticMessage(e.message)
                val friendlyError = when {
                    diskFull -> "Storage full (ENOSPC) — free up space and retry download"
                    e is SecurityException -> "Folder permission denied — re-pick your download folder in Settings"
                    e is WifiOnlyBlockedException -> sanitizedMessage.ifBlank { "Wi-Fi Only downloads enabled" }
                    errorCategory != com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNKNOWN &&
                        errorCategory != com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.NONE ->
                        com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.formatUserError(errorCategory, sanitizedMessage)
                    else -> sanitizedMessage.ifBlank { "Download failed" }
                }
                if (!isTemp && e !is CancellationException) {
                    postDownloadNotification(taskId, title, if (diskFull) "Storage full — free up space" else artist, 0, failed = true)
                }
                ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                    current.copy(
                        state = if (e is CancellationException) ProgressiveSessionState.CANCELLED else ProgressiveSessionState.FAILED,
                        error = friendlyError
                    )
                }
                try {
                    val tFile = tempDownloadingFile
                    if (tFile != null) {
                        if (tFile.exists()) {
                            tFile.delete()
                        }
                        val stemPrefix = tFile.nameWithoutExtension
                        tFile.parentFile?.listFiles()?.forEach { sibling ->
                            if (sibling.isFile &&
                                sibling.name.startsWith(stemPrefix) &&
                                !com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.isFileProtected(sibling)
                            ) {
                                runCatching { sibling.delete() }
                            }
                        }
                    }
                    // The name reservation is only consumed by a successful rename; on any
                    // failure or cancellation the zero-byte placeholder must not linger.
                    reservedTargetFile?.let { reserved ->
                        if (reserved.exists() && reserved.length() == 0L) {
                            reserved.delete()
                        }
                    }
                } catch (cleanupErr: Exception) {
                    ObsidianCrashLogger.logException(cleanupErr, "DownloadRepository.startDownload - cleanupTemp")
                }

                if (e is CancellationException || isTemp) {
                    if (!isTemp) cancelDownloadNotification(taskId)
                    recentDownloadRequests.remove(taskId)
                    withContext(NonCancellable) {
                        downloadDao.deleteTaskById(taskId)
                    }
                } else {
                    downloadDao.updateTask(
                        task.copy(
                            taskId = taskId,
                            status = DownloadStatus.FAILED,
                            progress = 0f,
                            speedKbps = 0f,
                            errorMessage = friendlyError
                        )
                    )
                }
            } finally {
                val exitingJob = activeDownloadJobs.remove(taskId)
                // Safety net: never leave an active protection entry lingering if the task exited abnormally
                ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                    if (current.state == ProgressiveSessionState.DOWNLOADING ||
                        current.state == ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK
                    ) {
                        current.copy(
                            state = if (exitingJob?.isCancelled == true) {
                                ProgressiveSessionState.CANCELLED
                            } else {
                                ProgressiveSessionState.FAILED
                            }
                        )
                    } else {
                        current
                    }
                }
                if (acquiredConcurrencyPermit) {
                    downloadConcurrencyGate.release()
                }
                try {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                } catch (e: Throwable) {
                    Log.d("DownloadRepo", "WakeLock release notice: ${e.message}")
                }
                try {
                    if (wifiLock?.isHeld == true) wifiLock.release()
                } catch (e: Throwable) {
                    Log.d("DownloadRepo", "WifiLock release notice: ${e.message}")
                }
            }
        }
    }

    suspend fun clearCompletedDownloads() {
        downloadDao.clearCompletedTasks()
    }

    suspend fun cancelDownload(taskId: Long) {
        activeDownloadJobs.remove(taskId)?.cancel()
        recentDownloadRequests.remove(taskId)
        ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
            current.copy(state = ProgressiveSessionState.CANCELLED)
        }
        cancelDownloadNotification(taskId)
        downloadDao.deleteTaskById(taskId)
    }

    suspend fun retryDownload(taskId: Long): Boolean = withContext(Dispatchers.IO) {
        if (activeDownloadJobs[taskId]?.isActive == true) {
            return@withContext false
        }
        if (!inFlightRetryTaskIds.add(taskId)) {
            return@withContext false
        }
        try {
            val task = downloadDao.getTaskById(taskId) ?: return@withContext false
            val savedReq = recentDownloadRequests.remove(taskId)
            val prevCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.classifyFromMessage(task.errorMessage)
            cancelDownloadNotification(taskId)
            downloadDao.deleteTaskById(taskId)
            if (savedReq != null) {
                val shouldInvalidateUrl = savedReq.streamUrl.isNotBlank() &&
                    (prevCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.HTTP_403 ||
                        prevCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.INVALID_MEDIA_URL)
                if (shouldInvalidateUrl) {
                    com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.invalidateStreamUrl(savedReq.streamUrl)
                }
                startDownload(
                    title = savedReq.title,
                    artist = savedReq.artist,
                    album = savedReq.album,
                    albumArtUrl = savedReq.albumArtUrl,
                    quality = savedReq.quality,
                    lyrics = savedReq.lyrics,
                    isrc = savedReq.isrc,
                    streamUrl = if (shouldInvalidateUrl) "" else savedReq.streamUrl,
                    durationSeconds = savedReq.durationSeconds,
                    isTemp = savedReq.isTemp,
                    releaseDate = savedReq.releaseDate,
                    genre = savedReq.genre,
                    trackNumber = savedReq.trackNumber,
                    providerSource = savedReq.providerSource,
                    sourceTrackId = savedReq.sourceTrackId
                )
            } else {
                startDownload(
                    title = task.title,
                    artist = task.artist,
                    album = task.album,
                    albumArtUrl = task.albumArtUrl,
                    quality = task.quality,
                    isrc = task.isrc,
                    providerSource = task.provider
                )
            }
            true
        } finally {
            inFlightRetryTaskIds.remove(taskId)
        }
    }

    suspend fun retryAllFailedDownloads(): Int = withContext(Dispatchers.IO) {
        val failedTasks = downloadDao.getFailedTasks()
        var retried = 0
        for (failedTask in failedTasks) {
            if (retryDownload(failedTask.taskId)) {
                retried++
            }
        }
        retried
    }

    suspend fun retryTagging(taskId: Long): Boolean = withContext(Dispatchers.IO) {
        val task = downloadDao.getTaskById(taskId) ?: return@withContext false
        downloadDao.updateTask(
            task.copy(
                status = DownloadStatus.EMBEDDING_TAGS,
                errorMessage = null
            )
        )

        val safeArtist = task.artist.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
        val safeTitle = task.title.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
        val settings = settingsRepository.settings.value
        val targetExt = settings.downloadFormat.lowercase().ifBlank { "flac" }

        val auvelisMusicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Auvelis")
        val publicMusicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Obsidian")
        val appSpecificMusicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "Music")
        val legacyDirs = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                ?.listFiles()
                ?.filter {
                    it.isDirectory && (
                        it.name.startsWith("auvelis", ignoreCase = true) ||
                            it.name.startsWith("obsidian", ignoreCase = true)
                        )
                }
                ?: emptyList()
        }.getOrDefault(emptyList())

        val candidateFiles = mutableListOf<File>()
        for (dir in (listOf(auvelisMusicDir, publicMusicDir, appSpecificMusicDir) + legacyDirs).distinct()) {
            if (dir.exists()) {
                candidateFiles.add(File(dir, "$safeArtist - $safeTitle.$targetExt"))
                candidateFiles.add(File(dir, "${task.title}.$targetExt"))
                for (alt in listOf("flac", "mp3", "m4a", "ogg", "wav")) {
                    candidateFiles.add(File(dir, "$safeArtist - $safeTitle.$alt"))
                    candidateFiles.add(File(dir, "${task.title}.$alt"))
                }
                // Fallback scan must match both artist and title tokens, otherwise "Love" could tag "Love Story".
                try {
                    val normTitle = normalizeForTagMatch(safeTitle)
                    val normArtist = normalizeForTagMatch(safeArtist)
                    if (normTitle.isNotEmpty()) {
                        dir.listFiles()?.filter { f ->
                            if (!f.isFile || f.extension.lowercase() !in setOf("flac", "mp3", "m4a", "ogg", "wav", "opus", "aac")) return@filter false
                            val n = normalizeForTagMatch(f.nameWithoutExtension)
                            (normArtist.isNotEmpty() && n.contains(normArtist) && n.contains(normTitle)) ||
                                n == normTitle || n == normalizeForTagMatch("$safeArtist $safeTitle")
                        }?.let { candidateFiles.addAll(it) }
                    }
                } catch (e: Throwable) {
                    Log.w("DownloadRepo", "Directory file list scan failed: ${e.message}")
                }
            }
        }

        val targetFile = candidateFiles.firstOrNull { it.exists() && it.length() > 0 }
        if (targetFile == null) {
            downloadDao.updateTask(
                task.copy(
                    status = DownloadStatus.COMPLETED_WITHOUT_TAGS,
                    errorMessage = "Audio file not found in storage to retry tags"
                )
            )
            return@withContext false
        }

        val lyrics = MusicApiService.fetchLyrics(task.title, task.artist, task.album)
        // Prefer the original request's album metadata; blanks leave whatever the file already has
        // instead of overwriting it with placeholder genre/year/track values.
        val savedRequest = recentDownloadRequests[task.taskId]
        val tagResult = ModernAudioTagger.embedAllTagsDetailed(
            context = context,
            sourceFilePath = targetFile.absolutePath,
            title = task.title,
            artist = task.artist,
            album = task.album,
            genre = savedRequest?.genre.orEmpty(),
            year = savedRequest?.releaseDate.orEmpty(),
            lyrics = if (settings.embedLyrics) lyrics else "",
            artworkUrl = task.albumArtUrl,
            trackNumber = savedRequest?.trackNumber ?: 0,
            isrc = task.isrc
        )

        if (tagResult.criticalTagsVerified) {
            val finalErr = if (!tagResult.artworkEmbedded && task.albumArtUrl.isNotBlank()) "Cover art unavailable; text tags OK" else null
            downloadDao.updateTask(
                task.copy(
                    status = DownloadStatus.COMPLETED,
                    errorMessage = finalErr
                )
            )
        } else {
            downloadDao.updateTask(
                task.copy(
                    status = DownloadStatus.COMPLETED_WITHOUT_TAGS,
                    errorMessage = tagResult.details.ifBlank { "Metadata verification failed after retry" }
                )
            )
        }
        // Entry is only retained for unverified-tag rows; nothing else will clear it.
        recentDownloadRequests.remove(task.taskId)
        tagResult.criticalTagsVerified
    }
}

private fun normalizeForTagMatch(value: String): String =
    value.lowercase().filter { it.isLetterOrDigit() }
