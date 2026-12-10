package com.anuj.obsidian.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AudioMetadataExtractor
import com.anuj.obsidian.data.local.ExtractedAudioInfo
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.safeLaunch
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class LibraryExtractionStatus(
    val isExtracting: Boolean = false,
    val phase: String = "",
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val currentLabel: String = ""
)

data class FolderSyncResult(
    val folderPathOrUri: String,
    val folderName: String,
    val addedCount: Int = 0,
    val updatedCount: Int = 0,
    val removedCount: Int = 0,
    val totalTracksInFolder: Int = 0
) {
    val hasChanges: Boolean get() = addedCount > 0 || updatedCount > 0 || removedCount > 0
}

/**
 * LibraryScannerRepository: Scans device MediaStore audio files, SAF user-selected folder trees,
 * imports local audio files directly, updates embedded ID3/FLAC audio tags, and performs database deduplication.
 *
 * Designed for zero cold-start jank: extracts and enriches tracks gently one by one at background thread priority,
 * yielding immediately while the user is actively scrolling lists.
 */
class LibraryScannerRepository(
    private val context: Context,
    private val trackDao: TrackDao,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope
) {
    private var tagSyncJob: Job? = null
    private val scanMutex = Mutex()
    private val isMediaStoreScanning = AtomicBoolean(false)
    private val isFullRescanRunning = AtomicBoolean(false)
    private val lastAutoScanAtMs = AtomicLong(0L)
    private val tagRetryCounts = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private val onDemandEnrichInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    internal fun hasFileChanged(
        existing: DownloadedTrack,
        currentSizeBytes: Long,
        currentLastModifiedMs: Long
    ): Boolean {
        val sizeChanged = currentSizeBytes > 0L &&
            abs((currentSizeBytes / (1024f * 1024f)) - existing.fileSizeMb) > 0.01f
        val modifiedNewer = currentLastModifiedMs > 0L &&
            existing.dateAddedTimestamp > 0L &&
            currentLastModifiedMs > existing.dateAddedTimestamp + 2_000L
        return sizeChanged || modifiedNewer
    }

    private val _extractionStatus = MutableStateFlow(LibraryExtractionStatus())
    val extractionStatus: StateFlow<LibraryExtractionStatus> = _extractionStatus.asStateFlow()

    /**
     * Gentle frame-budget pacing helper:
     * - Lowers worker priority to background during I/O
     * - Pauses briefly while user is actively scrolling lists so 120fps scrolling never drops a frame
     * - Applies a calm per-item delay so first-launch extraction fills smoothly one by one without UI freezes
     */
    private suspend fun awaitSmoothPacing(baseDelayMs: Long, yieldWhenPlaying: Boolean = false) {
        yield()
        var waitCycles = 0
        while (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.isListScrolling && waitCycles < 12) {
            delay(120L)
            waitCycles++
        }
        if (yieldWhenPlaying) {
            val playingNow = runCatching {
                com.anuj.obsidian.ObsidianApplication.playerManager.isPlaying()
            }.getOrDefault(false)
            if (playingNow) {
                delay(220L)
            }
        }
        if (baseDelayMs > 0L) {
            delay(baseDelayMs)
        }
    }

    private inline fun <T> withBackgroundThreadPriority(block: () -> T): T {
        val prev = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(Process.THREAD_PRIORITY_DEFAULT)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        return try {
            block()
        } finally {
            runCatching { Process.setThreadPriority(prev) }
        }
    }

    suspend fun deduplicateDatabaseTracks() = withContext(Dispatchers.IO) {
        try {
            val seenPaths = HashSet<String>()
            val toDeleteIds = ArrayList<Long>()
            val toDeleteOrphans = ArrayList<DownloadedTrack>()

            trackDao.forEachTrackPage(500) { page ->
                for (track in page) {
                    val basePath = track.localFilePath.trim().lowercase()
                    val pathKey = if (track.isVirtualCueTrack) {
                        "$basePath#cue#${track.cueStartOffsetMs}#${track.trackNumber}"
                    } else {
                        basePath
                    }

                    if (pathKey.isNotBlank()) {
                        if (!seenPaths.add(pathKey)) {
                            if (track.id > 0L) {
                                toDeleteIds.add(track.id)
                            } else {
                                toDeleteOrphans.add(track)
                            }
                        }
                    }
                }
            }

            if (toDeleteIds.isNotEmpty()) {
                trackDao.deleteTracksByIdsChunked(toDeleteIds)
            }
            if (toDeleteOrphans.isNotEmpty()) {
                trackDao.deleteTracks(toDeleteOrphans)
            }
            trackDao.sanitizeUnknownSampleRates()
            trackDao.sanitizeUnknownBitDepths()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.deduplicateDatabaseTracks")
            Log.e("LibraryScannerRepo", "Failed to deduplicate tracks", e)
        }
    }

    private fun parseQuickFilenameTitleArtist(fileName: String): Pair<String, String> {
        val base = fileName.substringBeforeLast(".")
            .replace(TRACK_PREFIX_REGEX, "")
            .trim()
        val dashIdx = base.indexOf(" - ")
        return if (dashIdx > 0 && dashIdx < base.length - 3) {
            val artist = base.substring(0, dashIdx).trim().ifBlank { "Unknown Artist" }
            val title = base.substring(dashIdx + 3).trim().ifBlank { base }
            title to artist
        } else {
            base.ifBlank { fileName } to "Unknown Artist"
        }
    }

    fun startBackgroundTagSync(initialDelayMs: Long = 1600L) {
        if (tagSyncJob?.isActive == true) return
        tagSyncJob = scope.safeLaunch("LibraryScannerTagSync", Dispatchers.IO) {
            // Allow first-launch animations & UI frames to settle completely before reading embedded tags
            if (initialDelayMs > 0L) {
                delay(initialDelayMs)
            }
            com.anuj.obsidian.data.local.JaudiotaggerHelper.cleanupStaleTempFiles(context)
            var processedTags = 0
            val initialTotal = runCatching { trackDao.countTracksNeedingTagSync() }.getOrDefault(0)
            var displayTotal = initialTotal
            val sessionAttemptCounts = HashMap<Long, Int>()
            val pendingUpdates = ArrayList<DownloadedTrack>(TAG_SYNC_UPDATE_BATCH_SIZE)

            suspend fun flushPendingUpdates() {
                if (pendingUpdates.isEmpty()) return
                val snapshot = pendingUpdates.toList()
                pendingUpdates.clear()
                runCatching { trackDao.updateTracks(snapshot) }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    ObsidianCrashLogger.logException(err, "LibraryScannerRepository.startBackgroundTagSync.flushBatch")
                    // Fallback to individual updates only if batch fails so one corrupt row doesn't poison others
                    for (item in snapshot) {
                        runCatching { trackDao.updateTrack(item) }
                    }
                }
            }

            try {
                var loopIterations = 0
                while (isActive && loopIterations++ < MAX_TAG_SYNC_ITERATIONS) {
                    val pendingBatch = runCatching { trackDao.getTracksNeedingTagSync() }
                        .onFailure { err ->
                            if (err is kotlinx.coroutines.CancellationException) throw err
                            ObsidianCrashLogger.logException(err, "LibraryScannerRepository.startBackgroundTagSync.query")
                        }
                        .getOrDefault(emptyList())
                    if (pendingBatch.isEmpty()) break

                    // Break immediately if every track in this batch has already been attempted 3+ times (prevents infinite spin on DB write failure)
                    if (pendingBatch.all { (sessionAttemptCounts[it.id] ?: 0) >= 3 }) {
                        Log.w("LibraryScannerRepo", "Stopping tag sync: remaining ${pendingBatch.size} tracks exceeded max session attempts")
                        break
                    }

                    val remainingInDb = runCatching { trackDao.countTracksNeedingTagSync() }.getOrDefault(pendingBatch.size)
                    displayTotal = maxOf(displayTotal, processedTags + remainingInDb)

                    var lastStatusUiUpdateMs = 0L
                    for (track in pendingBatch) {
                        if (!isActive) break
                        val sessionAttempts = (sessionAttemptCounts[track.id] ?: 0) + 1
                        sessionAttemptCounts[track.id] = sessionAttempts

                        // Pause smoothly if user is actively scrolling, dragging UI, or playing audio
                        awaitSmoothPacing(baseDelayMs = 110L, yieldWhenPlaying = true)

                        val updatedTrack = withBackgroundThreadPriority {
                            fun markTagsLoadedOrRetry(trackId: Long, succeeded: Boolean): Boolean {
                                if (succeeded || sessionAttempts >= 2) {
                                    tagRetryCounts.remove(trackId)
                                    return true
                                }
                                val attempts = (tagRetryCounts[trackId] ?: 0) + 1
                                tagRetryCounts[trackId] = attempts
                                return attempts >= 2
                            }
                            try {
                                when {
                                    track.localFilePath.isNotBlank() &&
                                        !track.localFilePath.startsWith("content://") &&
                                        File(track.localFilePath).exists() -> {
                                        val meta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                                            context = context,
                                            filePathOrUri = track.localFilePath,
                                            decodeArtworkBitmap = false,
                                            extractArtworkBytes = true
                                        )
                                        val jtagUseful = meta.durationSeconds > 0 ||
                                            meta.title.isNotBlank() ||
                                            meta.artist.isNotBlank() ||
                                            meta.album.isNotBlank() ||
                                            (meta.rawArtworkBytes != null && meta.rawArtworkBytes.isNotEmpty())
                                        val fallbackExtracted = if (!jtagUseful) {
                                            runCatching {
                                                AudioMetadataExtractor.extract(
                                                    context,
                                                    Uri.fromFile(File(track.localFilePath)),
                                                    track.title
                                                )
                                            }.getOrNull()
                                        } else null

                                        val resolvedFormat = when {
                                            meta.formatName.isNotBlank() && !meta.formatName.equals("UNKNOWN", ignoreCase = true) -> meta.formatName.uppercase()
                                            fallbackExtracted?.format?.isNotBlank() == true -> fallbackExtracted.format.uppercase()
                                            else -> track.format
                                        }
                                        val isLossless = resolvedFormat.lowercase() in LOSSLESS_EXTENSIONS
                                        val resolvedBitDepth = if (isLossless) {
                                            when {
                                                meta.bitDepthFormatted.isNotBlank() && !meta.bitDepthFormatted.equals("UNKNOWN", ignoreCase = true) -> meta.bitDepthFormatted
                                                fallbackExtracted?.bitDepth?.isNotBlank() == true -> fallbackExtracted.bitDepth
                                                track.bitDepth.isNotBlank() && !track.bitDepth.equals("UNKNOWN", ignoreCase = true) -> track.bitDepth
                                                else -> "16-bit"
                                            }
                                        } else {
                                            ""
                                        }
                                        val cachedArtPath = when {
                                            meta.rawArtworkBytes != null && meta.rawArtworkBytes.isNotEmpty() ->
                                                com.anuj.obsidian.data.local.FastAlbumArtHelper.cacheEmbeddedArtworkBytes(context, track, meta.rawArtworkBytes)
                                            fallbackExtracted?.albumArtPath?.isNotBlank() == true -> fallbackExtracted.albumArtPath
                                            track.albumArtUrl.isBlank() ->
                                                // Never fire synchronous network HTTP requests during bulk local tag extraction
                                                com.anuj.obsidian.data.local.FastAlbumArtHelper.resolveArtworkPathSync(
                                                    context = context,
                                                    track = track,
                                                    allowNetworkLookup = false
                                                )
                                            else -> track.albumArtUrl
                                        }
                                        val fallbackDuration = fallbackExtracted?.durationSeconds ?: 0
                                        val finalDuration = when {
                                            meta.durationSeconds > 0 -> meta.durationSeconds
                                            fallbackDuration > 0 -> fallbackDuration
                                            else -> track.durationSeconds
                                        }
                                        val fallbackBitrate = fallbackExtracted?.bitrateKbps ?: 0
                                        val extractedAny = jtagUseful || (fallbackExtracted != null && (
                                            fallbackDuration > 0 ||
                                                fallbackExtracted.title.isNotBlank() ||
                                                (fallbackExtracted.artist.isNotBlank() && fallbackExtracted.artist != "Unknown Artist")
                                            ))
                                        track.copy(
                                            tagsLoaded = markTagsLoadedOrRetry(track.id, extractedAny),
                                            title = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.title.ifBlank { fallbackExtracted?.title.orEmpty() }.ifBlank { track.title }
                                            ).ifBlank { track.title },
                                            artist = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.artist.ifBlank {
                                                    fallbackExtracted?.artist?.takeIf { it != "Unknown Artist" }.orEmpty()
                                                }.ifBlank { track.artist }
                                            ).ifBlank { track.artist },
                                            album = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.album.ifBlank {
                                                    fallbackExtracted?.album?.takeIf { it != "Unknown Album" }.orEmpty()
                                                }.ifBlank { track.album }
                                            ).ifBlank { track.album },
                                            genre = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.genre.ifBlank { fallbackExtracted?.genre.orEmpty() }.ifBlank { track.genre },
                                                128
                                            ).ifBlank { track.genre },
                                            releaseDate = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.year.ifBlank { fallbackExtracted?.year.orEmpty() }.ifBlank { track.releaseDate },
                                                32
                                            ).ifBlank { track.releaseDate },
                                            lyrics = AudioMetadataExtractor.sanitizeExtractedText(
                                                meta.lyrics.ifBlank { fallbackExtracted?.lyrics.orEmpty() }.ifBlank { track.lyrics },
                                                AudioMetadataExtractor.MAX_LYRICS_CHARS
                                            ),
                                            bitDepth = resolvedBitDepth,
                                            sampleRate = when {
                                                meta.sampleRateFormatted.isNotBlank() && !meta.sampleRateFormatted.equals("UNKNOWN", ignoreCase = true) -> meta.sampleRateFormatted
                                                fallbackExtracted?.sampleRate?.isNotBlank() == true -> fallbackExtracted.sampleRate
                                                track.sampleRate.isNotBlank() && !track.sampleRate.equals("UNKNOWN", ignoreCase = true) -> track.sampleRate
                                                else -> "44.1 kHz"
                                            },
                                            bitrateKbps = when {
                                                meta.bitrateKbps > 0 -> meta.bitrateKbps
                                                fallbackBitrate > 0 -> fallbackBitrate
                                                else -> track.bitrateKbps
                                            },
                                            durationSeconds = finalDuration,
                                            format = resolvedFormat,
                                            albumArtUrl = if (cachedArtPath.isNotBlank()) cachedArtPath else track.albumArtUrl
                                        )
                                    }
                                    track.localFilePath.startsWith("content://") -> {
                                        val uri = Uri.parse(track.localFilePath)
                                        val extracted = runCatching {
                                            AudioMetadataExtractor.extract(context, uri, track.title)
                                        }.getOrNull()
                                        if (extracted != null) {
                                            track.copy(
                                                tagsLoaded = markTagsLoadedOrRetry(track.id, true),
                                                title = extracted.title.ifBlank { track.title },
                                                artist = if (extracted.artist.isNotBlank() && extracted.artist != "Unknown Artist") extracted.artist else track.artist,
                                                album = if (extracted.album.isNotBlank() && extracted.album != "Unknown Album") extracted.album else track.album,
                                                durationSeconds = if (extracted.durationSeconds > 0) extracted.durationSeconds else track.durationSeconds,
                                                format = extracted.format.ifBlank { track.format },
                                                bitDepth = extracted.bitDepth.ifBlank { track.bitDepth },
                                                sampleRate = extracted.sampleRate.ifBlank { track.sampleRate },
                                                bitrateKbps = if (extracted.bitrateKbps > 0) extracted.bitrateKbps else track.bitrateKbps,
                                                albumArtUrl = extracted.albumArtPath.ifBlank { track.albumArtUrl },
                                                lyrics = extracted.lyrics.ifBlank { track.lyrics },
                                                releaseDate = extracted.year.ifBlank { track.releaseDate },
                                                genre = extracted.genre.ifBlank { track.genre }
                                            )
                                        } else {
                                            track.copy(tagsLoaded = markTagsLoadedOrRetry(track.id, false))
                                        }
                                    }
                                    else -> {
                                        val isLossless = track.format.lowercase() in LOSSLESS_EXTENSIONS
                                        val safeBitDepth = if (!isLossless) "" else if (track.bitDepth.isBlank() || track.bitDepth.equals("UNKNOWN", ignoreCase = true)) "16-bit" else track.bitDepth
                                        val safeSampleRate = if (track.sampleRate.isBlank() || track.sampleRate.equals("UNKNOWN", ignoreCase = true)) "44.1 kHz" else track.sampleRate
                                        track.copy(tagsLoaded = true, bitDepth = safeBitDepth, sampleRate = safeSampleRate)
                                    }
                                }
                            } catch (e: Throwable) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.startBackgroundTagSync")
                                track.copy(tagsLoaded = markTagsLoadedOrRetry(track.id, false))
                            }
                        }

                        pendingUpdates.add(updatedTrack)
                        if (pendingUpdates.size >= TAG_SYNC_UPDATE_BATCH_SIZE) {
                            flushPendingUpdates()
                        }
                        processedTags++
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        if ((nowMs - lastStatusUiUpdateMs >= 420L || pendingUpdates.isEmpty()) &&
                            (!_extractionStatus.value.isExtracting || _extractionStatus.value.phase == "Enriching tags")
                        ) {
                            lastStatusUiUpdateMs = nowMs
                            _extractionStatus.value = LibraryExtractionStatus(
                                isExtracting = true,
                                phase = "Enriching tags",
                                processedCount = processedTags.coerceAtMost(displayTotal.coerceAtLeast(processedTags)),
                                totalCount = displayTotal,
                                currentLabel = updatedTrack.title
                            )
                        }
                    }
                    flushPendingUpdates()
                    delay(280L)
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.startBackgroundTagSync.loop")
            } finally {
                runCatching { flushPendingUpdates() }
                tagRetryCounts.clear()
                if (_extractionStatus.value.phase == "Enriching tags") {
                    _extractionStatus.value = LibraryExtractionStatus()
                }
            }
        }
    }

    /**
     * Lazily extracts detailed embedded tags/artwork/specs for a SINGLE clicked or active track
     * without scanning or updating the rest of the offline library.
     * Returns the updated track if persisted with richer metadata, or null if unchanged/skipped.
     */
    suspend fun enrichTrackOnDemand(track: DownloadedTrack): DownloadedTrack? = withContext(Dispatchers.IO) {
        if (track.tagsLoaded || track.id <= 0L) return@withContext null
        val path = track.localFilePath.trim()
        if (path.isBlank() || path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)) {
            return@withContext null
        }
        if (!onDemandEnrichInFlight.add(track.id)) return@withContext null
        try {
            val latest = runCatching { trackDao.getTrackById(track.id) }.getOrNull() ?: track
            if (latest.tagsLoaded) return@withContext null

            val updatedTrack = withBackgroundThreadPriority {
                when {
                    !path.startsWith("content://") && File(path).exists() -> {
                        val meta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                            context = context,
                            filePathOrUri = path,
                            decodeArtworkBitmap = false,
                            extractArtworkBytes = true
                        )
                        val jtagUseful = meta.durationSeconds > 0 ||
                            meta.title.isNotBlank() ||
                            meta.artist.isNotBlank() ||
                            meta.album.isNotBlank() ||
                            (meta.rawArtworkBytes != null && meta.rawArtworkBytes.isNotEmpty())
                        val fallbackExtracted = if (!jtagUseful) {
                            runCatching {
                                AudioMetadataExtractor.extract(context, Uri.fromFile(File(path)), latest.title)
                            }.getOrNull()
                        } else null

                        val resolvedFormat = when {
                            meta.formatName.isNotBlank() && !meta.formatName.equals("UNKNOWN", ignoreCase = true) -> meta.formatName.uppercase()
                            fallbackExtracted?.format?.isNotBlank() == true -> fallbackExtracted.format.uppercase()
                            else -> latest.format
                        }
                        val isLossless = resolvedFormat.lowercase() in LOSSLESS_EXTENSIONS
                        val resolvedBitDepth = if (isLossless) {
                            when {
                                meta.bitDepthFormatted.isNotBlank() && !meta.bitDepthFormatted.equals("UNKNOWN", ignoreCase = true) -> meta.bitDepthFormatted
                                fallbackExtracted?.bitDepth?.isNotBlank() == true -> fallbackExtracted.bitDepth
                                latest.bitDepth.isNotBlank() && !latest.bitDepth.equals("UNKNOWN", ignoreCase = true) -> latest.bitDepth
                                else -> "16-bit"
                            }
                        } else ""
                        val cachedArtPath = when {
                            meta.rawArtworkBytes != null && meta.rawArtworkBytes.isNotEmpty() ->
                                com.anuj.obsidian.data.local.FastAlbumArtHelper.cacheEmbeddedArtworkBytes(context, latest, meta.rawArtworkBytes)
                            fallbackExtracted?.albumArtPath?.isNotBlank() == true -> fallbackExtracted.albumArtPath
                            else -> latest.albumArtUrl
                        }
                        val fallbackDuration = fallbackExtracted?.durationSeconds ?: 0
                        val finalDuration = when {
                            meta.durationSeconds > 0 -> meta.durationSeconds
                            fallbackDuration > 0 -> fallbackDuration
                            else -> latest.durationSeconds
                        }
                        val fallbackBitrate = fallbackExtracted?.bitrateKbps ?: 0
                        val finalBitrate = when {
                            meta.bitrateKbps > 0 -> meta.bitrateKbps
                            fallbackBitrate > 0 -> fallbackBitrate
                            else -> latest.bitrateKbps
                        }
                        latest.copy(
                            tagsLoaded = true,
                            title = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.title.ifBlank { fallbackExtracted?.title.orEmpty() }.ifBlank { latest.title }
                            ).ifBlank { latest.title },
                            artist = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.artist.ifBlank {
                                    fallbackExtracted?.artist?.takeIf { it != "Unknown Artist" }.orEmpty()
                                }.ifBlank { latest.artist }
                            ).ifBlank { latest.artist },
                            album = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.album.ifBlank {
                                    fallbackExtracted?.album?.takeIf { it != "Unknown Album" }.orEmpty()
                                }.ifBlank { latest.album }
                            ).ifBlank { latest.album },
                            genre = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.genre.ifBlank { fallbackExtracted?.genre.orEmpty() }.ifBlank { latest.genre },
                                128
                            ).ifBlank { latest.genre },
                            releaseDate = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.year.ifBlank { fallbackExtracted?.year.orEmpty() }.ifBlank { latest.releaseDate },
                                32
                            ).ifBlank { latest.releaseDate },
                            lyrics = AudioMetadataExtractor.sanitizeExtractedText(
                                meta.lyrics.ifBlank { fallbackExtracted?.lyrics.orEmpty() }.ifBlank { latest.lyrics },
                                AudioMetadataExtractor.MAX_LYRICS_CHARS
                            ),
                            bitDepth = resolvedBitDepth,
                            sampleRate = when {
                                meta.sampleRateFormatted.isNotBlank() && !meta.sampleRateFormatted.equals("UNKNOWN", ignoreCase = true) -> meta.sampleRateFormatted
                                fallbackExtracted?.sampleRate?.isNotBlank() == true -> fallbackExtracted.sampleRate
                                latest.sampleRate.isNotBlank() && !latest.sampleRate.equals("UNKNOWN", ignoreCase = true) -> latest.sampleRate
                                else -> "44.1 kHz"
                            },
                            bitrateKbps = finalBitrate,
                            durationSeconds = finalDuration,
                            format = resolvedFormat,
                            albumArtUrl = if (cachedArtPath.isNotBlank()) cachedArtPath else latest.albumArtUrl
                        )
                    }
                    path.startsWith("content://") -> {
                        val extracted = runCatching {
                            AudioMetadataExtractor.extract(context, Uri.parse(path), latest.title)
                        }.getOrNull()
                        if (extracted != null) {
                            latest.copy(
                                tagsLoaded = true,
                                title = extracted.title.ifBlank { latest.title },
                                artist = if (extracted.artist.isNotBlank() && extracted.artist != "Unknown Artist") extracted.artist else latest.artist,
                                album = if (extracted.album.isNotBlank() && extracted.album != "Unknown Album") extracted.album else latest.album,
                                durationSeconds = if (extracted.durationSeconds > 0) extracted.durationSeconds else latest.durationSeconds,
                                format = extracted.format.ifBlank { latest.format },
                                bitDepth = extracted.bitDepth.ifBlank { latest.bitDepth },
                                sampleRate = extracted.sampleRate.ifBlank { latest.sampleRate },
                                bitrateKbps = if (extracted.bitrateKbps > 0) extracted.bitrateKbps else latest.bitrateKbps,
                                albumArtUrl = extracted.albumArtPath.ifBlank { latest.albumArtUrl },
                                lyrics = extracted.lyrics.ifBlank { latest.lyrics },
                                releaseDate = extracted.year.ifBlank { latest.releaseDate },
                                genre = extracted.genre.ifBlank { latest.genre }
                            )
                        } else {
                            latest.copy(tagsLoaded = true)
                        }
                    }
                    else -> latest.copy(tagsLoaded = true)
                }
            }

            if (updatedTrack != latest) {
                com.anuj.obsidian.util.runCatchingCancellable { trackDao.updateTrack(updatedTrack) }.onFailure { err ->
                    ObsidianCrashLogger.logException(err, "LibraryScannerRepository.enrichTrackOnDemand.updateTrack")
                }
                updatedTrack
            } else {
                null
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.enrichTrackOnDemand")
            null
        } finally {
            onDemandEnrichInFlight.remove(track.id)
        }
    }

    suspend fun updateTrackTags(
        trackId: Long,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        trackNumber: Int,
        discNumber: Int,
        lyrics: String
    ) = withContext(Dispatchers.IO) {
        val existing = trackDao.getTrackById(trackId) ?: return@withContext
        val cleanTitle = title.ifBlank { existing.title }
        val cleanArtist = artist.ifBlank { existing.artist }
        val cleanAlbum = album.ifBlank { existing.album }
        val cleanGenre = genre.ifBlank { existing.genre }
        val cleanYear = year.ifBlank { existing.releaseDate }
        val cleanTrackNum = if (trackNumber > 0) trackNumber else existing.trackNumber
        val cleanDiscNum = if (discNumber > 0) discNumber else existing.discNumber
        val cleanLyrics = lyrics.ifBlank { existing.lyrics }

        val updated = existing.copy(
            title = cleanTitle,
            artist = cleanArtist,
            album = cleanAlbum,
            genre = cleanGenre,
            releaseDate = cleanYear,
            trackNumber = cleanTrackNum,
            discNumber = cleanDiscNum,
            lyrics = cleanLyrics
        )
        trackDao.updateTrack(updated)

        val path = existing.localFilePath.trim()
        val canWriteFile = path.isNotBlank() &&
            !existing.isVirtualCueTrack &&
            !path.startsWith("http://", ignoreCase = true) &&
            !path.startsWith("https://", ignoreCase = true)
        if (canWriteFile) {
            runCatching {
                val res = com.anuj.obsidian.data.local.ModernAudioTagger.embedAllTagsDetailed(
                    context = context,
                    sourceFilePath = path,
                    title = cleanTitle,
                    artist = cleanArtist,
                    album = cleanAlbum,
                    genre = cleanGenre,
                    year = cleanYear,
                    lyrics = cleanLyrics,
                    artworkUrl = existing.albumArtUrl,
                    trackNumber = cleanTrackNum,
                    isrc = existing.isrc
                )
                if (!res.success) {
                    Log.w("LibraryScannerRepo", "Physical tag writeback note for '$cleanTitle': ${res.details}")
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                ObsidianCrashLogger.logException(err, "LibraryScannerRepository.updateTrackTags.physicalWriteback")
            }
        }
    }

    suspend fun scanDirectoryTree(treeUri: Uri, context: Context): Int =
        syncDirectoryTreeInternal(
            treeUri = treeUri,
            context = context,
            pruneMissing = false,
            ensureLinked = true
        ).totalTracksInFolder

    private suspend fun syncDirectoryTreeInternal(
        treeUri: Uri,
        context: Context,
        displayNameOverride: String? = null,
        pruneMissing: Boolean = true,
        ensureLinked: Boolean = true
    ): FolderSyncResult = withContext(Dispatchers.IO) {
        if (treeUri.scheme != "content") {
            val rawPath = if (treeUri.scheme == "file") treeUri.path ?: "" else treeUri.toString()
            val dir = File(normalizeFolderIdentifier(rawPath))
            val result = scanLocalDirectoryInternal(
                dir = dir,
                context = context,
                pruneMissing = pruneMissing,
                ensureLinked = ensureLinked,
                displayNameOverride = displayNameOverride
            )
            return@withContext result
        }

        val treeUriStr = normalizeFolderIdentifier(treeUri.toString())
        scanMutex.withLock {
            var addedCount = 0
            var updatedCount = 0
            var removedCount = 0
            var totalSeenInTree = 0
            var folderDisplayName = displayNameOverride?.takeIf { it.isNotBlank() } ?: "Selected Storage Folder"
            var traversalCompleted = false
            val seenDocUris = HashSet<String>(128)

            try {
                try {
                    val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    context.contentResolver.takePersistableUriPermission(treeUri, takeFlags)
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree - takePermission")
                }

                val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                    ?: return@withContext FolderSyncResult(treeUriStr, folderDisplayName)
                if (displayNameOverride.isNullOrBlank()) {
                    folderDisplayName = rootDoc.name ?: "Selected Storage Folder"
                }

                if (ensureLinked) {
                    settingsRepository.addLinkedMusicFolder(treeUriStr, folderDisplayName)
                }

                val existingByPath = HashMap<String, DownloadedTrack>()
                val existingCueKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
                val existingInFolder = ArrayList<DownloadedTrack>()
                val mappedPrimaryPath = safTreeToPrimaryFsPath(treeUriStr)
                val prefixQueryTracks = trackDao.getTracksByPathPrefix(escapeSqlLikePrefix(treeUriStr))
                if (mappedPrimaryPath != null) {
                    for (t in prefixQueryTracks) {
                        if (isTrackInFolderBoundary(t.localFilePath, treeUriStr)) {
                            existingInFolder.add(t)
                        }
                    }
                    for (t in trackDao.getTracksByPathPrefix(escapeSqlLikePrefix(mappedPrimaryPath))) {
                        if (isTrackInFolderBoundary(t.localFilePath, treeUriStr)) {
                            existingInFolder.add(t)
                        }
                    }
                } else {
                    for (t in prefixQueryTracks) {
                        if (isTrackInFolderBoundary(t.localFilePath, treeUriStr)) {
                            existingInFolder.add(t)
                        }
                    }
                }
                for (it in existingInFolder) {
                    if (it.isVirtualCueTrack) {
                        existingCueKeys.add("${it.localFilePath}#cue#${it.cueStartOffsetMs}#${it.trackNumber}")
                    } else {
                        existingByPath[it.localFilePath] = it
                    }
                }

                val newTracksBatch = ArrayList<DownloadedTrack>()
                val repairedOrChangedBatch = ArrayList<DownloadedTrack>()
                val phaseLabel = if (pruneMissing) "Syncing $folderDisplayName" else "Extracting folder"
                var visitedFolders = 0

                try {
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    val queue = ArrayDeque<String>()
                    val visitedDocIds = HashSet<String>()
                    if (visitedDocIds.add(rootDocId)) {
                        queue.add(rootDocId)
                    }

                    val resolver = context.contentResolver

                    while (queue.isNotEmpty() && visitedFolders < MAX_SAF_FOLDERS) {
                        currentCoroutineContext().ensureActive()
                        val currentDocId = queue.removeFirst()
                        visitedFolders++
                        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)

                        val projection = arrayOf(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_MIME_TYPE,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_SIZE,
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED
                        )

                        val folderAudioDocs = mutableListOf<SafAudioDoc>()
                        val folderCueDocs = mutableListOf<Pair<String, String>>()

                        try {
                            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                                val modifiedCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                                if (idCol == -1 || nameCol == -1) return@use

                                while (cursor.moveToNext()) {
                                    currentCoroutineContext().ensureActive()
                                    val docId = if (!cursor.isNull(idCol)) cursor.getString(idCol) else null
                                    if (docId.isNullOrBlank()) continue
                                    val mimeType = if (mimeCol != -1 && !cursor.isNull(mimeCol)) cursor.getString(mimeCol) else ""
                                    val name = if (!cursor.isNull(nameCol)) cursor.getString(nameCol) ?: "" else ""

                                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                                        if (visitedDocIds.add(docId)) {
                                            queue.add(docId)
                                        }
                                    } else if (name.endsWith(".cue", ignoreCase = true)) {
                                        folderCueDocs.add(docId to name)
                                    } else if (AudioMetadataExtractor.isSupportedAudio(name)) {
                                        val sizeBytes = if (sizeCol != -1 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                                        val lastModifiedMs = if (modifiedCol != -1 && !cursor.isNull(modifiedCol)) cursor.getLong(modifiedCol) else 0L
                                        folderAudioDocs.add(SafAudioDoc(docId, name, sizeBytes, lastModifiedMs))
                                    }
                                }
                            }
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree - queryDir")
                            continue
                        }

                        val scanNowMs = System.currentTimeMillis()
                        for ((docId, name, sizeBytes, lastModifiedMs) in folderAudioDocs) {
                            currentCoroutineContext().ensureActive()
                            try {
                                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                val uriStr = uri.toString()
                                seenDocUris.add(uriStr)
                                val sizeMb = if (sizeBytes > 0L) sizeBytes / (1024f * 1024f) else 5f
                                val ext = name.substringAfterLast(".", "FLAC").lowercase()
                                val isLossless = ext in LOSSLESS_EXTENSIONS
                                val (quickTitle, quickArtist) = parseQuickFilenameTitleArtist(name)
                                val realDateMs = resolveTrackDateAddedMs(
                                    fileLastModifiedMs = lastModifiedMs,
                                    fallbackNowMs = 0L,
                                    referenceNowMs = scanNowMs
                                )
                                val resolvedDateMs = if (realDateMs > 0L) realDateMs else scanNowMs
                                val baseTrack = DownloadedTrack(
                                    id = 0L,
                                    tagsLoaded = false,
                                    title = quickTitle,
                                    artist = quickArtist,
                                    album = folderDisplayName,
                                    durationSeconds = 0,
                                    format = ext.uppercase(),
                                    bitDepth = if (isLossless) "16-bit" else "",
                                    sampleRate = "44.1 kHz",
                                    bitrateKbps = if (isLossless) 1000 else 320,
                                    albumArtUrl = "",
                                    localFilePath = uriStr,
                                    fileSizeMb = sizeMb,
                                    lyrics = "",
                                    isrc = "",
                                    releaseDate = "2024",
                                    genre = "Audio",
                                    providerSource = "Folder: $folderDisplayName",
                                    isFavorite = false,
                                    dateAddedTimestamp = resolvedDateMs
                                )

                                val baseNoExt = name.substringBeforeLast(".")
                                val matchingCue = folderCueDocs.firstOrNull { (_, cueName) ->
                                    cueName.substringBeforeLast(".").equals(baseNoExt, ignoreCase = true) ||
                                        cueName.substringBeforeLast(".").equals(name, ignoreCase = true)
                                } ?: if (folderCueDocs.size == 1 && folderAudioDocs.size == 1) folderCueDocs.firstOrNull() else null

                                var addedVirtualCue = false
                                if (matchingCue != null) {
                                    val cueUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, matchingCue.first)
                                    try {
                                        resolver.openInputStream(cueUri)?.use { cueStream ->
                                            val virtualTracks = com.anuj.obsidian.data.cue.CueVirtualTrackManager.generateVirtualTracksFromStream(
                                                inputStream = cueStream,
                                                cueSourceUri = cueUri.toString(),
                                                baseAudioTrack = baseTrack,
                                                context = context
                                            )
                                            if (virtualTracks.size > 1) {
                                                for (vt in virtualTracks) {
                                                    val cueKey = "${vt.localFilePath}#cue#${vt.cueStartOffsetMs}#${vt.trackNumber}"
                                                    if (existingCueKeys.add(cueKey)) {
                                                        newTracksBatch.add(vt)
                                                    }
                                                    totalSeenInTree++
                                                }
                                                addedVirtualCue = true
                                            }
                                        }
                                    } catch (e: Throwable) {
                                        if (e is kotlinx.coroutines.CancellationException) throw e
                                        ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree - cue")
                                    }
                                }

                                if (!addedVirtualCue) {
                                    val existingTrack = existingByPath[uriStr]
                                    if (existingTrack != null) {
                                        if (hasFileChanged(existingTrack, sizeBytes, lastModifiedMs)) {
                                            val updated = existingTrack.copy(
                                                fileSizeMb = sizeMb,
                                                tagsLoaded = false,
                                                dateAddedTimestamp = if (realDateMs > 0L) realDateMs else scanNowMs
                                            )
                                            repairedOrChangedBatch.add(updated)
                                            existingByPath[uriStr] = updated
                                            updatedCount++
                                        } else if (realDateMs > 0L && abs(existingTrack.dateAddedTimestamp - realDateMs) > 2_000L) {
                                            val repaired = existingTrack.copy(dateAddedTimestamp = realDateMs)
                                            repairedOrChangedBatch.add(repaired)
                                            existingByPath[uriStr] = repaired
                                            updatedCount++
                                        }
                                        totalSeenInTree++
                                    } else {
                                        existingByPath[uriStr] = baseTrack
                                        newTracksBatch.add(baseTrack)
                                        totalSeenInTree++
                                    }
                                }

                                if (newTracksBatch.size >= DB_INSERT_BATCH_SIZE) {
                                    com.anuj.obsidian.util.runCatchingCancellable { trackDao.insertTracks(newTracksBatch.toList()) }.onFailure { err ->
                                        ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanDirectoryTree.insertBatch")
                                    }
                                    addedCount += newTracksBatch.size
                                    newTracksBatch.clear()
                                    _extractionStatus.value = LibraryExtractionStatus(
                                        isExtracting = true,
                                        phase = phaseLabel,
                                        processedCount = totalSeenInTree,
                                        totalCount = 0,
                                        currentLabel = quickTitle
                                    )
                                    awaitSmoothPacing(baseDelayMs = 20L)
                                }
                            } catch (e: Throwable) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree - doc")
                            }
                        }
                    }
                    traversalCompleted = true
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree - traverse")
                    Log.e("LibraryScannerRepo", "Traversal error", e)
                }

                if (repairedOrChangedBatch.isNotEmpty()) {
                    for (chunk in repairedOrChangedBatch.chunked(DB_INSERT_BATCH_SIZE)) {
                        currentCoroutineContext().ensureActive()
                        com.anuj.obsidian.util.runCatchingCancellable { trackDao.updateTracks(chunk) }.onFailure { err ->
                            ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanDirectoryTree.repairTimestamps")
                        }
                    }
                    repairedOrChangedBatch.clear()
                }

                if (newTracksBatch.isNotEmpty()) {
                    trackDao.insertTracks(newTracksBatch)
                    addedCount += newTracksBatch.size
                    newTracksBatch.clear()
                }

                if (pruneMissing && traversalCompleted && visitedFolders < MAX_SAF_FOLDERS) {
                    val staleIds = ArrayList<Long>()
                    val staleOrphans = ArrayList<DownloadedTrack>()
                    for (existing in existingInFolder) {
                        val p = existing.localFilePath
                        // Do not prune MediaStore FS rows that belong to mapped primary path unless verified absent on disk
                        val missing = if (p.startsWith("content://")) {
                            !seenDocUris.contains(p)
                        } else {
                            !File(p).exists()
                        }
                        if (missing) {
                            if (existing.id > 0L) staleIds.add(existing.id) else staleOrphans.add(existing)
                        }
                    }
                    if (staleIds.isNotEmpty()) {
                        trackDao.deleteTracksByIdsChunked(staleIds)
                        removedCount += staleIds.size
                    }
                    if (staleOrphans.isNotEmpty()) {
                        trackDao.deleteTracks(staleOrphans)
                        removedCount += staleOrphans.size
                    }
                }

                if (addedCount > 0 || updatedCount > 0) {
                    com.anuj.obsidian.data.local.FastAlbumArtHelper.clearNegativeCaches()
                    deduplicateDatabaseTracks()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanDirectoryTree")
                Log.e("LibraryScannerRepo", "Directory tree scan error", e)
            } finally {
                val p = _extractionStatus.value.phase
                if (p == "Extracting folder" || p.startsWith("Syncing ")) {
                    _extractionStatus.value = LibraryExtractionStatus()
                }
            }
            FolderSyncResult(
                folderPathOrUri = treeUriStr,
                folderName = folderDisplayName,
                addedCount = addedCount,
                updatedCount = updatedCount,
                removedCount = removedCount,
                totalTracksInFolder = totalSeenInTree
            )
        }
    }

    suspend fun getAvailableAudioFolders(context: Context): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val folders = HashMap<String, Int>(64)
        try {
            val projection = arrayOf(MediaStore.Audio.Media.DATA)
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                null
            )?.use { cursor ->
                val dataIndex = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                if (dataIndex != -1) {
                    while (cursor.moveToNext()) {
                        val data = cursor.getString(dataIndex) ?: continue
                        if (data.isBlank()) continue
                        val parent = extractParentDirectoryFast(data) ?: continue
                        folders[parent] = (folders[parent] ?: 0) + 1
                    }
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.getAvailableAudioFolders")
            Log.e("LibraryScannerRepo", "Failed to get audio folders", e)
        }
        folders.toList().sortedByDescending { it.second }
    }

    suspend fun autoScanSavedDirectory(context: Context) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val prev = lastAutoScanAtMs.get()
        // Prevent redundant cold-start / ON_RESUME MediaStore scan storms
        if (prev > 0L && (now - prev) < AUTO_SCAN_COOLDOWN_MS) {
            return@withContext
        }
        lastAutoScanAtMs.set(now)
        scanMediaStore(context)
    }

    suspend fun scanMediaStore(context: Context): Int = withContext(Dispatchers.IO) {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(context, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Log.w("LibraryScannerRepo", "scanMediaStore skipped: Storage permission not granted.")
            return@withContext 0
        }

        val linkedRaw = settingsRepository.settings.value.linkedMusicFolders
        val filesystemPrefixes = ArrayList<String>(linkedRaw.size)
        if (linkedRaw.isNotEmpty()) {
            for ((rawFolder, _) in linkedRaw) {
                val norm = normalizeFolderIdentifier(rawFolder)
                if (norm.startsWith("content://")) {
                    safTreeToPrimaryFsPath(norm)?.let { filesystemPrefixes.add(it) }
                } else if (norm.isNotBlank()) {
                    filesystemPrefixes.add(norm)
                }
            }
            // User explicitly linked only non-primary SAF trees (e.g. external SD card); SAF scanner handles them.
            if (filesystemPrefixes.isEmpty()) {
                return@withContext 0
            }
        }
        val slashPrefixes = if (filesystemPrefixes.isNotEmpty()) {
            filesystemPrefixes.map { if (it == "/") "/" else "$it/" }
        } else emptyList()

        if (!isMediaStoreScanning.compareAndSet(false, true)) {
            return@withContext 0
        }

        scanMutex.withLock {
        var addedCount = 0
        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATE_MODIFIED
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val existingByPath = HashMap<String, DownloadedTrack>()
            trackDao.forEachTrackPage(500) { page ->
                page.forEach { existingByPath[it.localFilePath] = it }
            }

            val discoveredTracks = ArrayList<DownloadedTrack>()
            val modifiedTracks = ArrayList<DownloadedTrack>()
            val scanNowMs = System.currentTimeMillis()
            val scanContext = currentCoroutineContext()
            withBackgroundThreadPriority {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                    val titleColumn = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                    val artistColumn = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                    val albumColumn = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                    val durationColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    val sizeColumn = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val dataColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    val albumIdColumn = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                    val yearColumn = cursor.getColumnIndex(MediaStore.Audio.Media.YEAR)
                    val addedColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                    val modifiedColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                    if (idColumn == -1) return@use

                    while (cursor.moveToNext()) {
                        scanContext.ensureActive()
                        try {
                            val dataPathCheck = if (dataColumn != -1 && !cursor.isNull(dataColumn)) cursor.getString(dataColumn) else ""
                            if (filesystemPrefixes.isNotEmpty()) {
                                if (dataPathCheck.isNullOrBlank() ||
                                    !matchesAnyDirectoryPrefix(dataPathCheck, filesystemPrefixes, slashPrefixes)
                                ) {
                                    continue
                                }
                            }

                            if (cursor.isNull(idColumn)) continue
                            val id = cursor.getLong(idColumn)
                            val directExisting = if (!dataPathCheck.isNullOrBlank()) existingByPath[dataPathCheck] else null
                            val contentUri = if (directExisting == null) {
                                android.content.ContentUris.withAppendedId(
                                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                    id
                                ).toString()
                            } else {
                                ""
                            }

                            val dataPath = if (!dataPathCheck.isNullOrBlank()) dataPathCheck else contentUri
                            val sizeBytes = if (sizeColumn != -1 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else 0L
                            val sizeMb = (sizeBytes / (1024f * 1024f)).coerceAtLeast(0f)
                            val rawDateAdded = if (addedColumn != -1 && !cursor.isNull(addedColumn)) {
                                cursor.getLong(addedColumn)
                            } else 0L
                            val rawDateModified = if (modifiedColumn != -1 && !cursor.isNull(modifiedColumn)) {
                                cursor.getLong(modifiedColumn)
                            } else 0L
                            val dateModifiedMs = normalizeEpochMs(rawDateModified, scanNowMs + MAX_FUTURE_CLOCK_SKEW_MS)

                            val existing = directExisting ?: existingByPath[contentUri]
                            val fileFallbackMs = if (
                                rawDateAdded <= 0L &&
                                rawDateModified <= 0L &&
                                !dataPath.startsWith("content://") &&
                                (existing == null || existing.dateAddedTimestamp <= 0L)
                            ) {
                                runCatching { File(dataPath).lastModified() }.getOrDefault(0L)
                            } else 0L
                            val realDateAddedMs = resolveTrackDateAddedMs(
                                mediaStoreDateAddedRaw = rawDateAdded,
                                mediaStoreDateModifiedRaw = rawDateModified,
                                fileLastModifiedMs = fileFallbackMs,
                                fallbackNowMs = 0L,
                                referenceNowMs = scanNowMs
                            )
                            val resolvedDateAddedMs = if (realDateAddedMs > 0L) realDateAddedMs else scanNowMs

                            if (existing != null) {
                                val fileChanged = hasFileChanged(existing, sizeBytes, dateModifiedMs)
                                val timestampNeedsRepair = realDateAddedMs > 0L &&
                                    abs(existing.dateAddedTimestamp - realDateAddedMs) > 2_000L
                                if (fileChanged) {
                                    val durationMs = if (durationColumn != -1 && !cursor.isNull(durationColumn)) cursor.getLong(durationColumn) else 0L
                                    val durationSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
                                    val updated = existing.copy(
                                        fileSizeMb = sizeMb,
                                        durationSeconds = if (durationSec > 0) durationSec else existing.durationSeconds,
                                        tagsLoaded = false,
                                        dateAddedTimestamp = resolvedDateAddedMs
                                    )
                                    modifiedTracks.add(updated)
                                    existingByPath[dataPath] = updated
                                } else if (timestampNeedsRepair) {
                                    val repaired = existing.copy(dateAddedTimestamp = realDateAddedMs)
                                    modifiedTracks.add(repaired)
                                    existingByPath[dataPath] = repaired
                                }
                                continue
                            }

                            val rawTitle = if (titleColumn != -1 && !cursor.isNull(titleColumn)) cursor.getString(titleColumn) ?: "Track $id" else "Track $id"
                            val rawArtist = if (artistColumn != -1 && !cursor.isNull(artistColumn)) cursor.getString(artistColumn) ?: "Unknown Artist" else "Unknown Artist"
                            val rawAlbum = if (albumColumn != -1 && !cursor.isNull(albumColumn)) cursor.getString(albumColumn) ?: "Unknown Album" else "Unknown Album"
                            val durationMs = if (durationColumn != -1 && !cursor.isNull(durationColumn)) cursor.getLong(durationColumn) else 0L
                            val durationSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
                            val ext = dataPath.substringAfterLast(".", "FLAC").lowercase()

                            val albumId = if (albumIdColumn != -1 && !cursor.isNull(albumIdColumn)) cursor.getLong(albumIdColumn) else -1L
                            val albumArtUrl = if (albumId > 0L) {
                                "content://media/external/audio/albumart/$albumId"
                            } else {
                                ""
                            }

                            val year = if (yearColumn != -1 && !cursor.isNull(yearColumn)) cursor.getString(yearColumn) ?: "2024" else "2024"

                            val newTrack = DownloadedTrack(
                                id = 0L,
                                tagsLoaded = false,
                                title = rawTitle,
                                artist = rawArtist,
                                album = rawAlbum,
                                durationSeconds = durationSec,
                                format = ext.uppercase(),
                                bitDepth = if (ext.equals("flac", true) || ext.equals("alac", true) || ext.equals("wav", true)) "16-bit" else "",
                                sampleRate = "44.1 kHz",
                                bitrateKbps = 0,
                                albumArtUrl = albumArtUrl,
                                localFilePath = dataPath,
                                fileSizeMb = sizeMb,
                                lyrics = "",
                                isrc = "",
                                releaseDate = year,
                                genre = "Audio",
                                providerSource = "MediaStore",
                                isFavorite = false,
                                dateAddedTimestamp = resolvedDateAddedMs
                            )
                            existingByPath[dataPath] = newTrack
                            discoveredTracks.add(newTrack)
                        } catch (rowErr: Throwable) {
                            if (rowErr is kotlinx.coroutines.CancellationException) throw rowErr
                            ObsidianCrashLogger.logException(rowErr, "LibraryScannerRepository.scanMediaStore.row")
                        }
                    }
                }
            }

            // Batch-update changed existing files without rewriting unchanged rows
            if (modifiedTracks.isNotEmpty()) {
                for (chunk in modifiedTracks.chunked(DB_INSERT_BATCH_SIZE)) {
                    currentCoroutineContext().ensureActive()
                    com.anuj.obsidian.util.runCatchingCancellable { trackDao.updateTracks(chunk) }.onFailure { err ->
                        ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanMediaStore.updateBatch")
                    }
                }
            }

            // Insert in smooth bounded batches so SQLite & Room invalidations never overwhelm UI frames
            val totalNew = discoveredTracks.size
            if (totalNew > 0) {
                val chunks = discoveredTracks.chunked(DB_INSERT_BATCH_SIZE)
                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()
                    com.anuj.obsidian.util.runCatchingCancellable { trackDao.insertTracks(chunk) }.onFailure { err ->
                        ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanMediaStore.insertBatch")
                    }
                    addedCount += chunk.size
                    _extractionStatus.value = LibraryExtractionStatus(
                        isExtracting = true,
                        phase = "Indexing library",
                        processedCount = addedCount,
                        totalCount = totalNew,
                        currentLabel = chunk.last().title
                    )
                    awaitSmoothPacing(baseDelayMs = 28L)
                }
            }

            com.anuj.obsidian.data.local.FastAlbumArtHelper.clearNegativeCaches()
            // Lazy on-click loading: MediaStore already populated display metadata; detailed tags load only when clicked.
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanMediaStore")
            Log.e("LibraryScannerRepo", "MediaStore scan error", e)
        } finally {
            isMediaStoreScanning.set(false)
            if (_extractionStatus.value.phase == "Indexing library") {
                _extractionStatus.value = LibraryExtractionStatus()
            }
        }
        addedCount
        }
    }

    suspend fun fullLibraryRescan(context: Context): Int = withContext(Dispatchers.IO) {
        if (!isFullRescanRunning.compareAndSet(false, true)) {
            return@withContext 0
        }
        try {
            currentCoroutineContext().ensureActive()
            var count = 0
            try {
                count += scanMediaStore(context)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.fullLibraryRescan - mediaStore")
            }

            val folders = settingsRepository.settings.value.linkedMusicFolders
            for (folder in folders) {
                currentCoroutineContext().ensureActive()
                try {
                    val res = syncFolder(
                        folderUriOrPath = folder.first,
                        displayName = folder.second,
                        pruneMissing = false,
                        ensureLinked = false,
                        context = context
                    )
                    count += res.addedCount
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    ObsidianCrashLogger.logException(e, "LibraryScannerRepository.fullLibraryRescan - folders")
                }
            }
            currentCoroutineContext().ensureActive()
            deduplicateDatabaseTracks()
            count
        } finally {
            isFullRescanRunning.set(false)
        }
    }

    /**
     * Syncs a single specific local directory or SAF tree folder immediately:
     * discovers newly added audio files, updates modified files/timestamps, and optionally prunes
     * deleted tracks inside that specific folder without scanning unrelated device folders.
     */
    suspend fun syncFolder(
        folderUriOrPath: String,
        displayName: String? = null,
        pruneMissing: Boolean = true,
        ensureLinked: Boolean = false,
        context: Context = this.context,
        skipPermissionCheckForTesting: Boolean = false
    ): FolderSyncResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val normalized = normalizeFolderIdentifier(folderUriOrPath)
        if (normalized.isBlank()) {
            return@withContext FolderSyncResult(folderUriOrPath, displayName.orEmpty())
        }
        if (normalized.startsWith("content://")) {
            syncDirectoryTreeInternal(
                treeUri = Uri.parse(normalized),
                context = context,
                displayNameOverride = displayName,
                pruneMissing = pruneMissing,
                ensureLinked = ensureLinked
            )
        } else {
            scanLocalDirectoryInternal(
                dir = File(normalized),
                context = context,
                skipPermissionCheckForTesting = skipPermissionCheckForTesting,
                pruneMissing = pruneMissing,
                ensureLinked = ensureLinked,
                displayNameOverride = displayName
            )
        }
    }

    /**
     * Updates selected music folders and sequentially syncs only those selected folders cleanly
     * (or runs device-wide MediaStore scan when [folders] is empty = "All Device Folders" mode).
     */
    suspend fun syncSelectedFolders(
        folders: List<Pair<String, String>>,
        pruneUnselectedTracks: Boolean = false,
        context: Context = this.context,
        skipPermissionCheckForTesting: Boolean = false
    ): List<FolderSyncResult> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val normalizedList = folders.distinctBy { normalizeFolderIdentifier(it.first) }
        settingsRepository.setLinkedMusicFolders(normalizedList)

        if (pruneUnselectedTracks && normalizedList.isNotEmpty()) {
            pruneLocalTracksOutsideFolders(normalizedList.map { it.first })
        }

        if (normalizedList.isEmpty()) {
            val added = scanMediaStore(context)
            return@withContext listOf(
                FolderSyncResult(
                    folderPathOrUri = "ALL_DEVICE_FOLDERS",
                    folderName = "All Device Folders",
                    addedCount = added,
                    totalTracksInFolder = trackDao.getTrackCount()
                )
            )
        }

        val results = ArrayList<FolderSyncResult>(normalizedList.size)
        for ((index, pair) in normalizedList.withIndex()) {
            currentCoroutineContext().ensureActive()
            val label = pair.second.ifBlank { extractFolderDisplayName(pair.first) }
            _extractionStatus.value = LibraryExtractionStatus(
                isExtracting = true,
                phase = "Syncing folders (${index + 1}/${normalizedList.size})",
                processedCount = index,
                totalCount = normalizedList.size,
                currentLabel = label
            )
            val res = syncFolder(
                folderUriOrPath = pair.first,
                displayName = label,
                pruneMissing = true,
                ensureLinked = false,
                context = context,
                skipPermissionCheckForTesting = skipPermissionCheckForTesting
            )
            results.add(res)
        }
        _extractionStatus.value = LibraryExtractionStatus()
        results
    }

    private suspend fun pruneLocalTracksOutsideFolders(selectedFolderPathsOrUris: List<String>): Int {
        if (selectedFolderPathsOrUris.isEmpty()) return 0
        val removeIds = ArrayList<Long>()
        val removeOrphans = ArrayList<DownloadedTrack>()
        trackDao.forEachTrackPage(500) { page ->
            for (t in page) {
                val p = t.localFilePath
                if (p.isBlank() || p.startsWith("http://", true) || p.startsWith("https://", true)) continue
                val isLocalScanned = p.startsWith("/") || p.startsWith("content://")
                if (!isLocalScanned) continue
                val inAnySelected = selectedFolderPathsOrUris.any { isTrackInFolderBoundary(p, it) }
                if (!inAnySelected) {
                    if (t.id > 0L) removeIds.add(t.id) else removeOrphans.add(t)
                }
            }
        }
        if (removeIds.isNotEmpty()) {
            trackDao.deleteTracksByIdsChunked(removeIds)
        }
        if (removeOrphans.isNotEmpty()) {
            trackDao.deleteTracks(removeOrphans)
        }
        return removeIds.size + removeOrphans.size
    }

    internal suspend fun scanLocalDirectory(
        dir: File,
        context: Context,
        skipPermissionCheckForTesting: Boolean = false
    ): Int = scanLocalDirectoryInternal(
        dir = dir,
        context = context,
        skipPermissionCheckForTesting = skipPermissionCheckForTesting,
        pruneMissing = false,
        ensureLinked = false
    ).addedCount

    private suspend fun scanLocalDirectoryInternal(
        dir: File,
        context: Context,
        skipPermissionCheckForTesting: Boolean = false,
        pruneMissing: Boolean = false,
        ensureLinked: Boolean = false,
        displayNameOverride: String? = null
    ): FolderSyncResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val normDir = normalizeFolderIdentifier(dir.absolutePath)
        val folderAlbum = displayNameOverride?.takeIf { it.isNotBlank() } ?: dir.name.ifBlank { "Local Audio" }

        if (!skipPermissionCheckForTesting) {
            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                android.Manifest.permission.READ_MEDIA_AUDIO
            } else {
                android.Manifest.permission.READ_EXTERNAL_STORAGE
            }
            if (!dir.absolutePath.contains(context.packageName) && ContextCompat.checkSelfPermission(context, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Log.w("LibraryScannerRepo", "scanLocalDirectory skipped: Storage permission not granted for ${dir.absolutePath}.")
                return@withContext FolderSyncResult(normDir, folderAlbum)
            }
        }

        if (!dir.exists() || !dir.isDirectory) {
            return@withContext FolderSyncResult(normDir, folderAlbum)
        }

        if (ensureLinked) {
            settingsRepository.addLinkedMusicFolder(normDir, folderAlbum)
        }

        scanMutex.withLock {
            var addedCount = 0
            var updatedCount = 0
            var removedCount = 0
            var totalSeenFiles = 0
            val existingByPath = HashMap<String, DownloadedTrack>()
            val existingCueKeys = HashSet<String>()
            val existingInFolder = ArrayList<DownloadedTrack>()

            val prefixMatches = trackDao.getTracksByPathPrefix(escapeSqlLikePrefix(normDir))
            for (it in prefixMatches) {
                if (isTrackInFolderBoundary(it.localFilePath, normDir)) {
                    existingInFolder.add(it)
                    if (it.isVirtualCueTrack) {
                        existingCueKeys.add("${it.localFilePath}#cue#${it.cueStartOffsetMs}#${it.trackNumber}")
                    } else {
                        existingByPath[it.localFilePath] = it
                    }
                }
            }

            val pendingFiles = mutableListOf<File>()
            val changedExistingTracks = mutableListOf<DownloadedTrack>()
            val seenAudioPaths = HashSet<String>(64)
            var walkCompleted = false

            try {
                // Cache whether each parent directory contains any .cue files to avoid O(N^2) directory listings
                val dirHasCueMap = HashMap<String, Boolean>()
                fun parentDirectoryHasCue(file: File): Boolean {
                    val parent = file.parentFile ?: return false
                    return dirHasCueMap.getOrPut(parent.absolutePath) {
                        runCatching {
                            parent.listFiles { f -> f.isFile && f.extension.equals("cue", ignoreCase = true) }?.isNotEmpty() == true
                        }.getOrDefault(false)
                    }
                }

                val localScanNowMs = System.currentTimeMillis()
                for (file in dir.walkTopDown().maxDepth(16).onFail { _, _ -> }) {
                    currentCoroutineContext().ensureActive()
                    if (file.isFile && AudioMetadataExtractor.isSupportedAudio(file.name)) {
                        val filePath = file.absolutePath
                        seenAudioPaths.add(filePath)
                        totalSeenFiles++
                        val hasCue = parentDirectoryHasCue(file) &&
                            com.anuj.obsidian.data.cue.CueVirtualTrackManager.findCueSheetForAudioFile(file) != null
                        val existing = existingByPath[filePath]
                        val fileLastModMs = file.lastModified()
                        val realFileDateMs = resolveTrackDateAddedMs(
                            fileLastModifiedMs = fileLastModMs,
                            fallbackNowMs = 0L,
                            referenceNowMs = localScanNowMs
                        )
                        if (hasCue || existing == null) {
                            pendingFiles.add(file)
                        } else if (hasFileChanged(existing, file.length(), fileLastModMs)) {
                            val updated = existing.copy(
                                fileSizeMb = file.length() / (1024f * 1024f),
                                tagsLoaded = false,
                                dateAddedTimestamp = if (realFileDateMs > 0L) realFileDateMs else localScanNowMs
                            )
                            changedExistingTracks.add(updated)
                            existingByPath[filePath] = updated
                            updatedCount++
                        } else if (realFileDateMs > 0L && abs(existing.dateAddedTimestamp - realFileDateMs) > 2_000L) {
                            val repaired = existing.copy(dateAddedTimestamp = realFileDateMs)
                            changedExistingTracks.add(repaired)
                            existingByPath[filePath] = repaired
                            updatedCount++
                        }
                    }
                }
                walkCompleted = true

                if (changedExistingTracks.isNotEmpty()) {
                    for (chunk in changedExistingTracks.chunked(DB_INSERT_BATCH_SIZE)) {
                        currentCoroutineContext().ensureActive()
                        com.anuj.obsidian.util.runCatchingCancellable { trackDao.updateTracks(chunk) }.onFailure { err ->
                            ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanLocalDirectory.updateTracks")
                        }
                    }
                }

                val newTracksBatch = mutableListOf<DownloadedTrack>()
                val phaseLabel = if (pruneMissing) "Syncing $folderAlbum" else "Scanning folder"
                for (file in pendingFiles) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val ext = file.extension.ifBlank { "FLAC" }.lowercase()
                        val isLossless = ext in LOSSLESS_EXTENSIONS
                        val (quickTitle, quickArtist) = parseQuickFilenameTitleArtist(file.name)
                        val resolvedFileDateMs = resolveTrackDateAddedMs(
                            fileLastModifiedMs = file.lastModified(),
                            fallbackNowMs = localScanNowMs,
                            referenceNowMs = localScanNowMs
                        )

                        val baseTrack = DownloadedTrack(
                            id = 0L,
                            tagsLoaded = false,
                            title = quickTitle,
                            artist = quickArtist,
                            album = folderAlbum,
                            durationSeconds = 0,
                            format = ext.uppercase(),
                            bitDepth = if (isLossless) "16-bit" else "",
                            sampleRate = "44.1 kHz",
                            bitrateKbps = if (isLossless) 1000 else 320,
                            albumArtUrl = "",
                            localFilePath = file.absolutePath,
                            fileSizeMb = file.length() / (1024f * 1024f),
                            lyrics = "",
                            isrc = "",
                            releaseDate = "2024",
                            genre = "Audio",
                            providerSource = "local",
                            isFavorite = false,
                            dateAddedTimestamp = resolvedFileDateMs
                        )

                        val cueFile = if (parentDirectoryHasCue(file)) {
                            com.anuj.obsidian.data.cue.CueVirtualTrackManager.findCueSheetForAudioFile(file)
                        } else null
                        if (cueFile != null) {
                            val virtualTracks = com.anuj.obsidian.data.cue.CueVirtualTrackManager.generateVirtualTracks(
                                cueFile = cueFile,
                                baseAudioTrack = baseTrack,
                                context = context
                            )
                            if (virtualTracks.size > 1) {
                                for (vt in virtualTracks) {
                                    val cueKey = "${vt.localFilePath}#cue#${vt.cueStartOffsetMs}#${vt.trackNumber}"
                                    if (existingCueKeys.add(cueKey)) {
                                        newTracksBatch.add(vt)
                                    }
                                }
                            } else if (!existingByPath.containsKey(file.absolutePath)) {
                                existingByPath[file.absolutePath] = baseTrack
                                newTracksBatch.add(baseTrack)
                            }
                        } else if (!existingByPath.containsKey(file.absolutePath)) {
                            existingByPath[file.absolutePath] = baseTrack
                            newTracksBatch.add(baseTrack)
                        }

                        if (newTracksBatch.size >= DB_INSERT_BATCH_SIZE) {
                            com.anuj.obsidian.util.runCatchingCancellable { trackDao.insertTracks(newTracksBatch.toList()) }.onFailure { err ->
                                ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanLocalDirectory.insertBatch")
                            }
                            addedCount += newTracksBatch.size
                            newTracksBatch.clear()
                            _extractionStatus.value = LibraryExtractionStatus(
                                isExtracting = true,
                                phase = phaseLabel,
                                processedCount = addedCount,
                                totalCount = pendingFiles.size,
                                currentLabel = quickTitle
                            )
                            awaitSmoothPacing(baseDelayMs = 20L)
                        }
                    } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanLocalDirectory - file extract")
                        Log.e("LibraryScannerRepo", "File extract error", e)
                    }
                }

                if (newTracksBatch.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    com.anuj.obsidian.util.runCatchingCancellable { trackDao.insertTracks(newTracksBatch) }.onFailure { err ->
                        ObsidianCrashLogger.logException(err, "LibraryScannerRepository.scanLocalDirectory.insertFinalBatch")
                    }
                    addedCount += newTracksBatch.size
                }

                if (pruneMissing && walkCompleted) {
                    val staleIds = ArrayList<Long>()
                    val staleOrphans = ArrayList<DownloadedTrack>()
                    for (existing in existingInFolder) {
                        if (!seenAudioPaths.contains(existing.localFilePath)) {
                            if (existing.id > 0L) staleIds.add(existing.id) else staleOrphans.add(existing)
                        }
                    }
                    if (staleIds.isNotEmpty()) {
                        trackDao.deleteTracksByIdsChunked(staleIds)
                        removedCount += staleIds.size
                    }
                    if (staleOrphans.isNotEmpty()) {
                        trackDao.deleteTracks(staleOrphans)
                        removedCount += staleOrphans.size
                    }
                }

                if (addedCount > 0 || updatedCount > 0) {
                    com.anuj.obsidian.data.local.FastAlbumArtHelper.clearNegativeCaches()
                    deduplicateDatabaseTracks()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.scanLocalDirectory")
                Log.e("LibraryScannerRepo", "Local directory scan error", e)
            } finally {
                val p = _extractionStatus.value.phase
                if (p == "Scanning folder" || p.startsWith("Syncing ")) {
                    _extractionStatus.value = LibraryExtractionStatus()
                }
            }
            FolderSyncResult(
                folderPathOrUri = normDir,
                folderName = folderAlbum,
                addedCount = addedCount,
                updatedCount = updatedCount,
                removedCount = removedCount,
                totalTracksInFolder = totalSeenFiles
            )
        }
    }

    suspend fun importAudioFile(uri: Uri, context: Context) = withContext(Dispatchers.IO) {
        try {
            var fileName = "imported_audio.flac"
            var fileSize = 0L
            var docLastModifiedMs = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index != -1) {
                        fileName = cursor.getString(index) ?: fileName
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex != -1) {
                        fileSize = cursor.getLong(sizeIndex)
                    }
                    val modifiedIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (modifiedIndex != -1 && !cursor.isNull(modifiedIndex)) {
                        docLastModifiedMs = cursor.getLong(modifiedIndex)
                    }
                }
            }

            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.importAudioFile - takePermission")
            }

            val savedPath = uri.toString()
            val extracted = try {
                AudioMetadataExtractor.extract(
                    context = context,
                    uri = uri,
                    fallbackName = fileName
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.importAudioFile - extract")
                ExtractedAudioInfo(
                    title = fileName.substringBeforeLast("."),
                    artist = "Unknown Artist",
                    album = "Imported",
                    durationSeconds = 0,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz",
                    bitrateKbps = 1411,
                    albumArtPath = "",
                    lyrics = "",
                    year = "2024",
                    genre = "Imported",
                    trackNumber = 1
                )
            }

            val sizeMb = fileSize / (1024f * 1024f)
            val finalDuration = if (extracted.durationSeconds > 0) extracted.durationSeconds else 0
            val importNowMs = System.currentTimeMillis()
            val downloadedTrack = DownloadedTrack(
                id = 0L,
                title = extracted.title,
                artist = extracted.artist,
                album = extracted.album,
                durationSeconds = finalDuration,
                format = if (extracted.format.isNotBlank()) extracted.format else fileName.substringAfterLast(".", "FLAC").uppercase(),
                bitDepth = extracted.bitDepth,
                sampleRate = extracted.sampleRate,
                bitrateKbps = extracted.bitrateKbps,
                albumArtUrl = extracted.albumArtPath,
                localFilePath = savedPath,
                fileSizeMb = sizeMb,
                lyrics = extracted.lyrics,
                isrc = "",
                releaseDate = extracted.year,
                genre = if (extracted.genre.isNotBlank()) extracted.genre else "Imported",
                providerSource = "Direct Local Playback",
                isFavorite = false,
                dateAddedTimestamp = resolveTrackDateAddedMs(
                    fileLastModifiedMs = docLastModifiedMs,
                    fallbackNowMs = importNowMs,
                    referenceNowMs = importNowMs
                )
            )
            trackDao.insertTrack(downloadedTrack)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "LibraryScannerRepository.importAudioFile")
            Log.e("LibraryScannerRepo", "Import audio file error", e)
        }
    }

    suspend fun importLocalAudioFiles(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        var importedCount = 0
        for (uri in uris) {
            try {
                importAudioFile(uri, context)
                importedCount++
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianCrashLogger.logException(e, "LibraryScannerRepository.importLocalAudioFiles - uri: $uri")
            }
        }
        importedCount
    }

    private data class SafAudioDoc(
        val docId: String,
        val name: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    companion object {
        private val TRACK_PREFIX_REGEX = Regex("""^\s*\d{1,3}[\s.\-_]+""")
        private val LOSSLESS_EXTENSIONS = setOf("flac", "alac", "wav", "dsf", "dff", "aiff", "aif", "pcm")
        private const val AUTO_SCAN_COOLDOWN_MS = 45_000L
        private const val DB_INSERT_BATCH_SIZE = 64
        private const val TAG_SYNC_UPDATE_BATCH_SIZE = 32
        private const val MAX_TAG_SYNC_ITERATIONS = 400
        private const val MAX_SAF_FOLDERS = 2000
        private const val MIN_VALID_EPOCH_MS = 315_532_800_000L // 1980-01-01 UTC
        private const val MAX_FUTURE_CLOCK_SKEW_MS = 86_400_000L // 24 hours tolerance
        private const val PRIMARY_EXTERNAL_PREFIX = "/storage/emulated/0"

        internal fun normalizeFolderIdentifier(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val unwrapped = if (trimmed.startsWith("file://", ignoreCase = true)) {
                Uri.decode(trimmed.substring(7))
            } else {
                trimmed
            }
            return if (unwrapped.length > 1 && !unwrapped.startsWith("content://")) {
                unwrapped.trimEnd('/')
            } else {
                unwrapped
            }
        }

        internal fun extractFolderDisplayName(folderUriOrPath: String): String {
            val norm = normalizeFolderIdentifier(folderUriOrPath)
            if (norm.startsWith("content://")) {
                safTreeToPrimaryFsPath(norm)?.let { fsPath ->
                    val name = fsPath.substringAfterLast('/')
                    if (name.isNotBlank()) return name
                }
                val decoded = Uri.decode(norm)
                val afterColon = decoded.substringAfterLast(':', "")
                if (afterColon.isNotBlank()) {
                    return afterColon.trimEnd('/').substringAfterLast('/').ifBlank { "External Folder" }
                }
                return decoded.trimEnd('/').substringAfterLast('/').ifBlank { "Selected Folder" }
            }
            return norm.substringAfterLast('/').ifBlank { norm }
        }

        internal fun extractParentDirectoryFast(filePath: String): String? {
            if (filePath.isBlank()) return null
            val lastSlash = filePath.lastIndexOf('/')
            if (lastSlash < 0) return null
            return if (lastSlash == 0) "/" else filePath.substring(0, lastSlash)
        }

        internal fun escapeSqlLikePrefix(prefix: String): String {
            if (prefix.isEmpty()) return ""
            val sb = StringBuilder(prefix.length + 4)
            for (ch in prefix) {
                when (ch) {
                    '\\', '%', '_' -> {
                        sb.append('\\')
                        sb.append(ch)
                    }
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        /**
         * Translates a primary external storage SAF tree URI (e.g.
         * content://com.android.externalstorage.documents/tree/primary%3AMusic/Sub)
         * into `/storage/emulated/0/Music/Sub` when applicable, or null otherwise.
         */
        internal fun safTreeToPrimaryFsPath(treeUriStr: String): String? {
            if (!treeUriStr.startsWith("content://com.android.externalstorage.documents/tree/", ignoreCase = true)) {
                return null
            }
            val treeSegment = treeUriStr
                .substringAfter("/tree/", "")
                .substringBefore("/document/")
            if (treeSegment.isBlank()) return null
            val decoded = Uri.decode(treeSegment)
            if (!decoded.startsWith("primary:", ignoreCase = true)) return null
            val relPath = decoded.substring(8).trim('/')
            return if (relPath.isEmpty()) PRIMARY_EXTERNAL_PREFIX else "$PRIMARY_EXTERNAL_PREFIX/$relPath"
        }

        internal fun isPathWithinDirectory(candidatePath: String, directoryPath: String): Boolean {
            if (candidatePath.isBlank() || directoryPath.isBlank()) return false
            if (directoryPath == "/") return candidatePath.startsWith("/")
            if (candidatePath == directoryPath) return true
            if (candidatePath.length <= directoryPath.length) return false
            return candidatePath.startsWith(directoryPath) && candidatePath[directoryPath.length] == '/'
        }

        private fun matchesAnyDirectoryPrefix(
            candidatePath: String,
            dirs: List<String>,
            slashPrefixes: List<String>
        ): Boolean {
            for (i in dirs.indices) {
                val dir = dirs[i]
                if (candidatePath == dir || candidatePath.startsWith(slashPrefixes[i])) {
                    return true
                }
            }
            return false
        }

        internal fun isTrackInFolderBoundary(trackPath: String, folderUriOrPath: String): Boolean {
            if (trackPath.isBlank() || folderUriOrPath.isBlank()) return false
            val normFolder = normalizeFolderIdentifier(folderUriOrPath)
            if (normFolder.isBlank()) return false

            if (normFolder.startsWith("content://")) {
                if (trackPath.startsWith("content://")) {
                    return trackPath == normFolder ||
                        trackPath.startsWith("$normFolder/") ||
                        trackPath.startsWith("$normFolder%2F")
                }
                val mappedPrimary = safTreeToPrimaryFsPath(normFolder)
                return mappedPrimary != null && isPathWithinDirectory(trackPath, mappedPrimary)
            }
            return isPathWithinDirectory(trackPath, normFolder)
        }

        internal fun normalizeEpochMs(raw: Long, maxValidMs: Long): Long {
            if (raw <= 0L) return 0L
            // MediaStore stores DATE_ADDED / DATE_MODIFIED in Unix seconds (~1.7e9);
            // File.lastModified() / DocumentsContract.COLUMN_LAST_MODIFIED store milliseconds (~1.7e12).
            val asMs = if (raw < 100_000_000_000L) raw * 1000L else raw
            if (asMs < MIN_VALID_EPOCH_MS || asMs > maxValidMs) return 0L
            return asMs
        }

        /**
         * Poweramp-style real track timestamp resolver:
         * Prefers genuine MediaStore DATE_ADDED (or DATE_MODIFIED if modified later),
         * then real filesystem / SAF lastModified, and only falls back to fallbackNowMs
         * when no valid historical file timestamp exists.
         */
        internal fun resolveTrackDateAddedMs(
            mediaStoreDateAddedRaw: Long = 0L,
            mediaStoreDateModifiedRaw: Long = 0L,
            fileLastModifiedMs: Long = 0L,
            fallbackNowMs: Long = System.currentTimeMillis(),
            referenceNowMs: Long = if (fallbackNowMs > 0L) fallbackNowMs else System.currentTimeMillis()
        ): Long {
            val maxValidMs = referenceNowMs + MAX_FUTURE_CLOCK_SKEW_MS
            val addedMs = normalizeEpochMs(mediaStoreDateAddedRaw, maxValidMs)
            val modifiedMs = normalizeEpochMs(mediaStoreDateModifiedRaw, maxValidMs)
            val fileMs = normalizeEpochMs(fileLastModifiedMs, maxValidMs)

            return when {
                addedMs > 0L && modifiedMs > 0L -> maxOf(addedMs, modifiedMs)
                addedMs > 0L -> addedMs
                fileMs > 0L -> fileMs
                modifiedMs > 0L -> modifiedMs
                else -> fallbackNowMs
            }
        }
    }
}
