package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.discovery.MusicSimilarityScorer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

@androidx.compose.runtime.Immutable
data class WrappedTrackStat(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val playCount: Int,
    val totalListeningMinutes: Long
)

@androidx.compose.runtime.Immutable
data class PlayEventRecord(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val durationMs: Long,
    val isLossless: Boolean,
    val hour: Int,
    val timestamp: Long
)

@androidx.compose.runtime.Immutable
data class RewindAnalyticsReport(
    val totalListeningMinutes: Long,
    val totalPlaysRecorded: Int,
    val losslessPurityPercent: Int,
    val personaTitle: String,
    val personaSubtitle: String,
    val hourlyDistribution: List<Int>, // 24 hours (0..23)
    val topArtists: List<Pair<String, Int>>,
    val topAlbums: List<Pair<String, Int>>,
    val topGenres: List<Pair<String, Int>>,
    val peakHourLabel: String,
    val topTracks: List<WrappedTrackStat> = emptyList(),
    val uniqueTracksCount: Int = 0,
    val uniqueArtistsCount: Int = 0,
    // Habit metrics derived from stored per-play timestamps (never from library metadata).
    val currentStreakDays: Int = 0,
    val listeningDaysLast30: Int = 0,
    val playsLast30Days: Int = 0,
    val minutesLast30Days: Long = 0L,
    val dailyPlaysLast14: List<Int> = emptyList(),
    val hasListeningData: Boolean = totalPlaysRecorded > 0
)

@androidx.compose.runtime.Immutable
data class AlbumVisualPin(
    val albumKey: String,
    val visualizerPresetIndex: Int,
    val themePaletteId: String
)

@androidx.compose.runtime.Immutable
data class MusicDirectoryFolder(
    val folderPath: String,
    val folderName: String,
    val tracks: List<DownloadedTrack>,
    val totalSizeMb: Double,
    val primaryFormatBadge: String
)

/**
 * Module 6 & Module 7 Engine:
 * - [ListeningAnalyticsManager]: Records real track play sessions with persistent lifetime totals
 *   and synthesizes the "Obsidian Wrapped / Rewind" Audiophile Listening Analytics report
 *   (Top 5 Songs/Artists/Albums/Genres, 24-hour distribution, Audiophile Purity %, Listener Persona).
 * - [AlbumVisualPinAndFolderManager]: Per-album visualizer/palette pinning +
 *   hierarchical local storage folder tree builder (`buildFolderHierarchy`).
 */
object ListeningAnalyticsAndFolderManager {

    private const val PREFS_REWIND = "obsidian_rewind_analytics_prefs"
    private const val KEY_EVENTS_JSON = "play_events_v1"
    private const val KEY_LIFETIME_PLAYS = "lifetime_play_count_v1"
    private const val KEY_LIFETIME_DURATION_MS = "lifetime_duration_ms_v1"
    private const val KEY_LIFETIME_LOSSLESS_PLAYS = "lifetime_lossless_plays_v1"
    private const val MAX_STORED_EVENTS = 3000
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    private val FOLDER_TRACK_COMPARATOR = compareBy<DownloadedTrack>(
        { it.discNumber },
        { it.trackNumber },
        { it.title }
    )
    private val FOLDER_ORDER_COMPARATOR = compareByDescending<MusicDirectoryFolder> { it.tracks.size }
        .thenBy { it.folderName }
    private const val PREFS_ALBUM_PIN = "obsidian_album_visual_pins"

    private val CALENDAR_THREAD_LOCAL = object : ThreadLocal<Calendar>() {
        override fun initialValue(): Calendar = Calendar.getInstance()
    }

    @Volatile private var cachedRewindReport: RewindAnalyticsReport? = null
    @Volatile private var cachedRewindSinceMs: Long = -1L
    @Volatile private var cachedRewindLibrarySize: Int = -1
    private val eventsCacheLock = Any()
    private var cachedEventsRawRef: String? = null
    private var cachedEventsList: ArrayList<PlayEventRecord>? = null
    private val albumPinMemoryCache = java.util.concurrent.ConcurrentHashMap<String, AlbumVisualPin>()

    internal fun isLosslessTrack(track: DownloadedTrack): Boolean {
        val fmt = track.format
        if (fmt.equals("FLAC", ignoreCase = true) ||
            fmt.equals("WAV", ignoreCase = true) ||
            fmt.equals("ALAC", ignoreCase = true) ||
            fmt.equals("AIFF", ignoreCase = true) ||
            fmt.equals("DSD", ignoreCase = true)
        ) {
            return true
        }
        if (fmt.length > 3 && (
                fmt.contains("FLAC", ignoreCase = true) ||
                    fmt.contains("WAV", ignoreCase = true) ||
                    fmt.contains("ALAC", ignoreCase = true) ||
                    fmt.contains("AIFF", ignoreCase = true) ||
                    fmt.contains("DSD", ignoreCase = true)
                )
        ) {
            return true
        }
        return track.bitrateKbps >= 700
    }

    fun clearCache() {
        invalidateReportCache()
        synchronized(eventsCacheLock) {
            cachedEventsRawRef = null
            cachedEventsList = null
        }
    }

    /**
     * Drops the derived Wrapped report only. Parsed play events stay cached because
     * [loadAllEventsCached] already re-parses whenever the stored raw JSON changes.
     */
    fun invalidateReportCache() {
        cachedRewindReport = null
        cachedRewindSinceMs = -1L
        cachedRewindLibrarySize = -1
    }

    private fun parseEventsJson(raw: String): ArrayList<PlayEventRecord> {
        if (raw.isBlank() || raw == "[]") return ArrayList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return ArrayList()
        val records = ArrayList<PlayEventRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim()
            if (title.isBlank()) continue
            records.add(
                PlayEventRecord(
                    trackId = obj.optLong("trackId", 0L),
                    title = title,
                    artist = obj.optString("artist").trim().ifBlank { "Unknown Artist" },
                    album = obj.optString("album").trim().ifBlank { "Single" },
                    genre = obj.optString("genre").trim(),
                    durationMs = obj.optLong("durationMs", 180_000L).coerceAtLeast(1_000L),
                    isLossless = obj.optBoolean("isLossless", false),
                    hour = obj.optInt("hour", 20).coerceIn(0, 23),
                    timestamp = obj.optLong("timestamp", 0L)
                )
            )
        }
        return records
    }

    private fun loadAllEventsCached(prefs: android.content.SharedPreferences): ArrayList<PlayEventRecord> {
        val raw = prefs.getString(KEY_EVENTS_JSON, "[]") ?: "[]"
        synchronized(eventsCacheLock) {
            val cached = cachedEventsList
            if (cached != null && cachedEventsRawRef === raw) {
                return cached
            }
            val parsed = parseEventsJson(raw)
            cachedEventsRawRef = raw
            cachedEventsList = parsed
            return parsed
        }
    }

    private fun serializePlayEvents(events: List<PlayEventRecord>): String {
        if (events.isEmpty()) return "[]"
        val sb = StringBuilder(events.size * 180 + 8)
        sb.append('[')
        for (i in events.indices) {
            if (i > 0) sb.append(',')
            val ev = events[i]
            sb.append("{\"trackId\":").append(ev.trackId)
                .append(",\"title\":").append(JSONObject.quote(ev.title))
                .append(",\"artist\":").append(JSONObject.quote(ev.artist))
                .append(",\"album\":").append(JSONObject.quote(ev.album))
                .append(",\"genre\":").append(JSONObject.quote(ev.genre))
                .append(",\"durationMs\":").append(ev.durationMs)
                .append(",\"isLossless\":").append(ev.isLossless)
                .append(",\"hour\":").append(ev.hour)
                .append(",\"timestamp\":").append(ev.timestamp)
                .append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun recordTrackPlay(
        context: Context,
        track: DownloadedTrack,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (track.title.isBlank()) return
        invalidateReportCache()
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
            val cal = (CALENDAR_THREAD_LOCAL.get() ?: Calendar.getInstance()).apply { timeInMillis = timestampMs }
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val durationMs = if (track.durationSeconds > 0) {
                track.durationSeconds.toLong() * 1000L
            } else {
                180_000L
            }
            val lossless = isLosslessTrack(track)
            val newRecord = PlayEventRecord(
                trackId = track.id,
                title = track.title.trim(),
                artist = track.artist.trim().ifBlank { "Unknown Artist" },
                album = track.album.trim().ifBlank { "Single" },
                genre = track.genre.trim(),
                durationMs = durationMs,
                isLossless = lossless,
                hour = hour,
                timestamp = timestampMs
            )

            val serialized = synchronized(eventsCacheLock) {
                val raw = prefs.getString(KEY_EVENTS_JSON, "[]") ?: "[]"
                val currentList = cachedEventsList?.takeIf { cachedEventsRawRef === raw }
                    ?: parseEventsJson(raw)
                val updatedList = ArrayList<PlayEventRecord>(minOf(currentList.size + 1, MAX_STORED_EVENTS))
                val startIdx = if (currentList.size >= MAX_STORED_EVENTS) {
                    currentList.size - (MAX_STORED_EVENTS - 1)
                } else 0
                for (i in startIdx until currentList.size) {
                    updatedList.add(currentList[i])
                }
                updatedList.add(newRecord)
                val json = serializePlayEvents(updatedList)
                cachedEventsList = updatedList
                cachedEventsRawRef = json
                json
            }

            val prevLifetimePlays = prefs.getInt(KEY_LIFETIME_PLAYS, 0)
            val prevLifetimeDuration = prefs.getLong(KEY_LIFETIME_DURATION_MS, 0L)
            val prevLifetimeLossless = prefs.getInt(KEY_LIFETIME_LOSSLESS_PLAYS, 0)

            prefs.edit()
                .putString(KEY_EVENTS_JSON, serialized)
                .putInt(KEY_LIFETIME_PLAYS, prevLifetimePlays + 1)
                .putLong(KEY_LIFETIME_DURATION_MS, prevLifetimeDuration + durationMs)
                .putInt(KEY_LIFETIME_LOSSLESS_PLAYS, prevLifetimeLossless + if (lossless) 1 else 0)
                .apply()
        }
    }

    fun getPlayEvents(context: Context, sinceTimestampMs: Long = 0L): List<PlayEventRecord> {
        val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
        val cached = loadAllEventsCached(prefs)
        return synchronized(eventsCacheLock) {
            if (sinceTimestampMs <= 0L) {
                ArrayList(cached)
            } else {
                val filtered = ArrayList<PlayEventRecord>(cached.size)
                for (ev in cached) {
                    if (ev.timestamp >= sinceTimestampMs) {
                        filtered.add(ev)
                    }
                }
                filtered
            }
        }
    }

    /**
     * Day-level habit metrics from timestamped play events: current consecutive-day streak,
     * trailing 30-day plays/minutes/active days and a 14-day activity strip (oldest first).
     * Events without a timestamp (legacy records) are ignored rather than guessed.
     */
    private data class ListeningHabitSnapshot(
        val currentStreakDays: Int,
        val listeningDaysLast30: Int,
        val playsLast30Days: Int,
        val minutesLast30Days: Long,
        val dailyPlaysLast14: List<Int>
    )

    private fun dayKey(cal: Calendar): Int = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)

    private fun buildListeningHabitSnapshot(
        events: List<PlayEventRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): ListeningHabitSnapshot {
        val cal = CALENDAR_THREAD_LOCAL.get() ?: Calendar.getInstance()

        // Map each of the last 14 calendar days to its strip index (0 = oldest) in local time.
        val last14DayIndex = HashMap<Int, Int>(16)
        cal.timeInMillis = nowMs
        for (daysAgo in 0 until 14) {
            last14DayIndex[dayKey(cal)] = 13 - daysAgo
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }

        val playedDayKeys = HashSet<Int>()
        val last14Plays = IntArray(14)
        val last30DayKeys = HashSet<Int>()
        var plays30 = 0
        var duration30Ms = 0L
        val cutoff30Ms = nowMs - 30L * DAY_MS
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

    fun buildRewindReport(
        context: Context,
        libraryTracks: List<DownloadedTrack>,
        sinceTimestampMs: Long = 0L
    ): RewindAnalyticsReport {
        val existing = cachedRewindReport
        if (existing != null && cachedRewindLibrarySize == libraryTracks.size && cachedRewindSinceMs == sinceTimestampMs) {
            return existing
        }
        val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
        val allEvents = loadAllEventsCached(prefs)
        val habit = buildListeningHabitSnapshot(allEvents)

        val hourly = IntArray(24)
        // Counts are keyed by normalized identity so casing/spacing/feature credits don't split
        // one song or artist into several; display names keep the first-seen original casing.
        val artistCounts = HashMap<String, Int>()
        val artistDisplayNames = HashMap<String, String>()
        val albumCounts = HashMap<String, Int>()
        val albumDisplayNames = HashMap<String, String>()
        val genreCounts = HashMap<String, Int>()
        val genreDisplayNames = HashMap<String, String>()
        data class TrackAccumulator(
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

        for (ev in allEvents) {
            if (sinceTimestampMs > 0L && ev.timestamp < sinceTimestampMs) continue
            matchingEventCount++
            eventDurationMs += ev.durationMs
            if (ev.isLossless) eventLosslessCount++
            hourly[ev.hour]++

            val primaryArtistNorm = MusicSimilarityScorer.extractPrimaryArtistNorm(ev.artist)
                .ifBlank { MusicSimilarityScorer.normalizeToken(ev.artist) }
            if (primaryArtistNorm.isNotBlank()) {
                artistCounts[primaryArtistNorm] = (artistCounts[primaryArtistNorm] ?: 0) + 1
                val primaryArtistName = RecommendationEngine.splitArtists(ev.artist)
                    .firstOrNull()?.trim().orEmpty()
                if (primaryArtistName.isNotBlank()) {
                    artistDisplayNames.putIfAbsent(primaryArtistNorm, primaryArtistName)
                }
            }
            if (ev.album.isNotBlank() && !ev.album.equals("Single", ignoreCase = true) && !ev.album.equals("Unknown Album", ignoreCase = true)) {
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
            val songKey = MusicSimilarityScorer.canonicalTrackIdentity(ev.title, ev.artist, ev.album)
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

        val isAllTime = sinceTimestampMs <= 0L
        val lifetimePlays = if (isAllTime) prefs.getInt(KEY_LIFETIME_PLAYS, 0) else 0
        val lifetimeDurationMs = if (isAllTime) prefs.getLong(KEY_LIFETIME_DURATION_MS, 0L) else 0L
        val lifetimeLossless = if (isAllTime) prefs.getInt(KEY_LIFETIME_LOSSLESS_PLAYS, 0) else 0

        val totalCount = maxOf(matchingEventCount, lifetimePlays)
        val totalDurationMs = maxOf(eventDurationMs, lifetimeDurationMs)
        val losslessCount = maxOf(eventLosslessCount, lifetimeLossless)

        if (totalCount == 0) {
            val emptyReport = RewindAnalyticsReport(
                totalListeningMinutes = 0L,
                totalPlaysRecorded = 0,
                losslessPurityPercent = 0,
                personaTitle = "Ready for First Session",
                personaSubtitle = "Play your music to unlock your real Auvelis Wrapped stats, Top 5 charts, and listening DNA.",
                hourlyDistribution = List(24) { 0 },
                topArtists = emptyList(),
                topAlbums = emptyList(),
                topGenres = emptyList(),
                peakHourLabel = "—",
                topTracks = emptyList(),
                uniqueTracksCount = 0,
                uniqueArtistsCount = 0,
                currentStreakDays = habit.currentStreakDays,
                listeningDaysLast30 = habit.listeningDaysLast30,
                playsLast30Days = habit.playsLast30Days,
                minutesLast30Days = habit.minutesLast30Days,
                dailyPlaysLast14 = habit.dailyPlaysLast14,
                hasListeningData = false
            )
            cachedRewindLibrarySize = libraryTracks.size
            cachedRewindSinceMs = sinceTimestampMs
            cachedRewindReport = emptyReport
            return emptyReport
        }

        val totalMinutes = (totalDurationMs / 60_000L).coerceAtLeast(1L)
        val losslessPercent = ((losslessCount * 100.0) / totalCount.coerceAtLeast(1)).toInt().coerceIn(0, 100)

        val peakHour = hourly.indices.maxByOrNull { hourly[it] } ?: 21
        val peakHourLabel = if (matchingEventCount > 0) {
            val nextHour = (peakHour + 1) % 24
            "${if (peakHour < 10) "0" else ""}$peakHour:00 – ${if (nextHour < 10) "0" else ""}$nextHour:00"
        } else {
            "—"
        }

        val (personaTitle, personaSubtitle) = when {
            losslessPercent >= 75 && (peakHour >= 22 || peakHour <= 3) ->
                "Nocturnal Bit-Perfect Purist" to "Late-night studio FLAC listener with ultra-high dynamic fidelity."
            losslessPercent >= 65 ->
                "Reference Studio Master Architect" to "Prioritizes uncompressed lossless masters and transparent headroom."
            peakHour in 5..11 ->
                "Dawn Acoustic Navigator" to "High-tempo morning sessions across curated albums."
            else ->
                "Auvelis Harmonic Curator" to "Balanced cross-genre explorer with deep album rotation."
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

        val built = RewindAnalyticsReport(
            totalListeningMinutes = totalMinutes,
            totalPlaysRecorded = totalCount,
            losslessPurityPercent = losslessPercent,
            personaTitle = personaTitle,
            personaSubtitle = personaSubtitle,
            hourlyDistribution = hourly.toList(),
            topArtists = artistCounts.entries.sortedByDescending { it.value }.take(5)
                .map { (key, plays) -> (artistDisplayNames[key] ?: key) to plays },
            topAlbums = albumCounts.entries.sortedByDescending { it.value }.take(5)
                .map { (key, plays) -> (albumDisplayNames[key] ?: key) to plays },
            topGenres = genreCounts.entries.sortedByDescending { it.value }.take(5)
                .map { (key, plays) -> (genreDisplayNames[key] ?: key) to plays },
            peakHourLabel = peakHourLabel,
            topTracks = topTracks,
            uniqueTracksCount = trackAccMap.size,
            uniqueArtistsCount = artistCounts.size,
            currentStreakDays = habit.currentStreakDays,
            listeningDaysLast30 = habit.listeningDaysLast30,
            playsLast30Days = habit.playsLast30Days,
            minutesLast30Days = habit.minutesLast30Days,
            dailyPlaysLast14 = habit.dailyPlaysLast14,
            hasListeningData = true
        )
        cachedRewindLibrarySize = libraryTracks.size
        cachedRewindSinceMs = sinceTimestampMs
        cachedRewindReport = built
        return built
    }

    fun formatListeningDuration(totalMinutes: Long): String {
        if (totalMinutes <= 0L) return "0m"
        val hrs = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hrs >= 24L -> {
                val days = hrs / 24L
                val remHrs = hrs % 24L
                if (remHrs > 0L) "${days}d ${remHrs}h" else "${days}d"
            }
            hrs > 0L && mins > 0L -> "${hrs}h ${mins}m"
            hrs > 0L -> "${hrs}h"
            else -> "${mins}m"
        }
    }

    fun buildShareableWrappedText(
        periodLabel: String,
        totalMinutes: Long,
        totalPlays: Int,
        topArtist: String?,
        topTracks: List<Pair<String, Int>>
    ): String {
        val sb = StringBuilder()
        sb.appendLine("My Auvelis Wrapped ($periodLabel)")
        sb.appendLine("Total Listened: ${formatListeningDuration(totalMinutes)} ($totalMinutes mins)")
        sb.appendLine("Total Heard Count: $totalPlays plays")
        if (!topArtist.isNullOrBlank()) {
            sb.appendLine("Most-Heard Artist: $topArtist")
        }
        if (topTracks.isNotEmpty()) {
            val topLimit = minOf(topTracks.size, 5)
            sb.appendLine()
            sb.appendLine("Top $topLimit Most-Heard Songs:")
            for (idx in 0 until topLimit) {
                val (label, plays) = topTracks[idx]
                val playWord = if (plays == 1) "play" else "plays"
                sb.appendLine("${idx + 1}. $label ($plays $playWord)")
            }
        }
        return sb.toString().trim()
    }

    fun pinAlbumVisuals(
        context: Context,
        albumTitle: String,
        visualizerPresetIndex: Int,
        themePaletteId: String
    ) {
        val key = albumTitle.trim().lowercase(Locale.ROOT)
        if (key.isBlank()) return
        val pin = AlbumVisualPin(
            albumKey = key,
            visualizerPresetIndex = visualizerPresetIndex,
            themePaletteId = themePaletteId
        )
        albumPinMemoryCache[key] = pin
        val prefs = context.getSharedPreferences(PREFS_ALBUM_PIN, Context.MODE_PRIVATE)
        val payload = JSONObject().apply {
            put("albumKey", key)
            put("visualizerPresetIndex", visualizerPresetIndex)
            put("themePaletteId", themePaletteId)
        }
        prefs.edit().putString("pin_$key", payload.toString()).apply()
    }

    fun getPinForAlbum(context: Context, albumTitle: String): AlbumVisualPin? {
        val key = albumTitle.trim().lowercase(Locale.ROOT)
        if (key.isBlank()) return null
        albumPinMemoryCache[key]?.let { return it }
        val prefs = context.getSharedPreferences(PREFS_ALBUM_PIN, Context.MODE_PRIVATE)
        val raw = prefs.getString("pin_$key", null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            AlbumVisualPin(
                albumKey = obj.optString("albumKey", key),
                visualizerPresetIndex = obj.optInt("visualizerPresetIndex", 0),
                themePaletteId = obj.optString("themePaletteId", "DEFAULT")
            ).also { albumPinMemoryCache[key] = it }
        }.getOrNull()
    }

    /**
     * Groups local & NAS library tracks into a browsable directory folder hierarchy.
     */
    fun buildFolderHierarchy(tracks: List<DownloadedTrack>): List<MusicDirectoryFolder> {
        if (tracks.isEmpty()) return emptyList()

        val grouped = tracks.groupBy { track ->
            extractParentFolderPath(track)
        }

        return grouped.map { (folderPath, folderTracks) ->
            val folderName = folderPath.substringAfterLast('/').ifBlank { "Internal Music" }
            var totalMb = 0.0
            var losslessCount = 0
            for (t in folderTracks) {
                totalMb += t.fileSizeMb.toDouble().coerceAtLeast(3.5)
                if (isLosslessTrack(t)) losslessCount++
            }
            val losslessRatio = losslessCount.toDouble() / folderTracks.size.coerceAtLeast(1)
            val sampleExt = folderTracks.firstOrNull()?.format?.uppercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
                ?: if (losslessRatio >= 0.5) "FLAC" else "AUDIO"

            MusicDirectoryFolder(
                folderPath = folderPath,
                folderName = folderName,
                tracks = folderTracks.sortedWith(FOLDER_TRACK_COMPARATOR),
                totalSizeMb = totalMb,
                primaryFormatBadge = if (losslessRatio >= 0.5) "HI-RES • $sampleExt" else sampleExt
            )
        }.sortedWith(FOLDER_ORDER_COMPARATOR)
    }

    private fun extractParentFolderPath(track: DownloadedTrack): String {
        val rawPath = track.localFilePath.trim()
        val decoded = if (rawPath.indexOf('%') >= 0) {
            runCatching { Uri.decode(rawPath) }.getOrDefault(rawPath)
        } else rawPath
        val qIdx = decoded.indexOf('?')
        val withoutQuery = if (qIdx >= 0) decoded.substring(0, qIdx) else decoded
        val cleaned = if (withoutQuery.indexOf('\\') >= 0) withoutQuery.replace('\\', '/') else withoutQuery

        if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
            return "/Cloud & NAS/${track.album.ifBlank { "Streamed Media" }}"
        }

        val lastSlash = cleaned.lastIndexOf('/')
        if (lastSlash > 0) {
            val parent = cleaned.substring(0, lastSlash)
            if (parent.contains("content://media")) {
                val safeArtist = track.artist.ifBlank { "Unknown Artist" }.take(32)
                val safeAlbum = track.album.ifBlank { "Singles" }.take(36)
                return "/Storage/Music/$safeArtist/$safeAlbum"
            }
            return parent.trimEnd('/').ifBlank { "/Storage/Music" }
        }
        return "/Storage/Music/${track.album.ifBlank { "Root" }}"
    }
}
