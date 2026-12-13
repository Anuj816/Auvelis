package com.anuj.obsidian.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.anuj.obsidian.data.model.PlayedSongHistory
import kotlinx.coroutines.flow.Flow

@Dao
interface PlayedSongHistoryDao {
    @Query("SELECT * FROM played_song_history ORDER BY lastPlayedTimestamp DESC LIMIT :limit")
    fun getRecentHistory(limit: Int = 60): Flow<List<PlayedSongHistory>>

    @Query("SELECT * FROM played_song_history ORDER BY lastPlayedTimestamp DESC LIMIT :limit")
    suspend fun getRecentHistoryList(limit: Int = 120): List<PlayedSongHistory>

    @Query("SELECT * FROM played_song_history ORDER BY (playCount + completedCount * 2 - skipCount) DESC, lastPlayedTimestamp DESC LIMIT :limit")
    fun getTopAffinityFlow(limit: Int = 50): Flow<List<PlayedSongHistory>>

    @Query("SELECT * FROM played_song_history ORDER BY (playCount + completedCount * 2 - skipCount) DESC, lastPlayedTimestamp DESC LIMIT :limit")
    suspend fun getTopAffinityList(limit: Int = 50): List<PlayedSongHistory>

    @Query("SELECT * FROM played_song_history ORDER BY playCount DESC, lastPlayedTimestamp DESC")
    fun getAllHistoryFlow(): Flow<List<PlayedSongHistory>>

    @Query("SELECT * FROM played_song_history WHERE songKey = :songKey LIMIT 1")
    suspend fun getBySongKey(songKey: String): PlayedSongHistory?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: PlayedSongHistory)

    @Query(
        """
        UPDATE played_song_history
        SET playCount = playCount + 1,
            trackId = CASE WHEN :trackId != 0 THEN :trackId ELSE trackId END,
            albumArtUrl = CASE WHEN :albumArtUrl != '' THEN :albumArtUrl ELSE albumArtUrl END,
            localFilePath = CASE WHEN :localFilePath != '' THEN :localFilePath ELSE localFilePath END,
            genre = CASE WHEN :genre != '' AND LOWER(:genre) != 'unknown' THEN :genre ELSE genre END,
            lastPlayedTimestamp = :timestamp
        WHERE songKey = :songKey
        """
    )
    suspend fun incrementPlayStart(
        songKey: String,
        trackId: Long,
        albumArtUrl: String,
        localFilePath: String,
        genre: String,
        timestamp: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        UPDATE played_song_history
        SET completedCount = completedCount + 1,
            lastPlayedTimestamp = :timestamp
        WHERE songKey = :songKey
        """
    )
    suspend fun incrementCompleted(
        songKey: String,
        timestamp: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        UPDATE played_song_history
        SET skipCount = skipCount + 1
        WHERE songKey = :songKey
        """
    )
    suspend fun incrementSkip(songKey: String): Int

    @Query("DELETE FROM played_song_history")
    suspend fun clearAll()
}
