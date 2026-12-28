package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlin.math.abs

@Immutable
@Entity(
    tableName = "downloaded_tracks",
    indices = [
        Index(value = ["localFilePath"]),
        Index(value = ["title", "artist"]),
        Index(value = ["album"]),
        Index(value = ["isFavorite"]),
        Index(value = ["tagsLoaded"]),
        Index(value = ["dateAddedTimestamp"]),
        Index(value = ["artist"]),
        Index(value = ["genre"])
    ]
)
data class DownloadedTrack(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val artist: String,
    val album: String,
    val durationSeconds: Int,
    val format: String = "FLAC",
    val bitDepth: String = "16-bit",
    val sampleRate: String = "44.1 kHz",
    val bitrateKbps: Int = 1411,
    val albumArtUrl: String = "",
    val localFilePath: String = "",
    val fileSizeMb: Float = 35f,
    val lyrics: String = "",
    val isrc: String = "",
    val releaseDate: String = "2024",
    val genre: String = "Lossless",
    val trackNumber: Int = 1,
    val discNumber: Int = 1,
    val providerSource: String = "Local",
    val isFavorite: Boolean = false,
    val dateAddedTimestamp: Long = System.currentTimeMillis(),
    val tagsLoaded: Boolean = true,
    val isVirtualCueTrack: Boolean = false,
    val cueStartOffsetMs: Long = 0L,
    val cueDurationMs: Long = 0L,
    val cueSheetPath: String = "",
    val loudnessLufs: Float? = null,
    val truePeakDb: Float? = null,
    val bpm: Float? = null,
    val musicalKey: String = "",
    // Last observed file mtime (epoch ms); 0 = unknown (legacy rows), scanners fall back once and persist it.
    @ColumnInfo(defaultValue = "0")
    val lastModifiedTimestamp: Long = 0L
) {
    // Projection-only flag (see LibraryTrackRow): true when the DB row has
    // saved lyrics. Must be a body property, not a constructor property -
    // Room rejects @Ignore'd constructor params on entities. List flows
    // carry lyrics="" for cheap equality/payloads; full rows derive this
    // from the payload itself. Not persisted, not part of equality.
    val hasLyrics: Boolean
        get() = lyrics.isNotBlank() || projectedHasLyrics

    @Ignore
    var projectedHasLyrics: Boolean = false
    fun hasPlayableSource(): Boolean {
        val raw = localFilePath.trim()
        if (raw.isBlank()) return false
        if (raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true)) {
            return true
        }
        if (raw.startsWith(SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)) {
            return true
        }
        if (raw.startsWith("content://", ignoreCase = true) || raw.startsWith("android.resource://", ignoreCase = true)) {
            return true
        }
        val cleanPath = if (raw.startsWith("file://", ignoreCase = true)) {
            android.net.Uri.parse(raw).path ?: raw.removePrefix("file://")
        } else {
            raw
        }
        if (cleanPath.isBlank()) return false
        return try {
            val f = java.io.File(cleanPath)
            f.exists() && f.isFile && f.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        /**
         * Credential-free persisted ref for Subsonic server tracks:
         * `auvelis-subsonic:<serverId>:<songId>`. The authenticated stream URL is
         * minted fresh at play/pin time by NetworkMusicServerManager.
         */
        const val SUBSONIC_STREAM_REF_PREFIX = "auvelis-subsonic:"

        fun generatePseudoId(title: String, artist: String, key: String = ""): Long {
            val combined = "${title.trim().lowercase()}|${artist.trim().lowercase()}|${key.trim().lowercase()}"
            val hash = combined.hashCode().toLong()
            return -(abs(hash).coerceAtLeast(1000L))
        }
    }
}


/**
 * List-flow projection of [DownloadedTrack] without the lyrics payload.
 * Library list flows emit thousands of rows and compare them by equality on
 * every Room emission; carrying full lyric text made those compares walk
 * kilobytes per track. [hasLyrics] preserves lyrics-presence checks
 * (filter/heal) without the payload; lyrics themselves load by id on demand
 * (TrackDao.getLyricsForTrack).
 */
data class LibraryTrackRow(
    val id: Long = 0,
    val title: String,
    val artist: String,
    val album: String,
    val durationSeconds: Int,
    val format: String = "FLAC",
    val bitDepth: String = "16-bit",
    val sampleRate: String = "44.1 kHz",
    val bitrateKbps: Int = 1411,
    val albumArtUrl: String = "",
    val localFilePath: String = "",
    val fileSizeMb: Float = 35f,
    val isrc: String = "",
    val releaseDate: String = "2024",
    val genre: String = "Lossless",
    val trackNumber: Int = 1,
    val discNumber: Int = 1,
    val providerSource: String = "Local",
    val isFavorite: Boolean = false,
    val dateAddedTimestamp: Long = 0L,
    val tagsLoaded: Boolean = true,
    val isVirtualCueTrack: Boolean = false,
    val cueStartOffsetMs: Long = 0L,
    val cueDurationMs: Long = 0L,
    val cueSheetPath: String = "",
    val loudnessLufs: Float? = null,
    val truePeakDb: Float? = null,
    val bpm: Float? = null,
    val musicalKey: String = "",
    val lastModifiedTimestamp: Long = 0L,
    val hasLyrics: Boolean = false
)

fun LibraryTrackRow.toDownloadedTrack(): DownloadedTrack = DownloadedTrack(
    id = id,
    title = title,
    artist = artist,
    album = album,
    durationSeconds = durationSeconds,
    format = format,
    bitDepth = bitDepth,
    sampleRate = sampleRate,
    bitrateKbps = bitrateKbps,
    albumArtUrl = albumArtUrl,
    localFilePath = localFilePath,
    fileSizeMb = fileSizeMb,
    lyrics = "",
    isrc = isrc,
    releaseDate = releaseDate,
    genre = genre,
    trackNumber = trackNumber,
    discNumber = discNumber,
    providerSource = providerSource,
    isFavorite = isFavorite,
    dateAddedTimestamp = dateAddedTimestamp,
    tagsLoaded = tagsLoaded,
    isVirtualCueTrack = isVirtualCueTrack,
    cueStartOffsetMs = cueStartOffsetMs,
    cueDurationMs = cueDurationMs,
    cueSheetPath = cueSheetPath,
    loudnessLufs = loudnessLufs,
    truePeakDb = truePeakDb,
    bpm = bpm,
    musicalKey = musicalKey,
    lastModifiedTimestamp = lastModifiedTimestamp
).also { it.projectedHasLyrics = hasLyrics }

