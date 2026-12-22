package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.AlbumListeningStat
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.ArtistListeningStat
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreListeningStat
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.WrappedPeriod
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/**
 * Screen-scoped ViewModel for Obsidian Wrapped & Analytics.
 * Supports All-Time, Last 30 Days, and Last 7 Days views by fusing Room playback history
 * with timestamped local play sessions and lifetime cumulative totals.
 */
class AnalyticsViewModel(application: Application) : AndroidViewModel(application) {

    private val _selectedPeriod = MutableStateFlow(WrappedPeriod.ALL_TIME)
    val selectedPeriod: StateFlow<WrappedPeriod> = _selectedPeriod.asStateFlow()

    private val _refreshNonce = MutableStateFlow(0)

    fun selectPeriod(period: WrappedPeriod) {
        _selectedPeriod.value = period
    }

    fun refresh() {
        // Rebuild the Wrapped report but keep parsed play events cached.
        ListeningAnalyticsAndFolderManager.invalidateReportCache()
        _refreshNonce.value = _refreshNonce.value + 1
    }

    val analyticsSummary: StateFlow<AnalyticsSummary> = (
        if (ObsidianApplication.isInitialized) {
            combine(
                ObsidianApplication.repository.analyticsSummary,
                ObsidianApplication.repository.allTracks,
                _selectedPeriod,
                _refreshNonce
            ) { roomSummary, libraryTracks, period, _ ->
                buildWrappedForPeriod(
                    roomSummary = roomSummary,
                    libraryTracks = libraryTracks,
                    period = period
                )
            }.flowOn(Dispatchers.Default).distinctUntilChanged()
        } else {
            flowOf(AnalyticsSummary())
        }
        ).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AnalyticsSummary()
        )

    private fun buildWrappedForPeriod(
        roomSummary: AnalyticsSummary,
        libraryTracks: List<DownloadedTrack>,
        period: WrappedPeriod
    ): AnalyticsSummary {
        val ctx = getApplication<Application>()
        val sinceMs = if (period.windowMs > 0L) {
            (System.currentTimeMillis() - period.windowMs).coerceAtLeast(1L)
        } else {
            0L
        }
        val rewind = ListeningAnalyticsAndFolderManager.buildRewindReport(
            context = ctx,
            libraryTracks = libraryTracks,
            sinceTimestampMs = sinceMs
        )

        if (period == WrappedPeriod.ALL_TIME && roomSummary.hasEnoughData) {
            val totalPlays = maxOf(roomSummary.totalPlays, rewind.totalPlaysRecorded)
            val totalMinutes = maxOf(roomSummary.totalListeningDurationMinutes, rewind.totalListeningMinutes)
            val purity = if (rewind.hasListeningData) rewind.losslessPurityPercent else roomSummary.losslessPurityPercent
            return roomSummary.copy(
                period = period,
                totalPlays = totalPlays,
                totalListeningDurationMinutes = totalMinutes,
                peakListeningHourLabel = rewind.peakHourLabel,
                losslessPurityPercent = purity,
                personaTitle = rewind.personaTitle.ifBlank { "Auvelis Harmonic Curator" },
                personaSubtitle = rewind.personaSubtitle,
                hourlyDistribution = rewind.hourlyDistribution,
                currentStreakDays = rewind.currentStreakDays,
                listeningDaysLast30 = rewind.listeningDaysLast30,
                playsLast30Days = rewind.playsLast30Days,
                minutesLast30Days = rewind.minutesLast30Days,
                dailyPlaysLast14 = rewind.dailyPlaysLast14
            )
        }

        if (!rewind.hasListeningData) {
            return AnalyticsSummary(hasEnoughData = false, period = period)
        }

        val tracksById = libraryTracks.associateBy { it.id }
        val tracksByKey = libraryTracks.associateBy {
            PlayedSongHistory.buildSongKey(it.title, it.artist)
        }

        val resolvedTopTracks: List<Pair<DownloadedTrack, Int>> = rewind.topTracks.map { stat ->
            val key = PlayedSongHistory.buildSongKey(stat.title, stat.artist)
            val resolved = tracksById[stat.trackId]
                ?: tracksByKey[key]
                ?: DownloadedTrack(
                    id = stat.trackId,
                    title = stat.title,
                    artist = stat.artist,
                    album = stat.album,
                    format = "AUDIO",
                    durationSeconds = ((stat.totalListeningMinutes * 60L) / stat.playCount.coerceAtLeast(1)).toInt().coerceAtLeast(120)
                )
            resolved to stat.playCount
        }

        val topArtists = rewind.topArtists.map { (artist, plays) ->
            ArtistListeningStat(
                artist = artist,
                totalPlays = plays,
                trackCount = resolvedTopTracks.count { it.first.artist.equals(artist, ignoreCase = true) }.coerceAtLeast(1)
            )
        }
        val albumArtistByKey = HashMap<String, String>(libraryTracks.size.coerceAtLeast(16))
        for (track in libraryTracks) {
            val albKey = track.album.trim().lowercase(java.util.Locale.ROOT)
            if (albKey.isNotEmpty() && !albumArtistByKey.containsKey(albKey) && track.artist.isNotBlank()) {
                albumArtistByKey[albKey] = track.artist
            }
        }
        val topAlbums = rewind.topAlbums.map { (album, plays) ->
            val albKey = album.trim().lowercase(java.util.Locale.ROOT)
            val matchingArtist = albumArtistByKey[albKey]
                ?: resolvedTopTracks.firstOrNull { it.first.album.equals(album, ignoreCase = true) }?.first?.artist
                ?: "Various Artists"
            AlbumListeningStat(
                album = album,
                artist = matchingArtist,
                totalPlays = plays,
                trackCount = 1
            )
        }
        val topGenres = rewind.topGenres.map { (genre, plays) ->
            GenreListeningStat(genre = genre, totalPlays = plays)
        }

        return AnalyticsSummary(
            hasEnoughData = true,
            period = period,
            topArtist = topArtists.firstOrNull()?.artist,
            topArtistPlays = topArtists.firstOrNull()?.totalPlays ?: 0,
            topGenre = topGenres.firstOrNull()?.genre,
            topGenrePlays = topGenres.firstOrNull()?.totalPlays ?: 0,
            topTrack = resolvedTopTracks.firstOrNull(),
            totalListeningDurationMinutes = rewind.totalListeningMinutes,
            totalListeningSeconds = rewind.totalListeningMinutes * 60L,
            totalPlays = rewind.totalPlaysRecorded,
            uniqueTracksPlayed = rewind.uniqueTracksCount,
            uniqueArtistsPlayed = rewind.uniqueArtistsCount,
            peakListeningHourLabel = rewind.peakHourLabel,
            losslessPurityPercent = rewind.losslessPurityPercent,
            personaTitle = rewind.personaTitle,
            personaSubtitle = rewind.personaSubtitle,
            hourlyDistribution = rewind.hourlyDistribution,
            currentStreakDays = rewind.currentStreakDays,
            listeningDaysLast30 = rewind.listeningDaysLast30,
            playsLast30Days = rewind.playsLast30Days,
            minutesLast30Days = rewind.minutesLast30Days,
            dailyPlaysLast14 = rewind.dailyPlaysLast14,
            topArtists = topArtists,
            topAlbums = topAlbums,
            topGenres = topGenres,
            topTracks = resolvedTopTracks
        )
    }
}

