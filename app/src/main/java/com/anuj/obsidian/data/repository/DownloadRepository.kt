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

    private fun hasMinimumFreeStorageBytes(targetDir: File, minBytes: Long = 25L * 1024L * 1024L): Boolean {
        return runCatching {
            val probeDir = if (targetDir.exists()) targetDir else (targetDir.parentFile ?: context.filesDir)
            val stat = android.os.StatFs(probeDir.absolutePath)
            stat.availableBytes >= minBytes
        }.getOrDefault(true)
    }

    private fun isDiskFullError(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            val msg = cur.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space left", ignoreCase = true) ||
                msg.contains("not enough space", ignoreCase = true)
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
            val notifId = 3000 + (taskId % 1000).toInt()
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
            val notifId = 3000 + (taskId % 1000).toInt()
            nm.cancel(notifId)
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "cancelDownloadNotification failed: ${e.message}")
        }
    }

    private fun isWifiOrUnmeteredConnected(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return true
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (e: Throwable) {
            Log.w("DownloadRepo", "isWifiOrUnmeteredConnected check failed: ${e.message}")
            true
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
                if (!isTemp && preflightSettings.downloadOverWifiOnly && !isWifiOrUnmeteredConnected()) {
                    throw WifiOnlyBlockedException("Wi-Fi Only downloads enabled — connect to Wi-Fi or disable in Settings")
                }

                // Preflight disk-space check before opening remote download stream
                val storageCheckDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
                if (!hasMinimumFreeStorageBytes(storageCheckDir)) {
                    throw java.io.IOException("ENOSPC: Not enough free storage space to download track")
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

                // Step 2: Provider handshake & prepare local storage target with custom naming
                downloadDao.updateTask(
                    task.copy(
                        taskId = taskId,
                        status = DownloadStatus.CONNECTING_PROVIDER,
                        progress = 0.15f,
                        speedKbps = 2400f
                    )
                )

                val safeArtist = artist.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
                val safeTitle = title.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()
                val safeAlbum = album.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim()

                val settings = settingsRepository.settings.value
                val userNamingPattern = settings.filenameFormat.ifBlank { "{artist} - {title}" }
                val formattedBaseName = userNamingPattern
                    .replace("{artist}", safeArtist)
                    .replace("{title}", safeTitle)
                    .replace("{album}", safeAlbum)
                    .replace("{trackNumber}", "01")
                    .ifBlank { "$safeArtist - $safeTitle" }

                val targetExt = settings.downloadFormat.lowercase().ifBlank { "flac" }
                val fullFilename = if (formattedBaseName.endsWith(".$targetExt", ignoreCase = true)) formattedBaseName else "$formattedBaseName.$targetExt"

                val customFolderUri = settings.customDownloadFolderUri
                val customPath = settings.storagePath

                val appSpecificMusicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "Music")
                appSpecificMusicDir.mkdirs()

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

                val musicDir = if (isTemp) {
                    File(context.cacheDir, "TempMusic").apply { mkdirs() }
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
                val is192k = quality.contains("192")
                val is96k = quality.contains("96")
                val estimatedBytes = if (is192k) 65L * 1024 * 1024 else if (is96k) 42L * 1024 * 1024 else 28L * 1024 * 1024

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
                        if (settingsRepository.settings.value.downloadOverWifiOnly && !isWifiOrUnmeteredConnected()) {
                            throw WifiOnlyBlockedException("Wi-Fi Only downloads enabled — connect to Wi-Fi or disable in Settings")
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
                    val unifiedResult = com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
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
                        val nextState = if (downloadedBytes > 128 * 1024L) {
                            ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK
                        } else {
                            ProgressiveSessionState.DOWNLOADING
                        }
                        ProgressiveDownloadSessionRegistry.updateSession(taskId) { current ->
                            current.copy(
                                downloadedBytes = downloadedBytes,
                                expectedTotalBytes = effectiveTotal,
                                state = nextState
                            )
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

                    if (unifiedResult.success && unifiedResult.downloadedFile != null) {
                        finalDownloadedFile = unifiedResult.downloadedFile
                        tempDownloadingFile = unifiedResult.downloadedFile
                        downloadedTempFile = unifiedResult.downloadedFile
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
                        var publishCounter = 1
                        while (File(musicDir, targetFilename).exists() ||
                            (destMode == "SYSTEM_MUSIC" && File(publicMusicDir, targetFilename).exists())
                        ) {
                            val base = baseTargetFilename.substringBeforeLast(".")
                            val ext = baseTargetFilename.substringAfterLast(".", formatString.lowercase())
                            targetFilename = "$base ($publishCounter).$ext"
                            publishCounter++
                        }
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
                    if (isTemp) {
                        val tempFinal = File(musicDir, targetFilename)
                        com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.acquireActiveWrite(tempFinal)
                        try {
                            downloadedTempFile.copyTo(tempFinal, overwrite = true)
                        } finally {
                            com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.releaseActiveWrite(tempFinal)
                        }
                        finalDestinationPath = tempFinal.absolutePath
                        realFileSizeMb = tempFinal.length() / (1024f * 1024f)
                    } else {
                        var publishedViaMediaStore = false
                        if (destMode == "SYSTEM_MUSIC" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
                                val mediaUri = context.contentResolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
                                if (mediaUri != null) {
                                    context.contentResolver.openOutputStream(mediaUri)?.use { outStream ->
                                        downloadedTempFile.inputStream().use { inStream ->
                                            inStream.copyTo(outStream)
                                        }
                                    }
                                    contentValues.clear()
                                    contentValues.put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0)
                                    context.contentResolver.update(mediaUri, contentValues, null, null)

                                    val directPublicFile = File(publicMusicDir, targetFilename)
                                    if (directPublicFile.exists() && directPublicFile.length() > 0) {
                                        finalDestinationPath = directPublicFile.absolutePath
                                    } else {
                                        try {
                                            context.contentResolver.query(mediaUri, arrayOf(android.provider.MediaStore.Audio.Media.DATA), null, null, null)?.use { cursor ->
                                                if (cursor.moveToFirst()) {
                                                    val dataIdx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DATA)
                                                    if (dataIdx != -1) {
                                                        val resolvedPath = cursor.getString(dataIdx)
                                                        if (!resolvedPath.isNullOrBlank() && File(resolvedPath).exists()) {
                                                            finalDestinationPath = resolvedPath
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (e: Throwable) {
                                            Log.w("DownloadRepo", "Failed to update IS_PENDING: ${e.message}")
                                        }
                                    }
                                    publishedViaMediaStore = true
                                }
                            } catch (e: Throwable) {
                                ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - mediaStorePublish")
                                Log.w("DownloadRepo", "MediaStore scoped storage publish failed, falling back to direct file: ${e.message}")
                            }
                        }

                        // Verify temp non-empty before atomic replace/publish
                        if (!downloadedTempFile.exists() || downloadedTempFile.length() == 0L) {
                            throw IllegalStateException("Downloaded temp file was empty or missing prior to final publish")
                        }

                        // Direct file write fallback or pre-Q
                        if (finalDestinationPath.isBlank() || !File(finalDestinationPath).exists()) {
                            val targetDestFile = File(musicDir, targetFilename)
                            try {
                                downloadedTempFile.copyTo(targetDestFile, overwrite = true)
                                if (targetDestFile.exists() && targetDestFile.length() > 0) {
                                finalDestinationPath = targetDestFile.absolutePath
                                }
                            } catch (e: Throwable) {
                                ObsidianCrashLogger.logException(e, "DownloadRepository.startDownload - directCopy")
                                Log.w("DownloadRepo", "Direct copy to $targetDestFile failed: ${e.message}")
                            }
                        }

                        // App-specific storage ultimate fallback to never lose audio
                        if (finalDestinationPath.isBlank() || !File(finalDestinationPath).exists()) {
                            val appFallbackFile = File(appSpecificMusicDir, targetFilename)
                            try {
                                downloadedTempFile.copyTo(appFallbackFile, overwrite = true)
                                finalDestinationPath = appFallbackFile.absolutePath
                            } catch (e: Throwable) {
                                Log.w("DownloadRepo", "App-specific storage fallback copy failed: ${e.message}")
                            }
                        }

                        val publishedFile = File(finalDestinationPath)
                        realFileSizeMb = if (publishedFile.exists()) publishedFile.length() / (1024f * 1024f) else downloadedTempFile.length() / (1024f * 1024f)

                        // Write sidecar .lrc if requested
                        if (settings.generateLrcFile && fetchedLyrics.isNotBlank()) {
                            try {
                                val lrcFile = File(publishedFile.parentFile ?: musicDir, "${publishedFile.nameWithoutExtension}.lrc")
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
                                        context.contentResolver.openOutputStream(exportedDoc.uri)?.use { out ->
                                            downloadedTempFile.inputStream().use { input ->
                                                input.copyTo(out)
                                            }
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
                        recentDownloadRequests.remove(taskId)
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
                } catch (cleanupErr: Exception) {
                    ObsidianCrashLogger.logException(cleanupErr, "DownloadRepository.startDownload - cleanupTemp")
                }

                if (e is CancellationException) {
                    cancelDownloadNotification(taskId)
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
                if (acquiredConcurrencyPermit) {
                    downloadConcurrencyGate.release()
                }
                activeDownloadJobs.remove(taskId)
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
                // Also search directory for files containing track title
                try {
                    dir.listFiles()?.filter { it.isFile && it.name.contains(safeTitle, ignoreCase = true) }?.let {
                        candidateFiles.addAll(it)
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
        val tagResult = ModernAudioTagger.embedAllTagsDetailed(
            context = context,
            sourceFilePath = targetFile.absolutePath,
            title = task.title,
            artist = task.artist,
            album = task.album,
            genre = "Lossless Master",
            year = "2024",
            lyrics = if (settings.embedLyrics) lyrics else "",
            artworkUrl = task.albumArtUrl,
            trackNumber = 1,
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
        tagResult.criticalTagsVerified
    }
}
