package com.anuj.obsidian.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackBookmarkDao {
    @Query("SELECT * FROM track_bookmarks WHERE trackKey = :trackKey ORDER BY positionMs ASC")
    fun observeBookmarksForKey(trackKey: String): Flow<List<TrackBookmarkEntity>>

    @Query("SELECT * FROM track_bookmarks WHERE trackKey = :trackKey ORDER BY positionMs ASC")
    suspend fun getBookmarksForKey(trackKey: String): List<TrackBookmarkEntity>

    @Query("SELECT * FROM track_bookmarks ORDER BY createdAt DESC LIMIT 100")
    fun observeAllBookmarks(): Flow<List<TrackBookmarkEntity>>

    @Query("SELECT * FROM track_bookmarks ORDER BY createdAt DESC")
    suspend fun getAllBookmarksDirect(): List<TrackBookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: TrackBookmarkEntity): Long

    @Delete
    suspend fun deleteBookmark(bookmark: TrackBookmarkEntity)

    @Query("DELETE FROM track_bookmarks WHERE id = :id")
    suspend fun deleteBookmarkById(id: Long)
}
