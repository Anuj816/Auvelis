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
        fun buildSongKey(title: String, artist: String): String {
            val sb = StringBuilder(title.length + artist.length + 2)
            appendCollapsedLowercase(sb, title)
            sb.append("::")
            appendCollapsedLowercase(sb, artist)
            return sb.toString()
        }

        private fun appendCollapsedLowercase(sb: StringBuilder, raw: String) {
            var start = 0
            var end = raw.length
            while (start < end && raw[start].isWhitespace()) start++
            while (end > start && raw[end - 1].isWhitespace()) end--
            if (start >= end) return

            var hasNonAscii = false
            for (i in start until end) {
                if (raw[i].code >= 128) {
                    hasNonAscii = true
                    break
                }
            }
            val source = if (hasNonAscii) raw.substring(start, end).lowercase(Locale.US) else raw
            val srcStart = if (hasNonAscii) 0 else start
            val srcEnd = if (hasNonAscii) source.length else end

            var lastWasSpace = false
            for (i in srcStart until srcEnd) {
                val c = source[i]
                if (c.isWhitespace()) {
                    if (!lastWasSpace) {
                        sb.append(' ')
                        lastWasSpace = true
                    }
                } else {
                    lastWasSpace = false
                    if (!hasNonAscii && c in 'A'..'Z') {
                        sb.append((c.code + 32).toChar())
                    } else {
                        sb.append(c)
                    }
                }
            }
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
