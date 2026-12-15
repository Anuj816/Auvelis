package com.anuj.obsidian.data.repository

import com.anuj.obsidian.data.local.PlaylistDao
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.PlaylistTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * PlaylistRepository: Manages playlist CRUD, playlist tracks ordering, adding, and removing.
 */
class PlaylistRepository(
    private val playlistDao: PlaylistDao
) {
    val allPlaylists: Flow<List<Playlist>> = playlistDao.getAllPlaylists()
    val allPlaylistTrackIds: Flow<List<Long>> = playlistDao.getAllPlaylistTrackIds()

    fun getTrackIdsForPlaylist(playlistId: Long): Flow<List<Long>> {
        return playlistDao.getTrackIdsForPlaylist(playlistId)
    }

    suspend fun createPlaylist(name: String, description: String = ""): Long = withContext(Dispatchers.IO) {
        playlistDao.insertPlaylist(Playlist(name = name, description = description))
    }

    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long) = withContext(Dispatchers.IO) {
        val existing = playlistDao.getPlaylistTracks(playlistId)
        if (existing.any { it.trackId == trackId }) return@withContext
        playlistDao.insertPlaylistTrack(
            PlaylistTrack(playlistId = playlistId, trackId = trackId, orderIndex = nextOrderIndex(playlistId))
        )
    }

    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) = withContext(Dispatchers.IO) {
        if (trackIds.isEmpty()) return@withContext
        val existing = playlistDao.getPlaylistTracks(playlistId)
        val existingIds = existing.mapTo(HashSet(existing.size)) { it.trackId }
        val newIds = trackIds.asSequence().filter { it !in existingIds }.distinct().toList()
        if (newIds.isEmpty()) return@withContext
        val startOrder = nextOrderIndex(playlistId)
        val batch = newIds.mapIndexed { index, trackId ->
            PlaylistTrack(
                playlistId = playlistId,
                trackId = trackId,
                orderIndex = startOrder + index
            )
        }
        playlistDao.insertPlaylistTracks(batch)
    }

    /**
     * Reorders the merged local+online list shown in the UI. Both tables share one orderIndex
     * space, so the new position is rewritten across both tables in a single transaction.
     */
    suspend fun reorderPlaylistTracks(playlistId: Long, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        val locals = playlistDao.getExistingPlaylistTracks(playlistId)
        val onlines = playlistDao.getPlaylistOnlineTracks(playlistId)
        val merged = (locals.map { MergedPlaylistRow(it, null, it.orderIndex) } +
            onlines.map { MergedPlaylistRow(null, it, it.orderIndex) })
            .sortedBy { it.orderIndex }
            .toMutableList()
        if (fromIndex !in merged.indices || toIndex !in merged.indices || fromIndex == toIndex) {
            return@withContext
        }
        merged.add(toIndex, merged.removeAt(fromIndex))

        val updatedLocals = ArrayList<PlaylistTrack>(locals.size)
        val updatedOnline = ArrayList<PlaylistOnlineTrack>(onlines.size)
        merged.forEachIndexed { index, row ->
            row.local?.let { updatedLocals.add(it.copy(orderIndex = index)) }
            row.online?.let { updatedOnline.add(it.copy(orderIndex = index)) }
        }
        playlistDao.clearPlaylistTracks(playlistId)
        playlistDao.clearPlaylistOnlineTracks(playlistId)
        if (updatedLocals.isNotEmpty()) playlistDao.insertPlaylistTracks(updatedLocals)
        updatedOnline.forEach { playlistDao.insertPlaylistOnlineTrack(it) }
    }

    fun observePlaylistOnlineTracks(playlistId: Long): Flow<List<PlaylistOnlineTrack>> =
        playlistDao.observePlaylistOnlineTracks(playlistId)

    suspend fun getPlaylistOnlineTracks(playlistId: Long): List<PlaylistOnlineTrack> =
        playlistDao.getPlaylistOnlineTracks(playlistId)

    fun observePlaylistTrackEntries(playlistId: Long): Flow<List<PlaylistTrack>> =
        playlistDao.observePlaylistTracks(playlistId)

    suspend fun getPlaylistTrackEntries(playlistId: Long): List<PlaylistTrack> =
        playlistDao.getPlaylistTracks(playlistId)

    /**
     * Saves an online (streamed) song into a playlist. Only metadata is stored; the stream URL is
     * resolved later at playback time. Re-adding the same song is a no-op.
     */
    suspend fun addOnlineTrackToPlaylist(playlistId: Long, track: PlaylistOnlineTrack) = withContext(Dispatchers.IO) {
        val existing = playlistDao.getPlaylistOnlineTracks(playlistId)
        if (existing.any { it.identityKey == track.identityKey }) return@withContext
        val nextOrder = nextOrderIndex(playlistId)
        playlistDao.insertPlaylistOnlineTrack(
            track.copy(playlistId = playlistId, orderIndex = nextOrder)
        )
    }

    suspend fun removeOnlineTrackFromPlaylist(playlistId: Long, identityKey: String) = withContext(Dispatchers.IO) {
        playlistDao.clearPlaylistOnlineTracksKey(playlistId, identityKey)
    }

    /** Highest orderIndex used by either the local or the online rows of a playlist. */
    private suspend fun nextOrderIndex(playlistId: Long): Int {
        val localMax = playlistDao.getPlaylistTracks(playlistId).maxOfOrNull { it.orderIndex } ?: -1
        val onlineMax = playlistDao.getPlaylistOnlineTracks(playlistId).maxOfOrNull { it.orderIndex } ?: -1
        return maxOf(localMax, onlineMax) + 1
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long): Boolean = withContext(Dispatchers.IO) {
        if (trackId > 0L) {
            val had = playlistDao.getPlaylistTracks(playlistId).any { it.trackId == trackId }
            playlistDao.removeTrackFromPlaylist(playlistId, trackId)
            had
        } else {
            // Online rows are keyed by identityKey; the UI only holds the display pseudo-id.
            val target = playlistDao.getPlaylistOnlineTracks(playlistId)
                .firstOrNull { it.toDisplayTrack().id == trackId }
                ?: return@withContext false
            playlistDao.clearPlaylistOnlineTracksKey(playlistId, target.identityKey)
            true
        }
    }

    suspend fun deletePlaylist(playlist: Playlist) = withContext(Dispatchers.IO) {
        playlistDao.deletePlaylist(playlist)
        playlistDao.clearPlaylistTracks(playlist.id)
        playlistDao.clearPlaylistOnlineTracks(playlist.id)
    }
}

private class MergedPlaylistRow(
    val local: PlaylistTrack?,
    val online: PlaylistOnlineTrack?,
    val orderIndex: Int
)
