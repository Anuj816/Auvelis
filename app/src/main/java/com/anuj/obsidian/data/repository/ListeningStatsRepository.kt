package com.anuj.obsidian.data.repository

import android.util.Log
import com.anuj.obsidian.data.local.ListeningStatsDao
import com.anuj.obsidian.data.local.PlayedSongHistoryDao
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.ArtistListeningStat
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreListeningStat
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.TrackListeningStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * ListeningStatsRepository: Tracks audio listening habits, computes analytics summary
 * (top artists, top genres, play counts), and persists played-song history for Spotify-style recommendations.
 */
class ListeningStatsRepository(
    private val listeningStatsDao: ListeningStatsDao,
    allTracksFlow: Flow<List<DownloadedTrack>>,
    private val playedSongHistoryDao: PlayedSongHistoryDao? = null
) {
    val recentlyPlayedTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsDao.getRecentlyPlayedTracks()

    private val recentHistoryFlow: Flow<List<PlayedSongHistory>> =
        playedSongHistoryDao?.getRecentHistory(limit = 80) ?: flowOf(emptyList())

    private val topAffinityHistoryFlow: Flow<List<PlayedSongHistory>> =
        playedSongHistoryDao?.getTopAffinityFlow(limit = 50) ?: flowOf(emptyList())

    val playedSongHistoryFlow: Flow<List<PlayedSongHistory>> = combine(
        recentHistoryFlow,
        topAffinityHistoryFlow
    ) { recent, topAffinity ->
        if (topAffinity.isEmpty()) recent
        else (recent + topAffinity).distinctBy { it.songKey }
    }.flowOn(Dispatchers.Default)

    val persistedRecentlyPlayedTracksFlow: Flow<List<DownloadedTrack>> =
        recentHistoryFlow
            .map { entries ->
                val count = minOf(entries.size, 60)
                val out = ArrayList<DownloadedTrack>(count)
                for (i in 0 until count) {
                    out.add(entries[i].toDownloadedTrack())
                }
                out
            }
            .distinctUntilChanged()

    val onRepeatTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsDao.getOnRepeatTracks(
        sinceTimestampMs = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
    )

    val forgottenFavoritesTracksFlow: Flow<List<DownloadedTrack>> = listeningStatsDao.getForgottenFavoritesTracks(
        beforeTimestampMs = System.currentTimeMillis() - 60L * 24L * 60L * 60L * 1000L
    )

    private val allHistoryFlow: Flow<List<PlayedSongHistory>> =
        playedSongHistoryDao?.getAllHistoryFlow() ?: flowOf(emptyList())

    val analyticsSummary: Flow<AnalyticsSummary> = combine(
        allTracksFlow,
        listeningStatsDao.getAllStats(),
        allHistoryFlow
    ) { tracksList, statsList, historyList ->
        if (statsList.isEmpty() && historyList.isEmpty()) {
            return@combine AnalyticsSummary(hasEnoughData = false)
        }

        data class MergedTrackStat(
            val track: DownloadedTrack,
            var playCount: Int,
            var lastPlayedTimestamp: Long
        )

        val tracksMap = HashMap<Long, DownloadedTrack>(tracksList.size)
        for (t in tracksList) {
            tracksMap[t.id] = t
        }
        var lazyTracksBySongKey: HashMap<String, DownloadedTrack>? = null
        val mergedByKey = LinkedHashMap<String, MergedTrackStat>(statsList.size + historyList.size)

        for (stat in statsList) {
            if (stat.playCount <= 0) continue
            val track = tracksMap[stat.trackId] ?: continue
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            val existing = mergedByKey[key]
            if (existing == null) {
                mergedByKey[key] = MergedTrackStat(track, stat.playCount, stat.lastPlayedTimestamp)
            } else {
                existing.playCount = maxOf(existing.playCount, stat.playCount)
                existing.lastPlayedTimestamp = maxOf(existing.lastPlayedTimestamp, stat.lastPlayedTimestamp)
            }
        }

        for (entry in historyList) {
            val plays = maxOf(entry.playCount, entry.completedCount)
            if (plays <= 0 || entry.title.isBlank()) continue
            val key = entry.songKey.ifBlank { PlayedSongHistory.buildSongKey(entry.title, entry.artist) }
            val resolvedTrack = tracksMap[entry.trackId] ?: run {
                val bySongKey = lazyTracksBySongKey ?: HashMap<String, DownloadedTrack>(tracksList.size).also { map ->
                    for (t in tracksList) {
                        map[PlayedSongHistory.buildSongKey(t.title, t.artist)] = t
                    }
                    lazyTracksBySongKey = map
                }
                bySongKey[key] ?: entry.toDownloadedTrack()
            }
            val existing = mergedByKey[key]
            if (existing == null) {
                mergedByKey[key] = MergedTrackStat(resolvedTrack, plays, entry.lastPlayedTimestamp)
            } else {
                existing.playCount = maxOf(existing.playCount, plays)
                existing.lastPlayedTimestamp = maxOf(existing.lastPlayedTimestamp, entry.lastPlayedTimestamp)
            }
        }

        if (mergedByKey.isEmpty()) {
            return@combine AnalyticsSummary(hasEnoughData = false)
        }

        var totalPlays = 0
        for (stat in mergedByKey.values) {
            totalPlays += stat.playCount
        }
        if (totalPlays <= 0) {
            return@combine AnalyticsSummary(hasEnoughData = false)
        }

        val artistPlays = HashMap<String, Int>()
        val artistUniqueTracks = HashMap<String, MutableSet<String>>()
        val albumPlays = HashMap<String, Int>()
        val albumArtist = HashMap<String, String>()
        val albumUniqueTracks = HashMap<String, MutableSet<String>>()
        val genrePlays = HashMap<String, Int>()

        var totalListeningDurationSec = 0L
        var losslessPlays = 0

        for ((songKey, stat) in mergedByKey) {
            val track = stat.track
            val artist = track.artist.trim().ifBlank { "Unknown Artist" }
            artistPlays[artist] = (artistPlays[artist] ?: 0) + stat.playCount
            artistUniqueTracks.getOrPut(artist) { HashSet() }.add(songKey)

            val rawAlbum = track.album.trim()
            if (rawAlbum.isNotBlank() &&
                !rawAlbum.equals("Unknown Album", ignoreCase = true) &&
                !rawAlbum.equals("Single", ignoreCase = true)
            ) {
                albumPlays[rawAlbum] = (albumPlays[rawAlbum] ?: 0) + stat.playCount
                albumArtist.putIfAbsent(rawAlbum, artist)
                albumUniqueTracks.getOrPut(rawAlbum) { HashSet() }.add(songKey)
            }

            val rawGenre = track.genre.trim()
            if (rawGenre.isNotBlank() &&
                !rawGenre.equals("Unknown", ignoreCase = true) &&
                !rawGenre.equals("Lossless Master", ignoreCase = true) &&
                !rawGenre.equals("Lossless Studio", ignoreCase = true)
            ) {
                genrePlays[rawGenre] = (genrePlays[rawGenre] ?: 0) + stat.playCount
            }

            val durSec = if (track.durationSeconds > 0) track.durationSeconds.toLong() else 180L
            totalListeningDurationSec += (durSec * stat.playCount)
            if (ListeningAnalyticsAndFolderManager.isLosslessTrack(track)) {
                losslessPlays += stat.playCount
            }
        }

        val topArtistsList = artistPlays.entries
            .sortedByDescending { it.value }
            .map { entry ->
                ArtistListeningStat(
                    artist = entry.key,
                    totalPlays = entry.value,
                    trackCount = artistUniqueTracks[entry.key]?.size ?: 1
                )
            }

        val topAlbumsList = albumPlays.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { entry ->
                com.anuj.obsidian.data.model.AlbumListeningStat(
                    album = entry.key,
                    artist = albumArtist[entry.key] ?: "Unknown Artist",
                    totalPlays = entry.value,
                    trackCount = albumUniqueTracks[entry.key]?.size ?: 1
                )
            }

        val topGenresList = genrePlays.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { entry ->
                GenreListeningStat(
                    genre = entry.key,
                    totalPlays = entry.value
                )
            }

        val topArtistEntry = topArtistsList.firstOrNull()
        val topGenreEntry = topGenresList.firstOrNull()

        val mergedValues = mergedByKey.values
        val topTracksList = mergedValues
            .sortedWith(compareByDescending<MergedTrackStat> { it.playCount }.thenByDescending { it.lastPlayedTimestamp })
            .take(20)
            .map { Pair(it.track, it.playCount) }

        val recentTracksList = mergedValues
            .sortedByDescending { it.lastPlayedTimestamp }
            .take(20)
            .map { Pair(it.track, it.lastPlayedTimestamp) }

        val losslessPercent = ((losslessPlays * 100.0) / totalPlays.coerceAtLeast(1)).toInt().coerceIn(0, 100)

        AnalyticsSummary(
            hasEnoughData = true,
            topArtist = topArtistEntry?.artist,
            topArtistPlays = topArtistEntry?.totalPlays ?: 0,
            topGenre = topGenreEntry?.genre,
            topGenrePlays = topGenreEntry?.totalPlays ?: 0,
            topTrack = topTracksList.firstOrNull(),
            totalListeningDurationMinutes = (totalListeningDurationSec / 60L).coerceAtLeast(1L),
            totalListeningSeconds = totalListeningDurationSec,
            totalPlays = totalPlays,
            uniqueTracksPlayed = mergedByKey.size,
            uniqueArtistsPlayed = artistPlays.size,
            losslessPurityPercent = losslessPercent,
            topArtists = topArtistsList,
            topAlbums = topAlbumsList,
            topGenres = topGenresList,
            topTracks = topTracksList,
            recentPlays = recentTracksList
        )
    }.flowOn(Dispatchers.Default)

    suspend fun recordTrackPlayed(trackId: Long) = withContext(Dispatchers.IO) {
        if (trackId <= 0L) return@withContext
        try {
            val updated = listeningStatsDao.incrementPlayCount(trackId)
            if (updated == 0) {
                listeningStatsDao.insertOrUpdate(
                    TrackListeningStat(
                        trackId = trackId,
                        playCount = 1,
                        lastPlayedTimestamp = System.currentTimeMillis()
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("ListeningStatsRepo", "Failed to record track play for $trackId: ${e.message}")
        }
    }

    suspend fun recordSongStarted(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        if (track.title.isBlank()) return@withContext
        val dao = playedSongHistoryDao ?: return@withContext
        try {
            val now = System.currentTimeMillis()
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            val updated = dao.incrementPlayStart(
                songKey = key,
                trackId = track.id,
                albumArtUrl = track.albumArtUrl.trim(),
                localFilePath = track.localFilePath.trim(),
                genre = track.genre.trim(),
                timestamp = now
            )
            if (updated == 0) {
                dao.upsert(PlayedSongHistory.fromTrack(track, timestamp = now))
            }
        } catch (e: Exception) {
            Log.e("ListeningStatsRepo", "Failed to record song start '${track.title}': ${e.message}")
        }
    }

    suspend fun recordSongCompleted(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        if (track.id > 0L) {
            recordTrackPlayed(track.id)
        }
        val dao = playedSongHistoryDao ?: return@withContext
        if (track.title.isBlank()) return@withContext
        try {
            val now = System.currentTimeMillis()
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            val updated = dao.incrementCompleted(key, now)
            if (updated == 0) {
                dao.upsert(PlayedSongHistory.fromTrack(track, timestamp = now).copy(completedCount = 1))
            }
        } catch (e: Exception) {
            Log.e("ListeningStatsRepo", "Failed to record song completion '${track.title}': ${e.message}")
        }
    }

    suspend fun recordSongSkipped(track: DownloadedTrack) = withContext(Dispatchers.IO) {
        val dao = playedSongHistoryDao ?: return@withContext
        if (track.title.isBlank()) return@withContext
        try {
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            dao.incrementSkip(key)
        } catch (e: Exception) {
            Log.e("ListeningStatsRepo", "Failed to record song skip '${track.title}': ${e.message}")
        }
    }

    suspend fun getPlayedHistorySnapshot(limit: Int = 100): List<PlayedSongHistory> = withContext(Dispatchers.IO) {
        val dao = playedSongHistoryDao ?: return@withContext emptyList()
        try {
            val recent = dao.getRecentHistoryList(limit)
            val topAffinity = dao.getTopAffinityList((limit / 2).coerceAtLeast(30))
            (recent + topAffinity).distinctBy { it.songKey }
        } catch (e: Exception) {
            Log.e("ListeningStatsRepo", "Failed to read played history snapshot: ${e.message}")
            emptyList()
        }
    }
}
