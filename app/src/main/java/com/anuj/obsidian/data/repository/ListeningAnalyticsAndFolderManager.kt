package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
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
    // Last known-good raw log, kept so a corrupt primary can be recovered instead of wiped.
    private const val KEY_EVENTS_BACKUP = "play_events_v1_backup"
    // Older store names, read once and folded into KEY_EVENTS_JSON on the next write.
    private val LEGACY_EVENT_KEYS = listOf("play_events", "play_events_v0", "rewind_play_events")
    private const val KEY_LIFETIME_PLAYS = "lifetime_play_count_v1"
    private const val KEY_LIFETIME_DURATION_MS = "lifetime_duration_ms_v1"
    private const val KEY_LIFETIME_LOSSLESS_PLAYS = "lifetime_lossless_plays_v1"
    private const val TAG = "ListeningAnalytics"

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
    @Volatile private var cachedRewindRevision: Long = -1L
    @Volatile private var cachedRewindDayKey: Int = -1
    private val eventsCacheLock = Any()
    private var cachedEventsRawRef: String? = null
    private var cachedEventsList: ArrayList<PlayEventRecord>? = null
    @Volatile private var eventsRevision: Long = 0L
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
            eventsRevision++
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
        cachedRewindRevision = -1L
    }

    /**
     * Raw event log to read, preferring the primary store, then a clean backup when the
     * primary is corrupt, then an older store key (migrated on the next write).
     * Never writes, so it is safe to call from read-only paths.
     */
    private fun resolveReadableRaw(
        prefs: android.content.SharedPreferences,
        storedRaw: String?
    ): String {
        if (storedRaw == null) {
            for (legacyKey in LEGACY_EVENT_KEYS) {
                val legacy = prefs.getString(legacyKey, null)
                if (!legacy.isNullOrBlank() && legacy.trim() != "[]") return legacy
            }
            return "[]"
        }
        if (storedRaw.isBlank() || storedRaw.trim() == "[]") return storedRaw
        val primaryParsed = ListeningEventStore.parse(storedRaw)
        val backup = prefs.getString(KEY_EVENTS_BACKUP, null)
        if (!backup.isNullOrBlank()) {
            val backupParsed = ListeningEventStore.parse(backup)
            if (backupParsed.size > primaryParsed.size) return backup
        }
        return storedRaw
    }

    private fun loadAllEventsCached(prefs: android.content.SharedPreferences): ArrayList<PlayEventRecord> {
        val storedRaw = prefs.getString(KEY_EVENTS_JSON, null)
        synchronized(eventsCacheLock) {
            val cached = cachedEventsList
            if (cached != null && cachedEventsRawRef == storedRaw) {
                return cached
            }
            val raw = resolveReadableRaw(prefs, storedRaw)
            if (cached != null && cachedEventsRawRef == raw) {
                return cached
            }
            val parsed = ArrayList(ListeningEventStore.parse(raw))
            cachedEventsRawRef = raw
            cachedEventsList = parsed
            eventsRevision++
            return parsed
        }
    }

    /**
     * Appends one play event and bumps the lifetime totals in the same atomic commit.
     * Returns true only when the write was persisted.
     *
     * The whole read-append-write section is under [eventsCacheLock], and the cache is
     * updated only after a successful [android.content.SharedPreferences.Editor.commit],
     * so concurrent appends cannot lose each other and a failed write is never shown as
     * a play in the UI.
     */
    fun recordTrackPlay(
        context: Context,
        track: DownloadedTrack,
        timestampMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (track.title.isBlank()) return false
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

        synchronized(eventsCacheLock) {
            val storedRaw = prefs.getString(KEY_EVENTS_JSON, null)
            val cached = cachedEventsList
            val raw: String
            val currentList: List<PlayEventRecord>
            if (cached != null && cachedEventsRawRef == storedRaw) {
                raw = storedRaw ?: "[]"
                currentList = cached
            } else {
                raw = resolveReadableRaw(prefs, storedRaw)
                currentList = ListeningEventStore.parse(raw)
            }
            val updatedList = ListeningEventStore.append(currentList, newRecord)
            val json = ListeningEventStore.serialize(updatedList)

            val editor = prefs.edit()
                .putString(KEY_EVENTS_JSON, json)
                .putInt(KEY_LIFETIME_PLAYS, prefs.getInt(KEY_LIFETIME_PLAYS, 0) + 1)
                .putLong(KEY_LIFETIME_DURATION_MS, prefs.getLong(KEY_LIFETIME_DURATION_MS, 0L) + durationMs)
                .putInt(
                    KEY_LIFETIME_LOSSLESS_PLAYS,
                    prefs.getInt(KEY_LIFETIME_LOSSLESS_PLAYS, 0) + if (lossless) 1 else 0
                )
            // NOTE: the recovery backup is intentionally NOT rewritten per event — it
            // doubled every commit (~1MB at the 3,000-event cap). The last backup written
            // by older builds remains as a parseable fallback (see resolveReadableRaw).
            if (!editor.commit()) {
                Log.e(TAG, "Failed to persist play event for '${track.title}'")
                return false
            }
            cachedEventsList = ArrayList(updatedList)
            cachedEventsRawRef = json
            eventsRevision++
            invalidateReportCache()
            return true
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

    fun buildRewindReport(
        context: Context,
        libraryTracks: List<DownloadedTrack>,
        sinceTimestampMs: Long = 0L
    ): RewindAnalyticsReport {
        val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
        val allEvents = loadAllEventsCached(prefs)
        val revision = eventsRevision
        val todayKey = currentLocalDayKey()
        val existing = cachedRewindReport
        if (existing != null &&
            cachedRewindLibrarySize == libraryTracks.size &&
            cachedRewindSinceMs == sinceTimestampMs &&
            cachedRewindRevision == revision &&
            cachedRewindDayKey == todayKey
        ) {
            return existing
        }
        val habit = buildListeningHabitSnapshot(allEvents)
        val aggregates = aggregateListeningEvents(allEvents, sinceTimestampMs)

        val isAllTime = sinceTimestampMs <= 0L
        val lifetimePlays = if (isAllTime) prefs.getInt(KEY_LIFETIME_PLAYS, 0) else 0
        val lifetimeDurationMs = if (isAllTime) prefs.getLong(KEY_LIFETIME_DURATION_MS, 0L) else 0L
        val lifetimeLossless = if (isAllTime) prefs.getInt(KEY_LIFETIME_LOSSLESS_PLAYS, 0) else 0

        val totalCount = maxOf(aggregates.matchingEventCount, lifetimePlays)
        val totalDurationMs = maxOf(aggregates.eventDurationMs, lifetimeDurationMs)
        val losslessCount = maxOf(aggregates.eventLosslessCount, lifetimeLossless)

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
            cachedRewindRevision = revision
            cachedRewindDayKey = todayKey
            cachedRewindReport = emptyReport
            return emptyReport
        }

        val totalMinutes = (totalDurationMs / 60_000L).coerceAtLeast(1L)
        val losslessPercent = ((losslessCount * 100.0) / totalCount.coerceAtLeast(1)).toInt().coerceIn(0, 100)

        val peakHour = aggregates.hourly.indices.maxByOrNull { aggregates.hourly[it] } ?: 21
        val peakHourLabel = if (aggregates.matchingEventCount > 0) {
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

        val built = RewindAnalyticsReport(
            totalListeningMinutes = totalMinutes,
            totalPlaysRecorded = totalCount,
            losslessPurityPercent = losslessPercent,
            personaTitle = personaTitle,
            personaSubtitle = personaSubtitle,
            hourlyDistribution = aggregates.hourly,
            topArtists = aggregates.topArtists,
            topAlbums = aggregates.topAlbums,
            topGenres = aggregates.topGenres,
            peakHourLabel = peakHourLabel,
            topTracks = aggregates.topTracks,
            uniqueTracksCount = aggregates.uniqueTracksCount,
            uniqueArtistsCount = aggregates.uniqueArtistsCount,
            currentStreakDays = habit.currentStreakDays,
            listeningDaysLast30 = habit.listeningDaysLast30,
            playsLast30Days = habit.playsLast30Days,
            minutesLast30Days = habit.minutesLast30Days,
            dailyPlaysLast14 = habit.dailyPlaysLast14,
            hasListeningData = true
        )
        cachedRewindLibrarySize = libraryTracks.size
        cachedRewindSinceMs = sinceTimestampMs
        cachedRewindRevision = revision
        cachedRewindDayKey = todayKey
        cachedRewindReport = built
        return built
    }

    private fun currentLocalDayKey(): Int {
        val cal = CALENDAR_THREAD_LOCAL.get() ?: Calendar.getInstance()
        cal.timeInMillis = System.currentTimeMillis()
        return dayKey(cal)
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
