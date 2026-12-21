package com.anuj.obsidian.data.model

enum class WrappedPeriod(val label: String, val windowMs: Long) {
    ALL_TIME("All Time", 0L),
    LAST_30_DAYS("30 Days", 30L * 24L * 60L * 60L * 1000L),
    LAST_7_DAYS("7 Days", 7L * 24L * 60L * 60L * 1000L)
}

@androidx.compose.runtime.Immutable
data class ArtistListeningStat(
    val artist: String,
    val totalPlays: Int,
    val trackCount: Int
)

@androidx.compose.runtime.Immutable
data class AlbumListeningStat(
    val album: String,
    val artist: String,
    val totalPlays: Int,
    val trackCount: Int
)

@androidx.compose.runtime.Immutable
data class GenreListeningStat(
    val genre: String,
    val totalPlays: Int
)

@androidx.compose.runtime.Immutable
data class AnalyticsSummary(
    val hasEnoughData: Boolean = false,
    val period: WrappedPeriod = WrappedPeriod.ALL_TIME,
    val topArtist: String? = null,
    val topArtistPlays: Int = 0,
    val topGenre: String? = null,
    val topGenrePlays: Int = 0,
    val topTrack: Pair<DownloadedTrack, Int>? = null,
    val totalListeningDurationMinutes: Long = 0,
    val totalListeningSeconds: Long = 0,
    val totalPlays: Int = 0,
    val uniqueTracksPlayed: Int = 0,
    val uniqueArtistsPlayed: Int = 0,
    val peakListeningHourLabel: String = "—",
    val losslessPurityPercent: Int = 0,
    val personaTitle: String = "",
    val personaSubtitle: String = "",
    val hourlyDistribution: List<Int> = emptyList(),
    val currentStreakDays: Int = 0,
    val listeningDaysLast30: Int = 0,
    val playsLast30Days: Int = 0,
    val minutesLast30Days: Long = 0L,
    val dailyPlaysLast14: List<Int> = emptyList(),
    val topArtists: List<ArtistListeningStat> = emptyList(),
    val topAlbums: List<AlbumListeningStat> = emptyList(),
    val topGenres: List<GenreListeningStat> = emptyList(),
    val topTracks: List<Pair<DownloadedTrack, Int>> = emptyList(),
    val recentPlays: List<Pair<DownloadedTrack, Long>> = emptyList()
)

