package com.anuj.obsidian.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.Locale

@Entity(
    tableName = "played_song_history",
    indices = [
        Index(value = ["lastPlayedTimestamp"]),
        Index(value = ["playCount"]),
        Index(value = ["artist"]),
        Index(value = ["genre"])
    ]
)
data class PlayedSongHistory(
    @PrimaryKey val songKey: String,
    val trackId: Long = 0L,
    val title: String,
    val artist: String,
    val album: String = "",
    val genre: String = "",
    val durationSeconds: Int = 0,
    val albumArtUrl: String = "",
    val localFilePath: String = "",
    val providerSource: String = "Local",
    val isrc: String = "",
    val playCount: Int = 1,
    val completedCount: Int = 0,
    val skipCount: Int = 0,
    val lastPlayedTimestamp: Long = System.currentTimeMillis()
) {
    fun toDownloadedTrack(): DownloadedTrack {
        val effectiveId = if (trackId != 0L) {
            trackId
        } else {
            DownloadedTrack.generatePseudoId(title, artist, localFilePath)
        }
        return DownloadedTrack(
            id = effectiveId,
            title = title,
            artist = artist,
            album = album.ifBlank { "Single" },
            durationSeconds = durationSeconds,
            format = if (localFilePath.endsWith(".mp3", ignoreCase = true)) "MP3" else "FLAC",
            albumArtUrl = albumArtUrl,
            localFilePath = localFilePath,
            isrc = isrc,
            genre = genre.ifBlank { "Unknown" },
            providerSource = providerSource.ifBlank { "Obsidian" },
            dateAddedTimestamp = lastPlayedTimestamp,
            tagsLoaded = true
        )
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun buildSongKey(title: String, artist: String): String {
            val cleanTitle = title.trim().lowercase(Locale.US)
                .replace(WHITESPACE_REGEX, " ")
            val cleanArtist = artist.trim().lowercase(Locale.US)
                .replace(WHITESPACE_REGEX, " ")
            return "$cleanTitle::$cleanArtist"
        }

        fun fromTrack(track: DownloadedTrack, timestamp: Long = System.currentTimeMillis()): PlayedSongHistory {
            return PlayedSongHistory(
                songKey = buildSongKey(track.title, track.artist),
                trackId = track.id,
                title = track.title.trim(),
                artist = track.artist.trim(),
                album = track.album.trim(),
                genre = track.genre.trim(),
                durationSeconds = track.durationSeconds.coerceAtLeast(0),
                albumArtUrl = track.albumArtUrl.trim(),
                localFilePath = track.localFilePath.trim(),
                providerSource = track.providerSource.trim(),
                isrc = track.isrc.trim(),
                playCount = 1,
                completedCount = 0,
                skipCount = 0,
                lastPlayedTimestamp = timestamp
            )
        }
    }
}
