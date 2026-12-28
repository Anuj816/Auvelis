package com.anuj.obsidian.data.local

import androidx.room.*
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.LibraryTrackRow
import kotlinx.coroutines.flow.Flow

data class TrackStatMetadata(
    val id: Long,
    val artist: String,
    val genre: String,
    val durationSeconds: Int
)

@Dao
interface TrackDao {
    @Query("SELECT id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, albumArtUrl, localFilePath, fileSizeMb, isrc, releaseDate, genre, trackNumber, discNumber, providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey, lastModifiedTimestamp, (CASE WHEN lyrics IS NOT NULL AND TRIM(lyrics) <> '' THEN 1 ELSE 0 END) AS hasLyrics FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC, id DESC")
    fun getAllTracks(): Flow<List<LibraryTrackRow>>

    @Query("SELECT id, artist, genre, durationSeconds FROM downloaded_tracks")
    fun getTrackStatMetadataFlow(): Flow<List<TrackStatMetadata>>

    @Query("SELECT * FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC LIMIT :limit OFFSET :offset")
    suspend fun getTracksPaged(limit: Int, offset: Int): List<DownloadedTrack>

    @Query("SELECT id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, albumArtUrl, localFilePath, fileSizeMb, isrc, releaseDate, genre, trackNumber, discNumber, providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey, lastModifiedTimestamp, (CASE WHEN lyrics IS NOT NULL AND TRIM(lyrics) <> '' THEN 1 ELSE 0 END) AS hasLyrics FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC, id DESC LIMIT :limit")
    suspend fun getFirstTrackPage(limit: Int): List<LibraryTrackRow>

    @Query(
        """
        SELECT id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, albumArtUrl, localFilePath, fileSizeMb, isrc, releaseDate, genre, trackNumber, discNumber, providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey, lastModifiedTimestamp, (CASE WHEN lyrics IS NOT NULL AND TRIM(lyrics) <> '' THEN 1 ELSE 0 END) AS hasLyrics FROM downloaded_tracks
        WHERE dateAddedTimestamp < :lastDateAdded
           OR (dateAddedTimestamp = :lastDateAdded AND id < :lastId)
        ORDER BY dateAddedTimestamp DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun getTracksAfterCursor(lastDateAdded: Long, lastId: Long, limit: Int): List<LibraryTrackRow>

    // Full-row paging for batch jobs (scanner/enricher/backup/NAS/media tree):
    // those read AND write tracks, so projected rows would wipe lyrics.
    @Query("SELECT * FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC, id DESC LIMIT :limit")
    suspend fun getFirstTrackPageFull(limit: Int): List<DownloadedTrack>

    @Query(
        """
        SELECT * FROM downloaded_tracks
        WHERE dateAddedTimestamp < :lastDateAdded
           OR (dateAddedTimestamp = :lastDateAdded AND id < :lastId)
        ORDER BY dateAddedTimestamp DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun getTracksAfterCursorFull(lastDateAdded: Long, lastId: Long, limit: Int): List<DownloadedTrack>

    /**
     * Streams library tracks in bounded pages using O(N) keyset cursor pagination
     * to avoid O(N^2) SQLite OFFSET scans and prevent skipped/duplicated rows during concurrent mutations.
     */
    suspend fun forEachTrackPage(pageSize: Int = 500, action: suspend (List<DownloadedTrack>) -> Unit) {
        val safePageSize = pageSize.coerceIn(50, 2000)
        var page = getFirstTrackPageFull(safePageSize)
        while (page.isNotEmpty()) {
            action(page)
            if (page.size < safePageSize) break
            val last = page[page.lastIndex]
            page = getTracksAfterCursorFull(last.dateAddedTimestamp, last.id, safePageSize)
        }
    }

    /**
     * Streams library tracks in bounded pages using O(N) keyset cursor pagination
     * until [action] returns false or all pages finish.
     */
    suspend fun forEachTrackPageWhile(
        pageSize: Int = 500,
        action: suspend (List<DownloadedTrack>) -> Boolean
    ) {
        val safePageSize = pageSize.coerceIn(50, 2000)
        var page = getFirstTrackPageFull(safePageSize)
        while (page.isNotEmpty()) {
            val shouldContinue = action(page)
            if (!shouldContinue || page.size < safePageSize) break
            val last = page[page.lastIndex]
            page = getTracksAfterCursorFull(last.dateAddedTimestamp, last.id, safePageSize)
        }
    }

    @Query("SELECT COUNT(*) FROM downloaded_tracks")
    suspend fun getTrackCount(): Int

    @Query("SELECT * FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC")
    suspend fun getAllTracksList(): List<DownloadedTrack>

    @Query("SELECT * FROM downloaded_tracks ORDER BY dateAddedTimestamp DESC")
    suspend fun getAllTracksDirect(): List<DownloadedTrack>

    @Query("SELECT * FROM downloaded_tracks WHERE id IN (:ids)")
    suspend fun getTracksByIds(ids: List<Long>): List<DownloadedTrack>

    @Transaction
    suspend fun getTracksByIdsChunked(ids: List<Long>): List<DownloadedTrack> {
        if (ids.isEmpty()) return emptyList()
        val result = ArrayList<DownloadedTrack>(ids.size)
        for (chunk in ids.distinct().chunked(500)) {
            result.addAll(getTracksByIds(chunk))
        }
        return result
    }

    @Query("SELECT id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, albumArtUrl, localFilePath, fileSizeMb, isrc, releaseDate, genre, trackNumber, discNumber, providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey, lastModifiedTimestamp, (CASE WHEN lyrics IS NOT NULL AND TRIM(lyrics) <> '' THEN 1 ELSE 0 END) AS hasLyrics FROM downloaded_tracks WHERE isFavorite = 1 ORDER BY dateAddedTimestamp DESC")
    fun getFavoriteTracks(): Flow<List<LibraryTrackRow>>

    @Query("SELECT id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, albumArtUrl, localFilePath, fileSizeMb, isrc, releaseDate, genre, trackNumber, discNumber, providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey, lastModifiedTimestamp, (CASE WHEN lyrics IS NOT NULL AND TRIM(lyrics) <> '' THEN 1 ELSE 0 END) AS hasLyrics FROM downloaded_tracks WHERE bitDepth LIKE '%24%' OR bitDepth LIKE '%32%' OR sampleRate LIKE '%96%' OR sampleRate LIKE '%192%' ORDER BY dateAddedTimestamp DESC")
    fun getHiResTracks(): Flow<List<LibraryTrackRow>>

    @Query("SELECT * FROM downloaded_tracks WHERE tagsLoaded = 0 LIMIT 50")
    suspend fun getTracksNeedingTagSync(): List<DownloadedTrack>

    @Query("SELECT COUNT(*) FROM downloaded_tracks WHERE tagsLoaded = 0")
    suspend fun countTracksNeedingTagSync(): Int

    @Query("SELECT * FROM downloaded_tracks WHERE id = :id LIMIT 1")
    suspend fun getTrackById(id: Long): DownloadedTrack?

    @Query("SELECT lyrics FROM downloaded_tracks WHERE id = :id LIMIT 1")
    suspend fun getLyricsForTrack(id: Long): String?

    @Query("SELECT * FROM downloaded_tracks WHERE localFilePath = :path LIMIT 1")
    suspend fun getTrackByPath(path: String): DownloadedTrack?

    @Query("SELECT * FROM downloaded_tracks WHERE localFilePath LIKE :escapedPrefix || '%' ESCAPE '\\'")
    suspend fun getTracksByPathPrefix(escapedPrefix: String): List<DownloadedTrack>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrack(track: DownloadedTrack): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<DownloadedTrack>)

    @Update
    suspend fun updateTrack(track: DownloadedTrack)

    @Update
    suspend fun updateTracks(tracks: List<DownloadedTrack>)

    @Delete
    suspend fun deleteTrack(track: DownloadedTrack)

    @Delete
    suspend fun deleteTracks(tracks: List<DownloadedTrack>)

    @Query("DELETE FROM downloaded_tracks WHERE id = :id")
    suspend fun deleteTrackById(id: Long)

    @Query("DELETE FROM downloaded_tracks WHERE id IN (:ids)")
    suspend fun deleteTracksByIds(ids: List<Long>)

    /** Rows in sibling tables that point at a deleted track are never shown again, so drop them. */
    @Query("DELETE FROM playlist_tracks WHERE trackId IN (:trackIds)")
    suspend fun deletePlaylistLinksForTracks(trackIds: List<Long>)

    @Query("DELETE FROM track_listening_stats WHERE trackId IN (:trackIds)")
    suspend fun deleteStatsForTracks(trackIds: List<Long>)

    @Query("DELETE FROM track_bookmarks WHERE trackId IN (:trackIds)")
    suspend fun deleteBookmarksForTracks(trackIds: List<Long>)

    @Query("DELETE FROM played_song_history WHERE trackId IN (:trackIds)")
    suspend fun deleteHistoryForTracks(trackIds: List<Long>)

    suspend fun deleteDependentRows(ids: List<Long>) {
        for (chunk in ids.chunked(500)) {
            deletePlaylistLinksForTracks(chunk)
            deleteStatsForTracks(chunk)
            deleteBookmarksForTracks(chunk)
            deleteHistoryForTracks(chunk)
        }
    }

    @Transaction
    suspend fun deleteTracksByIdsChunked(ids: List<Long>) {
        if (ids.isEmpty()) return
        for (chunk in ids.chunked(500)) {
            deleteTracksByIds(chunk)
            deleteDependentRows(chunk)
        }
    }

    @Transaction
    suspend fun deleteTrackWithDependents(track: DownloadedTrack) {
        deleteTrack(track)
        if (track.id > 0L) deleteDependentRows(listOf(track.id))
    }

    @Query(
        """
        INSERT OR IGNORE INTO playlist_tracks (playlistId, trackId, orderIndex)
        SELECT playlistId, :survivorId, orderIndex FROM playlist_tracks WHERE trackId = :duplicateId
        """
    )
    suspend fun repointPlaylistLinks(duplicateId: Long, survivorId: Long)

    @Query("DELETE FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun deleteAllPlaylistLinksForTrack(trackId: Long)

    /** Creates a zeroed survivor stats row when only the duplicate has stats, so mergeSurvivorStats can add once. */
    @Query(
        """
        INSERT OR IGNORE INTO track_listening_stats (trackId, playCount, lastPlayedTimestamp)
        SELECT :survivorId, 0, 0
        WHERE EXISTS (SELECT 1 FROM track_listening_stats WHERE trackId = :duplicateId)
        """
    )
    suspend fun seedSurvivorStats(duplicateId: Long, survivorId: Long)

    @Query(
        """
        UPDATE track_listening_stats
        SET playCount = playCount + COALESCE((SELECT playCount FROM track_listening_stats WHERE trackId = :duplicateId), 0),
            lastPlayedTimestamp = MAX(lastPlayedTimestamp, COALESCE((SELECT lastPlayedTimestamp FROM track_listening_stats WHERE trackId = :duplicateId), 0))
        WHERE trackId = :survivorId AND EXISTS (SELECT 1 FROM track_listening_stats WHERE trackId = :duplicateId)
        """
    )
    suspend fun mergeSurvivorStats(duplicateId: Long, survivorId: Long)

    @Query("UPDATE track_bookmarks SET trackId = :survivorId WHERE trackId = :duplicateId")
    suspend fun repointBookmarks(duplicateId: Long, survivorId: Long)

    @Query("UPDATE played_song_history SET trackId = :survivorId WHERE trackId = :duplicateId")
    suspend fun repointHistory(duplicateId: Long, survivorId: Long)

    @Query("UPDATE downloaded_tracks SET isFavorite = 1 WHERE id = :survivorId AND EXISTS (SELECT 1 FROM downloaded_tracks WHERE id = :duplicateId AND isFavorite = 1)")
    suspend fun promoteSurvivorFavorite(duplicateId: Long, survivorId: Long)

    /**
     * Keeps playlists, listening stats, bookmarks, history and favorites attached to the row
     * that survives duplicate-file deduplication instead of letting deleteDependentRows drop them.
     */
    @Transaction
    suspend fun mergeDuplicateTrackPlaylists(pairs: List<Pair<Long, Long>>) {
        for ((duplicateId, survivorId) in pairs) {
            if (duplicateId == survivorId) continue
            seedSurvivorStats(duplicateId, survivorId)
            mergeSurvivorStats(duplicateId, survivorId)
            repointBookmarks(duplicateId, survivorId)
            repointHistory(duplicateId, survivorId)
            promoteSurvivorFavorite(duplicateId, survivorId)
            repointPlaylistLinks(duplicateId, survivorId)
            deleteAllPlaylistLinksForTrack(duplicateId)
        }
    }

    @Query("DELETE FROM downloaded_tracks WHERE localFilePath LIKE :pathPrefix || '%'")
    suspend fun deleteTracksByPathPrefix(pathPrefix: String)

    @Query("UPDATE downloaded_tracks SET isFavorite = :isFavorite WHERE id = :id")
    suspend fun setFavorite(id: Long, isFavorite: Boolean): Int

    @Query("UPDATE downloaded_tracks SET isFavorite = :isFavorite WHERE id IN (:ids)")
    suspend fun setFavoriteByIds(ids: List<Long>, isFavorite: Boolean): Int

    @Transaction
    suspend fun setFavoriteByIdsChunked(ids: List<Long>, isFavorite: Boolean): Int {
        if (ids.isEmpty()) return 0
        var affected = 0
        for (chunk in ids.chunked(500)) {
            affected += setFavoriteByIds(chunk, isFavorite)
        }
        return affected
    }

    @Query("UPDATE downloaded_tracks SET isFavorite = CASE WHEN isFavorite = 1 THEN 0 ELSE 1 END WHERE id = :id")
    suspend fun toggleFavoriteById(id: Long): Int

    @Query("SELECT isFavorite FROM downloaded_tracks WHERE id = :id")
    suspend fun getFavoriteFlagById(id: Long): Boolean?

    @Query("UPDATE downloaded_tracks SET lyrics = :lyrics WHERE id = :id")
    suspend fun updateLyrics(id: Long, lyrics: String)

    @Query("UPDATE downloaded_tracks SET bitDepth = '' WHERE LOWER(format) IN ('mp3', 'aac', 'm4a', 'ogg', 'opus')")
    suspend fun clearLossyBitDepths()

    @Query("UPDATE downloaded_tracks SET sampleRate = '44.1 kHz' WHERE LOWER(format) IN ('mp3', 'aac', 'm4a') AND (sampleRate LIKE '%96%' OR sampleRate LIKE '%192%')")
    suspend fun sanitizeFakeSampleRates()

    @Query("UPDATE downloaded_tracks SET sampleRate = '44.1 kHz' WHERE sampleRate = '' OR UPPER(sampleRate) = 'UNKNOWN'")
    suspend fun sanitizeUnknownSampleRates()

    @Query("UPDATE downloaded_tracks SET bitDepth = '16-bit' WHERE LOWER(format) IN ('flac', 'wav', 'alac') AND (bitDepth = '' OR UPPER(bitDepth) = 'UNKNOWN')")
    suspend fun sanitizeUnknownBitDepths()

    @Query("UPDATE downloaded_tracks SET loudnessLufs = :loudnessLufs, truePeakDb = :truePeakDb, bpm = :bpm, musicalKey = :musicalKey WHERE id = :id")
    suspend fun updateAnalysisMetrics(
        id: Long,
        loudnessLufs: Float?,
        truePeakDb: Float?,
        bpm: Float?,
        musicalKey: String
    )

    @Query("SELECT * FROM downloaded_tracks WHERE (loudnessLufs IS NULL OR bpm IS NULL OR musicalKey = '') AND localFilePath != '' LIMIT :limit")
    suspend fun getTracksNeedingAnalysis(limit: Int = 100): List<DownloadedTrack>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM downloaded_tracks
            WHERE isVirtualCueTrack = 0 AND TRIM(localFilePath) != ''
            GROUP BY LOWER(TRIM(localFilePath))
            HAVING COUNT(*) > 1
        ) OR EXISTS(
            SELECT 1 FROM downloaded_tracks
            WHERE isVirtualCueTrack = 1 AND TRIM(localFilePath) != ''
            GROUP BY LOWER(TRIM(localFilePath)), cueStartOffsetMs, trackNumber
            HAVING COUNT(*) > 1
        )
        """
    )
    suspend fun hasDuplicateTrackPaths(): Boolean

    @Query("DELETE FROM downloaded_tracks")
    suspend fun deleteAllTracks()
}
