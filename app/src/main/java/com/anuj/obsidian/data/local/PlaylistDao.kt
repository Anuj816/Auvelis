package com.anuj.obsidian.data.local

import androidx.room.*
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.PlaylistTrack
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun getAllPlaylists(): Flow<List<Playlist>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: Playlist): Long

    @Delete
    suspend fun deletePlaylist(playlist: Playlist)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistTrack(playlistTrack: PlaylistTrack)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTracks(tracks: List<PlaylistTrack>)

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    suspend fun getPlaylistTracks(playlistId: Long): List<PlaylistTrack>

    /** Only rows whose track still exists, so UI indices line up with what is actually shown. */
    @Query(
        """
        SELECT pt.* FROM playlist_tracks pt
        INNER JOIN downloaded_tracks t ON t.id = pt.trackId
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.orderIndex ASC
        """
    )
    suspend fun getExistingPlaylistTracks(playlistId: Long): List<PlaylistTrack>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    fun observePlaylistTracks(playlistId: Long): Flow<List<PlaylistTrack>>

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun clearPlaylistTracks(playlistId: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistOnlineTrack(track: PlaylistOnlineTrack)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistOnlineTracks(tracks: List<PlaylistOnlineTrack>)

    @Query("SELECT * FROM playlist_online_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    suspend fun getPlaylistOnlineTracks(playlistId: Long): List<PlaylistOnlineTrack>

    @Query("SELECT * FROM playlist_online_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    fun observePlaylistOnlineTracks(playlistId: Long): Flow<List<PlaylistOnlineTrack>>

    @Query("DELETE FROM playlist_online_tracks WHERE playlistId = :playlistId")
    suspend fun clearPlaylistOnlineTracks(playlistId: Long)

    @Query("DELETE FROM playlist_online_tracks WHERE playlistId = :playlistId AND identityKey = :identityKey")
    suspend fun clearPlaylistOnlineTracksKey(playlistId: Long, identityKey: String)

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun getAllPlaylistsList(): List<Playlist>

    @Query("SELECT * FROM playlists WHERE name = :name LIMIT 1")
    suspend fun getPlaylistByName(name: String): Playlist?

    @Query("SELECT trackId FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    fun getTrackIdsForPlaylist(playlistId: Long): Flow<List<Long>>

    @Query("SELECT DISTINCT trackId FROM playlist_tracks")
    fun getAllPlaylistTrackIds(): Flow<List<Long>>

    /** Replaces both track tables of one playlist atomically, so a killed process can never empty it. */
    @Transaction
    suspend fun replacePlaylistTracks(
        playlistId: Long,
        localTracks: List<PlaylistTrack>,
        onlineTracks: List<PlaylistOnlineTrack>
    ) {
        clearPlaylistTracks(playlistId)
        clearPlaylistOnlineTracks(playlistId)
        if (localTracks.isNotEmpty()) insertPlaylistTracks(localTracks)
        // One batched statement instead of a per-track insert round trip.
        if (onlineTracks.isNotEmpty()) insertPlaylistOnlineTracks(onlineTracks)
    }
}
