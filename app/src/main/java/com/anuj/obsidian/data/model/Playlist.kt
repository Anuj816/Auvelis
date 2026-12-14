package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Immutable
@Entity(tableName = "playlists")
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["playlistId", "orderIndex"])
    ]
)
data class PlaylistTrack(
    val playlistId: Long,
    val trackId: Long,
    val orderIndex: Int = 0
)

/**
 * An online (not downloaded) song saved in a playlist. Only metadata is persisted; the actual
 * audio stream is resolved on demand when the track is about to play, so nothing is downloaded.
 */
@Immutable
@Entity(
    tableName = "playlist_online_tracks",
    primaryKeys = ["playlistId", "identityKey"],
    indices = [
        Index(value = ["playlistId", "orderIndex"])
    ]
)
data class PlaylistOnlineTrack(
    val playlistId: Long,
    val identityKey: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSeconds: Int = 0,
    val albumArtUrl: String = "",
    val provider: String = "",
    val searchId: String = "",
    val isrc: String = "",
    val artistId: String = "",
    val trackNumber: Int = 1,
    val orderIndex: Int = 0
) {
    /** Metadata-only search item used to re-resolve the stream at playback time. */
    fun toSearchResultItem(): SearchResultItem = SearchResultItem(
        id = searchId.ifBlank { identityKey },
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        coverUrl = albumArtUrl,
        provider = provider.ifBlank { "Obsidian Universal" },
        isrc = isrc,
        artistId = artistId,
        trackNumber = trackNumber,
        isMetadataOnly = true
    )

    /** Placeholder track for UI display before the stream URL is resolved. */
    fun toDisplayTrack(): DownloadedTrack = DownloadedTrack(
        id = DownloadedTrack.generatePseudoId(title, artist, identityKey),
        title = title,
        artist = artist,
        album = album.ifBlank { "Online" },
        durationSeconds = durationSeconds,
        albumArtUrl = albumArtUrl,
        isrc = isrc,
        trackNumber = trackNumber,
        providerSource = provider.ifBlank { "Online" },
        dateAddedTimestamp = 0L
    )

    companion object {
        fun identityKeyFor(provider: String, searchId: String, title: String, artist: String): String {
            val key = "${provider.trim().lowercase()}|${searchId.trim().lowercase()}"
            return if (searchId.isNotBlank()) key else "$key|${title.trim().lowercase()}|${artist.trim().lowercase()}"
        }
    }
}
