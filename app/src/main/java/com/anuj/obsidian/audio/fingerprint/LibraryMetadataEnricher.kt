package com.anuj.obsidian.audio.fingerprint

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.ModernAudioTagger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class EnrichmentResultItem(
    val originalTrack: DownloadedTrack,
    val identifiedMetadata: IdentifiedTrackMetadata,
    val isApplied: Boolean = false,
    val errorMessage: String? = null
)

data class EnrichmentProgressState(
    val isRunning: Boolean = false,
    val totalTracks: Int = 0,
    val processedCount: Int = 0,
    val identifiedCount: Int = 0,
    val updatedCount: Int = 0,
    val currentTrackTitle: String = "",
    val currentStatusText: String = "Ready",
    val enrichedResults: List<EnrichmentResultItem> = emptyList(),
    val isDone: Boolean = false,
    val isCancelled: Boolean = false
)

class LibraryMetadataEnricher(
    private val context: Context,
    private val trackDao: TrackDao,
    private val coroutineScope: CoroutineScope
) {
    private val _progress = MutableStateFlow(EnrichmentProgressState())
    val progress: StateFlow<EnrichmentProgressState> = _progress.asStateFlow()

    private var activeJob: Job? = null
    private val isCancelled = AtomicBoolean(false)

    private companion object {
        private val UNKNOWN_NAMES = setOf("unknown", "unknown artist", "<unknown>", "", "track", "audio", "unknown album")
        private val GENERIC_AUDIO_TITLE_REGEX = Regex("(?i)^audio_?\\d+$")
        private val GENERIC_VOICE_TITLE_REGEX = Regex("(?i)^voice_?\\d+$")
        private const val ENRICHMENT_PREFS_NAME = "obsidian_enrichment_progress"
        private const val KEY_ATTEMPTED_IDS = "attempted_track_ids"
        private const val MAX_UI_PREVIEW_RESULTS = 200
        private const val DEFAULT_PAGE_SIZE = 250
    }

    fun isTrackNeedingEnrichment(track: DownloadedTrack): Boolean {
        val isArtistUnknown = track.artist.trim().lowercase() in UNKNOWN_NAMES || track.artist.startsWith("Track ", true)
        val isAlbumUnknown = track.album.trim().lowercase() in UNKNOWN_NAMES
        val isTitleGeneric = track.title.trim().lowercase().startsWith("track ") ||
                track.title.matches(GENERIC_AUDIO_TITLE_REGEX) ||
                track.title.matches(GENERIC_VOICE_TITLE_REGEX)
        val isArtMissing = track.albumArtUrl.isBlank()
        val isGenreMissing = track.genre.isBlank() || track.genre.equals("Audio", true) || track.genre.equals("Unknown", true)
        val isYearMissing = track.releaseDate.isBlank()

        return isArtistUnknown || isAlbumUnknown || isTitleGeneric || isArtMissing || (isGenreMissing && isYearMissing)
    }

    suspend fun getTracksNeedingEnrichment(): List<DownloadedTrack> = withContext(Dispatchers.IO) {
        val needed = mutableListOf<DownloadedTrack>()
        trackDao.forEachTrackPage(pageSize = 500) { page ->
            currentCoroutineContext().ensureActive()
            for (track in page) {
                if (isTrackNeedingEnrichment(track)) {
                    needed.add(track)
                }
            }
        }
        needed
    }

    private fun loadAttemptedIds(): MutableSet<Long> {
        val prefs = context.getSharedPreferences(ENRICHMENT_PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getStringSet(KEY_ATTEMPTED_IDS, emptySet()).orEmpty()
        return raw.mapNotNullTo(HashSet(raw.size)) { it.toLongOrNull() }
    }

    private fun persistAttemptedIds(attemptedIds: Set<Long>) {
        val prefs = context.getSharedPreferences(ENRICHMENT_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putStringSet(KEY_ATTEMPTED_IDS, attemptedIds.mapTo(HashSet(attemptedIds.size)) { it.toString() })
            .apply()
    }

    private fun clearAttemptedIds() {
        val prefs = context.getSharedPreferences(ENRICHMENT_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_ATTEMPTED_IDS).apply()
    }

    suspend fun identifySingleTrack(track: DownloadedTrack): IdentifiedTrackMetadata? = withContext(Dispatchers.IO) {
        AudioIdentificationService.identifyTrackFromFile(
            context = context,
            filePathOrUri = track.localFilePath,
            hintTitle = track.title,
            hintArtist = track.artist,
            durationSecHint = track.durationSeconds
        )
    }

    suspend fun applyEnrichedMetadata(
        track: DownloadedTrack,
        metadata: IdentifiedTrackMetadata
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (track.localFilePath.isNotBlank()) {
                ModernAudioTagger.embedAllTagsDetailed(
                    context = context,
                    sourceFilePath = track.localFilePath,
                    title = metadata.title,
                    artist = metadata.artist,
                    album = metadata.album,
                    genre = metadata.genre,
                    year = metadata.releaseYear,
                    lyrics = if (metadata.lyrics.isNotBlank()) metadata.lyrics else track.lyrics,
                    artworkUrl = if (metadata.albumArtUrl.isNotBlank()) metadata.albumArtUrl else track.albumArtUrl,
                    trackNumber = metadata.trackNumber,
                    isrc = metadata.isrc.ifBlank { track.isrc }
                )
            }

            val updatedTrack = track.copy(
                title = metadata.title,
                artist = metadata.artist,
                album = metadata.album,
                genre = metadata.genre,
                releaseDate = metadata.releaseYear,
                trackNumber = metadata.trackNumber,
                discNumber = metadata.discNumber,
                isrc = metadata.isrc.ifBlank { track.isrc },
                albumArtUrl = if (metadata.albumArtUrl.isNotBlank()) metadata.albumArtUrl else track.albumArtUrl,
                lyrics = if (metadata.lyrics.isNotBlank()) metadata.lyrics else track.lyrics,
                tagsLoaded = true
            )

            trackDao.updateTrack(updatedTrack)
            return@withContext true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "LibraryMetadataEnricher.applyEnrichedMetadata")
            Log.e("LibraryMetadataEnricher", "Failed to apply metadata to ${track.title}", e)
            return@withContext false
        }
    }

    fun startBatchEnrichment(tracks: List<DownloadedTrack>, autoApply: Boolean = true) {
        if (tracks.isEmpty()) return
        cancelEnrichment()
        clearAttemptedIds()
        isCancelled.set(false)

        // Schedule resilient WorkManager job for background survival outside foreground service limits
        try {
            MetadataEnrichmentWorker.enqueue(
                context = context,
                trackIds = tracks.map { it.id }.toLongArray(),
                autoApply = autoApply
            )
        } catch (e: Exception) {
            Log.w("LibraryMetadataEnricher", "WorkManager enqueue fallback to in-process coroutine: ${e.message}")
            val ids = tracks.map { it.id }.toLongArray()
            activeJob = coroutineScope.launch(Dispatchers.IO) {
                executePagedEnrichmentBlocking(
                    trackIds = ids,
                    autoApply = autoApply,
                    isStoppedCheck = { isCancelled.get() }
                )
            }
        }
    }

    suspend fun executePagedEnrichmentBlocking(
        trackIds: LongArray? = null,
        autoApply: Boolean = true,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        isStoppedCheck: () -> Boolean = { isCancelled.get() }
    ) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        isCancelled.set(false)
        val safePageSize = pageSize.coerceIn(50, 500)
        val attemptedIds = loadAttemptedIds()

        val estimatedTotal = if (trackIds != null && trackIds.isNotEmpty()) {
            trackIds.size
        } else {
            trackDao.getTrackCount()
        }
        if (estimatedTotal == 0) return@withContext

        _progress.value = EnrichmentProgressState(
            isRunning = true,
            totalTracks = estimatedTotal,
            processedCount = 0,
            identifiedCount = 0,
            updatedCount = 0,
            currentStatusText = "Initializing acoustic fingerprint scan..."
        )

        val previewResults = mutableListOf<EnrichmentResultItem>()
        var processedCount = 0
        var identifiedCount = 0
        var updatedCount = 0
        var stoppedEarly = false

        suspend fun processTrack(track: DownloadedTrack) {
            currentCoroutineContext().ensureActive()
            if (isCancelled.get() || isStoppedCheck()) {
                stoppedEarly = true
                return
            }
            if (track.id in attemptedIds) return

            _progress.value = _progress.value.copy(
                processedCount = processedCount,
                currentTrackTitle = track.title,
                currentStatusText = "Analyzing audio spectrum & AcoustID for '${track.title}'..."
            )

            val matched = try {
                identifySingleTrack(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

            var previewDirty = false
            if (matched != null && matched.title.isNotBlank()) {
                identifiedCount++
                var wasApplied = false
                if (autoApply) {
                    _progress.value = _progress.value.copy(
                        currentStatusText = "Embedding Hi-Res tags & artwork for '${matched.title}'..."
                    )
                    wasApplied = applyEnrichedMetadata(track, matched)
                    if (wasApplied) {
                        updatedCount++
                    }
                }
                if (previewResults.size < MAX_UI_PREVIEW_RESULTS) {
                    previewResults.add(
                        EnrichmentResultItem(
                            originalTrack = track,
                            identifiedMetadata = matched,
                            isApplied = wasApplied
                        )
                    )
                    previewDirty = true
                }
            } else if (previewResults.size < MAX_UI_PREVIEW_RESULTS) {
                previewResults.add(
                    EnrichmentResultItem(
                        originalTrack = track,
                        identifiedMetadata = IdentifiedTrackMetadata(
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            confidenceScore = 0f,
                            serviceSource = "No acoustic match found"
                        ),
                        isApplied = false,
                        errorMessage = "No matching acoustic fingerprint in cloud database"
                    )
                )
                previewDirty = true
            }

            attemptedIds.add(track.id)
            processedCount++
            if (processedCount % 10 == 0) {
                persistAttemptedIds(attemptedIds)
            }
            _progress.value = _progress.value.copy(
                processedCount = processedCount,
                identifiedCount = identifiedCount,
                updatedCount = updatedCount,
                enrichedResults = if (previewDirty) previewResults.toList() else _progress.value.enrichedResults
            )
        }

        try {
            if (trackIds != null && trackIds.isNotEmpty()) {
                val distinctIds = trackIds.distinct()
                for (chunk in distinctIds.chunked(safePageSize)) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled.get() || isStoppedCheck()) {
                        stoppedEarly = true
                        break
                    }
                    val pageTracks = trackDao.getTracksByIdsChunked(chunk)
                    for (track in pageTracks) {
                        processTrack(track)
                        if (stoppedEarly) break
                    }
                    if (stoppedEarly) break
                }
            } else {
                trackDao.forEachTrackPageWhile(pageSize = safePageSize) { page ->
                    currentCoroutineContext().ensureActive()
                    for (track in page) {
                        if (isCancelled.get() || isStoppedCheck()) {
                            stoppedEarly = true
                            break
                        }
                        if (isTrackNeedingEnrichment(track)) {
                            processTrack(track)
                        }
                        if (stoppedEarly) break
                    }
                    !stoppedEarly && !isCancelled.get() && !isStoppedCheck()
                }
            }
        } finally {
            if (stoppedEarly || isCancelled.get() || isStoppedCheck()) {
                persistAttemptedIds(attemptedIds)
            } else {
                clearAttemptedIds()
            }
        }

        val cancelledNow = isCancelled.get() || isStoppedCheck() || stoppedEarly
        _progress.value = _progress.value.copy(
            isRunning = false,
            totalTracks = processedCount.coerceAtLeast(1).takeIf { trackIds == null } ?: estimatedTotal,
            isDone = true,
            isCancelled = cancelledNow,
            currentStatusText = if (cancelledNow) "Enrichment paused" else "Library enrichment completed! $updatedCount tracks updated."
        )
    }

    suspend fun executeBatchEnrichmentBlocking(
        tracks: List<DownloadedTrack>,
        autoApply: Boolean = true,
        isStoppedCheck: () -> Boolean = { isCancelled.get() }
    ) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (tracks.isEmpty()) return@withContext
        isCancelled.set(false)

        _progress.value = EnrichmentProgressState(
            isRunning = true,
            totalTracks = tracks.size,
            processedCount = 0,
            identifiedCount = 0,
            updatedCount = 0,
            currentStatusText = "Initializing acoustic fingerprint scan..."
        )

        val results = mutableListOf<EnrichmentResultItem>()
        var updatedCount = 0
        var identifiedCount = 0

        for ((index, track) in tracks.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (isCancelled.get() || isStoppedCheck()) break

            _progress.value = _progress.value.copy(
                processedCount = index,
                currentTrackTitle = track.title,
                currentStatusText = "Analyzing audio spectrum & AcoustID for '${track.title}'..."
            )

            val matched = try {
                identifySingleTrack(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

            if (matched != null && matched.title.isNotBlank()) {
                identifiedCount++
                var wasApplied = false

                if (autoApply) {
                    _progress.value = _progress.value.copy(
                        currentStatusText = "Embedding Hi-Res tags & artwork for '${matched.title}'..."
                    )
                    wasApplied = applyEnrichedMetadata(track, matched)
                    if (wasApplied) {
                        updatedCount++
                    }
                }

                if (results.size < MAX_UI_PREVIEW_RESULTS) {
                    results.add(
                        EnrichmentResultItem(
                            originalTrack = track,
                            identifiedMetadata = matched,
                            isApplied = wasApplied
                        )
                    )
                }
            } else if (results.size < MAX_UI_PREVIEW_RESULTS) {
                results.add(
                    EnrichmentResultItem(
                        originalTrack = track,
                        identifiedMetadata = IdentifiedTrackMetadata(
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            confidenceScore = 0f,
                            serviceSource = "No acoustic match found"
                        ),
                        isApplied = false,
                        errorMessage = "No matching acoustic fingerprint in cloud database"
                    )
                )
            }

            _progress.value = _progress.value.copy(
                processedCount = index + 1,
                identifiedCount = identifiedCount,
                updatedCount = updatedCount,
                enrichedResults = results.toList()
            )
        }

        val cancelledNow = isCancelled.get() || isStoppedCheck()
        _progress.value = _progress.value.copy(
            isRunning = false,
            isDone = true,
            isCancelled = cancelledNow,
            currentStatusText = if (cancelledNow) "Enrichment cancelled" else "Library enrichment completed! $updatedCount tracks updated."
        )
    }

    fun cancelEnrichment() {
        isCancelled.set(true)
        activeJob?.cancel()
        activeJob = null
        MetadataEnrichmentWorker.cancel(context)
        _progress.value = _progress.value.copy(isRunning = false, isCancelled = true)
    }
}
