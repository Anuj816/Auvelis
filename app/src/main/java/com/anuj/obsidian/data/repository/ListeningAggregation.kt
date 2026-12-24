package com.anuj.obsidian.data.repository

import com.anuj.obsidian.data.repository.discovery.MusicSimilarityScorer
import java.util.Calendar

/**
 * Pure aggregation for the Wrapped / Rewind report. No Android dependencies, so the
 * counting and day-boundary rules are unit-testable on the JVM.
 */

internal data class ListeningHabitSnapshot(
    val currentStreakDays: Int,
    val listeningDaysLast30: Int,
    val playsLast30Days: Int,
    val minutesLast30Days: Long,
    val dailyPlaysLast14: List<Int>
)

internal data class ListeningAggregates(
    val matchingEventCount: Int,
    val eventDurationMs: Long,
    val eventLosslessCount: Int,
    val hourly: List<Int>,
    val topArtists: List<Pair<String, Int>>,
    val topAlbums: List<Pair<String, Int>>,
    val topGenres: List<Pair<String, Int>>,
    val topTracks: List<WrappedTrackStat>,
    val uniqueTracksCount: Int,
    val uniqueArtistsCount: Int
)

/**
 * Credits that belong to the release, not the song identity: featuring artists and
 * remaster tags must aggregate together with the plain title, while recording variants
 * (Live, Remix, Acoustic...) are deliberately left for the canonical identity to split.
 * The artist stays part of the key, so two different songs that share a title do not merge.
 */
private val TITLE_CREDIT_REGEX = Regex(
    "\\s*[\\(\\[\\{]\\s*(?:(?:feat|ft|featuring)\\.?\\s+[^\\)\\]\\}]*|remaster(?:ed)?(?:\\s+\\d{4})?)[\\)\\]\\}]|\\s+(?:feat|ft|featuring)\\.?\\s+.+$",
    RegexOption.IGNORE_CASE
)

internal fun canonicalPlayKey(title: String, artist: String, album: String): String {
    val strippedTitle = if (TITLE_CREDIT_REGEX.containsMatchIn(title)) {
        TITLE_CREDIT_REGEX.replace(title, " ")
    } else {
        title
    }
    return MusicSimilarityScorer.canonicalTrackIdentity(strippedTitle, artist, album)
}

/** Local calendar day (timezone-aware, leap-day safe). */
internal fun dayKey(cal: Calendar): Int = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)

/**
 * Hour of the day in the device's current timezone, re-derived from the stored epoch
 * timestamp so travel and DST cannot leave the hourly chart disagreeing with the day chart.
 * Legacy records without a timestamp fall back to the hour captured at record time.
 */
internal fun eventHourOfDay(ev: PlayEventRecord, cal: Calendar): Int {
    if (ev.timestamp > 0L) {
        cal.timeInMillis = ev.timestamp
        return cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
    }
    return ev.hour.coerceIn(0, 23)
}

internal fun aggregateListeningEvents(
    events: List<PlayEventRecord>,
    sinceTimestampMs: Long,
    cal: Calendar = Calendar.getInstance()
): ListeningAggregates {
    val hourly = IntArray(24)
    // Counts are keyed by normalized identity so casing/spacing/feature credits don't split
    // one song or artist into several; display names keep the first-seen original casing.
    val artistCounts = HashMap<String, Int>()
    val artistDisplayNames = HashMap<String, String>()
    val albumCounts = HashMap<String, Int>()
    val albumDisplayNames = HashMap<String, String>()
    val genreCounts = HashMap<String, Int>()
    val genreDisplayNames = HashMap<String, String>()
    class TrackAccumulator(
        var trackId: Long,
        val title: String,
        val artist: String,
        val album: String,
        var plays: Int = 0,
        var durationMs: Long = 0L
    )
    val trackAccMap = HashMap<String, TrackAccumulator>()

    var eventDurationMs = 0L
    var eventLosslessCount = 0
    var matchingEventCount = 0

    for (ev in events) {
        if (sinceTimestampMs > 0L && ev.timestamp < sinceTimestampMs) continue
        matchingEventCount++
        eventDurationMs += ev.durationMs
        if (ev.isLossless) eventLosslessCount++
        hourly[eventHourOfDay(ev, cal)]++

        val primaryArtistNorm = MusicSimilarityScorer.extractPrimaryArtistNorm(ev.artist)
            .ifBlank { MusicSimilarityScorer.normalizeToken(ev.artist) }
        if (primaryArtistNorm.isNotBlank()) {
            artistCounts[primaryArtistNorm] = (artistCounts[primaryArtistNorm] ?: 0) + 1
            val primaryArtistName = RecommendationEngine
                .splitArtists(ev.artist).firstOrNull()?.trim().orEmpty()
            if (primaryArtistName.isNotBlank()) {
                artistDisplayNames.putIfAbsent(primaryArtistNorm, primaryArtistName)
            }
        }
        if (ev.album.isNotBlank() &&
            !ev.album.equals("Single", ignoreCase = true) &&
            !ev.album.equals("Unknown Album", ignoreCase = true)
        ) {
            val albumKey = "$primaryArtistNorm::${MusicSimilarityScorer.normalizeToken(ev.album)}"
            albumCounts[albumKey] = (albumCounts[albumKey] ?: 0) + 1
            albumDisplayNames.putIfAbsent(albumKey, ev.album.trim())
        }
        if (ev.genre.isNotBlank() &&
            !ev.genre.equals("Unknown", ignoreCase = true) &&
            !ev.genre.equals("Lossless Studio", ignoreCase = true) &&
            !ev.genre.equals("Lossless Master", ignoreCase = true)
        ) {
            val genreKey = MusicSimilarityScorer.normalizeToken(ev.genre)
            if (genreKey.isNotBlank()) {
                genreCounts[genreKey] = (genreCounts[genreKey] ?: 0) + 1
                genreDisplayNames.putIfAbsent(genreKey, ev.genre.trim())
            }
        }

        // Canonical identity strips promo suffixes, collapses whitespace/punctuation and
        // separates recording variants, so re-tagged copies of one song count together.
        val songKey = canonicalPlayKey(ev.title, ev.artist, ev.album)
        val acc = trackAccMap.getOrPut(songKey) {
            TrackAccumulator(
                trackId = ev.trackId,
                title = ev.title,
                artist = ev.artist,
                album = ev.album
            )
        }
        if (acc.trackId <= 0L && ev.trackId > 0L) acc.trackId = ev.trackId
        acc.plays++
        acc.durationMs += ev.durationMs
    }

    val topTracks = trackAccMap.values
        .sortedWith(compareByDescending<TrackAccumulator> { it.plays }.thenByDescending { it.durationMs })
        .take(5)
        .map {
            WrappedTrackStat(
                trackId = it.trackId,
                title = it.title,
                artist = it.artist,
                album = it.album,
                playCount = it.plays,
                totalListeningMinutes = (it.durationMs / 60_000L).coerceAtLeast(1L)
            )
        }

    return ListeningAggregates(
        matchingEventCount = matchingEventCount,
        eventDurationMs = eventDurationMs,
        eventLosslessCount = eventLosslessCount,
        hourly = hourly.toList(),
        topArtists = artistCounts.entries.sortedByDescending { it.value }.take(5)
            .map { (key, plays) -> (artistDisplayNames[key] ?: key) to plays },
        topAlbums = albumCounts.entries.sortedByDescending { it.value }.take(5)
            .map { (key, plays) -> (albumDisplayNames[key] ?: key) to plays },
        topGenres = genreCounts.entries.sortedByDescending { it.value }.take(5)
            .map { (key, plays) -> (genreDisplayNames[key] ?: key) to plays },
        topTracks = topTracks,
        uniqueTracksCount = trackAccMap.size,
        uniqueArtistsCount = artistCounts.size
    )
}

/**
 * Day-level habit metrics from timestamped play events: current consecutive-day streak,
 * trailing 30 calendar days of plays/minutes/active days and a 14-day activity strip
 * (oldest first). Events without a timestamp (legacy records) are ignored rather than guessed.
 */
internal fun buildListeningHabitSnapshot(
    events: List<PlayEventRecord>,
    nowMs: Long = System.currentTimeMillis(),
    cal: Calendar = Calendar.getInstance()
): ListeningHabitSnapshot {
    // Map each of the last 14 calendar days to its strip index (0 = oldest) in local time.
    val last14DayIndex = HashMap<Int, Int>(16)
    cal.timeInMillis = nowMs
    for (daysAgo in 0 until 14) {
        last14DayIndex[dayKey(cal)] = 13 - daysAgo
        cal.add(Calendar.DAY_OF_YEAR, -1)
    }

    // Trailing 30 days means 30 local calendar days (today included), not 30*24 hours,
    // so a DST shift cannot silently drop or add a day.
    cal.timeInMillis = nowMs
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    cal.add(Calendar.DAY_OF_YEAR, -29)
    val cutoff30Ms = cal.timeInMillis

    val playedDayKeys = HashSet<Int>()
    val last14Plays = IntArray(14)
    val last30DayKeys = HashSet<Int>()
    var plays30 = 0
    var duration30Ms = 0L
    for (ev in events) {
        if (ev.timestamp <= 0L) continue
        cal.timeInMillis = ev.timestamp
        val key = dayKey(cal)
        playedDayKeys.add(key)
        last14DayIndex[key]?.let { last14Plays[it]++ }
        if (ev.timestamp >= cutoff30Ms) {
            plays30++
            duration30Ms += ev.durationMs
            last30DayKeys.add(key)
        }
    }

    var streak = 0
    if (playedDayKeys.isNotEmpty()) {
        cal.timeInMillis = nowMs
        // An unplayed today does not break the streak until the day is over.
        if (!playedDayKeys.contains(dayKey(cal))) cal.add(Calendar.DAY_OF_YEAR, -1)
        while (playedDayKeys.contains(dayKey(cal))) {
            streak++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
    }

    return ListeningHabitSnapshot(
        currentStreakDays = streak,
        listeningDaysLast30 = last30DayKeys.size,
        playsLast30Days = plays30,
        minutesLast30Days = duration30Ms / 60_000L,
        dailyPlaysLast14 = last14Plays.toList()
    )
}
