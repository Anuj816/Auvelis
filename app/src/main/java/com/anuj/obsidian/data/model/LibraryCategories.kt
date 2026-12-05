package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable

private fun isCandidateArtTrack(track: DownloadedTrack): Boolean {
    val url = track.albumArtUrl.trim()
    if (url.isNotEmpty() && url != "NO_ART" && !url.contains("picsum.photos")) return true
    return track.localFilePath.isNotBlank() || track.id > 0L
}

@Immutable
data class AlbumInfo(
    val title: String,
    val artist: String,
    val coverArtUrl: String,
    val year: String,
    val tracks: List<DownloadedTrack>
) {
    val totalDurationSeconds: Int = tracks.sumOf { it.durationSeconds }
    val totalSizeMb: Float = tracks.sumOf { it.fileSizeMb.toDouble() }.toFloat()
    val isLossless: Boolean = tracks.any {
        it.bitDepth.contains("24") || it.sampleRate.contains("96") || it.sampleRate.contains("192")
    }
    val primaryArtTrack: DownloadedTrack? = tracks.firstOrNull(::isCandidateArtTrack)
    val stableKey: String = "album_${title}_${artist}_${tracks.firstOrNull()?.id ?: 0L}"
}

@Immutable
data class ArtistInfo(
    val name: String,
    val albumCount: Int,
    val tracks: List<DownloadedTrack>
) {
    val totalDurationSeconds: Int = tracks.sumOf { it.durationSeconds }
    val isLossless: Boolean = tracks.any { it.bitDepth.contains("24") }
    val primaryArtTrack: DownloadedTrack? = tracks.firstOrNull(::isCandidateArtTrack)
    val stableKey: String = "artist_${name}_${tracks.firstOrNull()?.id ?: 0L}"
}

@Immutable
data class GenreInfo(
    val name: String,
    val tracks: List<DownloadedTrack>
) {
    val totalDurationSeconds: Int = tracks.sumOf { it.durationSeconds }
    val stableKey: String = "genre_${name}_${tracks.firstOrNull()?.id ?: 0L}"
}
