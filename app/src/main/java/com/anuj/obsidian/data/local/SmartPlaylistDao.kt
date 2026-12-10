package com.anuj.obsidian.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SmartPlaylistDao {
    @Query("SELECT * FROM smart_playlists ORDER BY updatedAt DESC")
    fun getAllSmartPlaylists(): Flow<List<SmartPlaylistEntity>>

    @Query("SELECT * FROM smart_playlists ORDER BY updatedAt DESC")
    suspend fun getAllSmartPlaylistsDirect(): List<SmartPlaylistEntity>

    @Query("SELECT COUNT(*) FROM smart_playlists")
    suspend fun countSmartPlaylists(): Int

    @Query("SELECT * FROM smart_playlists WHERE id = :id LIMIT 1")
    suspend fun getSmartPlaylistById(id: Long): SmartPlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSmartPlaylist(entity: SmartPlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSmartPlaylists(entities: List<SmartPlaylistEntity>)

    @Update
    suspend fun updateSmartPlaylist(entity: SmartPlaylistEntity)

    @Delete
    suspend fun deleteSmartPlaylist(entity: SmartPlaylistEntity)

    @Query("DELETE FROM smart_playlists WHERE id = :id")
    suspend fun deleteSmartPlaylistById(id: Long)
}
