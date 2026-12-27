package com.anuj.obsidian.ui.controller

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.ModernAudioTagger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class BatchEditFields(
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val releaseYear: String? = null,
    val coverArtUrl: String? = null
)

data class BatchProgressState(
    val isRunning: Boolean = false,
    val currentTrackTitle: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val succeededIds: Set<Long> = emptySet(),
    val failedIds: Set<Long> = emptySet(),
    val isDone: Boolean = false
)

class BatchTagController(
    private val context: Context,
    private val trackDao: TrackDao
) {
    private val _progress = MutableStateFlow(BatchProgressState())
    val progress: StateFlow<BatchProgressState> = _progress.asStateFlow()

    suspend fun executeBatchTagUpdate(
        tracks: List<DownloadedTrack>,
        edits: BatchEditFields
    ): BatchProgressState = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext _progress.value

        _progress.value = BatchProgressState(
            isRunning = true,
            totalCount = tracks.size,
            completedCount = 0
        )

        val succeeded = HashSet<Long>(tracks.size)
        val failed = HashSet<Long>()
        val pendingDbBatch = ArrayList<DownloadedTrack>(24)

        suspend fun flushPendingDbBatch() {
            if (pendingDbBatch.isEmpty()) return
            try {
                trackDao.updateTracks(pendingDbBatch)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "BatchTagController.dbUpdateBatch")
                // Fall back to per-item writes only if the chunked batch fails
                for (item in pendingDbBatch) {
                    try {
                        trackDao.updateTrack(item)
                    } catch (itemErr: Exception) {
                        ObsidianCrashLogger.logException(itemErr, "BatchTagController.dbUpdate")
                        succeeded.remove(item.id)
                        failed.add(item.id)
                    }
                }
            } finally {
                pendingDbBatch.clear()
            }
        }

        val total = tracks.size
        for (index in tracks.indices) {
            val track = tracks[index]
            if (index == 0 || index % 4 == 0 || index == total - 1) {
                _progress.value = _progress.value.copy(
                    currentTrackTitle = track.title
                )
            }

            val updatedArtist = edits.artist?.takeIf { it.isNotBlank() } ?: track.artist
            val updatedAlbum = edits.album?.takeIf { it.isNotBlank() } ?: track.album
            val updatedGenre = edits.genre?.takeIf { it.isNotBlank() } ?: track.genre
            val updatedYear = edits.releaseYear?.takeIf { it.isNotBlank() } ?: track.releaseDate
            val updatedArt = edits.coverArtUrl?.takeIf { it.isNotBlank() } ?: track.albumArtUrl

            // Projected list tracks carry lyrics="" — resolve saved lyrics by
            // id so embedding/DB writes never wipe them.
            val effectiveLyrics = if (track.lyrics.isNotBlank()) {
                track.lyrics
            } else if (track.id > 0L) {
                try {
                    trackDao.getLyricsForTrack(track.id).orEmpty()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    ""
                }
            } else {
                ""
            }

            var writeSuccess = false
            try {
                if (track.localFilePath.isNotBlank()) {
                    val result = ModernAudioTagger.embedAllTagsDetailed(
                        context = context,
                        sourceFilePath = track.localFilePath,
                        title = track.title,
                        artist = updatedArtist,
                        album = updatedAlbum,
                        genre = updatedGenre,
                        year = updatedYear,
                        lyrics = effectiveLyrics,
                        artworkUrl = updatedArt,
                        trackNumber = track.trackNumber,
                        isrc = track.isrc
                    )
                    writeSuccess = result.criticalTagsVerified
                }
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "BatchTagController.embed")
                Log.e("BatchTagController", "Failed to embed metadata for ${track.title}", e)
            }

            val updatedTrack = track.copy(
                artist = updatedArtist,
                album = updatedAlbum,
                genre = updatedGenre,
                releaseDate = updatedYear,
                albumArtUrl = updatedArt,
                lyrics = effectiveLyrics
            )
            pendingDbBatch.add(updatedTrack)
            if (writeSuccess || track.localFilePath.isBlank()) {
                succeeded.add(track.id)
            } else {
                failed.add(track.id)
            }

            val isChunkBoundary = pendingDbBatch.size >= 20 || index == total - 1
            if (isChunkBoundary) {
                flushPendingDbBatch()
            }

            val completed = succeeded.size + failed.size
            if (isChunkBoundary || completed % 5 == 0) {
                _progress.value = _progress.value.copy(
                    completedCount = completed,
                    succeededIds = if (isChunkBoundary) succeeded.toSet() else _progress.value.succeededIds,
                    failedIds = if (isChunkBoundary) failed.toSet() else _progress.value.failedIds
                )
            }
        }

        com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()

        val finalState = _progress.value.copy(
            isRunning = false,
            isDone = true,
            completedCount = succeeded.size + failed.size,
            succeededIds = succeeded.toSet(),
            failedIds = failed.toSet(),
            currentTrackTitle = ""
        )
        _progress.value = finalState
        finalState
    }

    fun resetProgress() {
        _progress.value = BatchProgressState()
    }
}
