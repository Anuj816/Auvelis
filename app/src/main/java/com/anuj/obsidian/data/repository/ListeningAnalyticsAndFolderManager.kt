package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import com.anuj.obsidian.data.model.DownloadedTrack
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
    val hasListeningData: Boolean = totalPlaysRecorded > 0
)

data class AlbumVisualPin(
    val albumKey: String,
    val visualizerPresetIndex: Int,
    val themePaletteId: String
)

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

    private val FOLDER_TRACK_COMPARATOR = compareBy<DownloadedTrack>(
        { it.discNumber },
        { it.trackNumber },
        { it.title }
    )
    private val FOLDER_ORDER_COMPARATOR = compareByDescending<MusicDirectoryFolder> { it.tracks.size }
        .thenBy { it.folderName }
    private const val PREFS_ALBUM_PIN = "obsidian_album_visual_pins"

    @Volatile private var cachedRewindReport: RewindAnalyticsReport? = null
    @Volatile private var cachedRewindSinceMs: Long = -1L
    @Volatile private var cachedRewindLibrarySize: Int = -1
    private val albumPinMemoryCache = java.util.concurrent.ConcurrentHashMap<String, AlbumVisualPin>()

    internal fun isLosslessTrack(track: DownloadedTrack): Boolean {
        val fmt = track.format.uppercase(Locale.ROOT)
        return fmt.contains("FLAC") ||
            fmt.contains("WAV") ||
            fmt.contains("ALAC") ||
            fmt.contains("AIFF") ||
            fmt.contains("DSD") ||
            track.bitrateKbps >= 700
    }

    fun clearCache() {
        cachedRewindReport = null
        cachedRewindSinceMs = -1L
        cachedRewindLibrarySize = -1
    }

    fun recordTrackPlay(
        context: Context,
        track: DownloadedTrack,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (track.title.isBlank()) return
        clearCache()
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
            val existingRaw = prefs.getString(KEY_EVENTS_JSON, "[]") ?: "[]"
            val arr = runCatching { JSONArray(existingRaw) }.getOrDefault(JSONArray())
            val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val durationMs = if (track.durationSeconds > 0) {
                track.durationSeconds.toLong() * 1000L
            } else {
                180_000L
            }
            val lossless = isLosslessTrack(track)

            val event = JSONObject().apply {
                put("trackId", track.id)
                put("title", track.title.trim())
                put("artist", track.artist.trim().ifBlank { "Unknown Artist" })
                put("album", track.album.trim().ifBlank { "Single" })
                put("genre", track.genre.trim())
                put("durationMs", durationMs)
                put("isLossless", lossless)
                put("hour", hour)
                put("timestamp", timestampMs)
            }
            arr.put(event)

            val trimmed = if (arr.length() > MAX_STORED_EVENTS) {
                val out = JSONArray()
                for (i in (arr.length() - MAX_STORED_EVENTS) until arr.length()) {
                    arr.optJSONObject(i)?.let { out.put(it) }
                }
                out
            } else {
                arr
            }

            val prevLifetimePlays = prefs.getInt(KEY_LIFETIME_PLAYS, 0)
            val prevLifetimeDuration = prefs.getLong(KEY_LIFETIME_DURATION_MS, 0L)
            val prevLifetimeLossless = prefs.getInt(KEY_LIFETIME_LOSSLESS_PLAYS, 0)

            prefs.edit()
                .putString(KEY_EVENTS_JSON, trimmed.toString())
                .putInt(KEY_LIFETIME_PLAYS, prevLifetimePlays + 1)
                .putLong(KEY_LIFETIME_DURATION_MS, prevLifetimeDuration + durationMs)
                .putInt(KEY_LIFETIME_LOSSLESS_PLAYS, prevLifetimeLossless + if (lossless) 1 else 0)
                .apply()
        }
    }

    fun getPlayEvents(context: Context, sinceTimestampMs: Long = 0L): List<PlayEventRecord> {
        val prefs = context.getSharedPreferences(PREFS_REWIND, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_EVENTS_JSON, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val records = ArrayList<PlayEventRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val ts = obj.optLong("timestamp", 0L)
            if (sinceTimestampMs > 0L && ts < sinceTimestampMs) continue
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
                    timestamp = ts
                )
            )
        }
        return records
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
        val events = getPlayEvents(context, sinceTimestampMs)

        val hourly = IntArray(24)
        val artistCounts = mutableMapOf<String, Int>()
        val albumCounts = mutableMapOf<String, Int>()
        val genreCounts = mutableMapOf<String, Int>()
        data class TrackAccumulator(
            var trackId: Long,
            val title: String,
            val artist: String,
            val album: String,
            var plays: Int = 0,
            var durationMs: Long = 0L
        )
        val trackAccMap = mutableMapOf<String, TrackAccumulator>()

        var eventDurationMs = 0L
        var eventLosslessCount = 0

        for (ev in events) {
            eventDurationMs += ev.durationMs
            if (ev.isLossless) eventLosslessCount++
            hourly[ev.hour]++

            artistCounts[ev.artist] = (artistCounts[ev.artist] ?: 0) + 1
            if (ev.album.isNotBlank() && !ev.album.equals("Single", ignoreCase = true) && !ev.album.equals("Unknown Album", ignoreCase = true)) {
                albumCounts[ev.album] = (albumCounts[ev.album] ?: 0) + 1
            }
            if (ev.genre.isNotBlank() &&
                !ev.genre.equals("Unknown", ignoreCase = true) &&
                !ev.genre.equals("Lossless Studio", ignoreCase = true) &&
                !ev.genre.equals("Lossless Master", ignoreCase = true)
            ) {
                genreCounts[ev.genre] = (genreCounts[ev.genre] ?: 0) + 1
            }

            val songKey = "${ev.title.lowercase(Locale.ROOT)}::${ev.artist.lowercase(Locale.ROOT)}"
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

        val totalCount = maxOf(events.size, lifetimePlays)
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
        val peakHourLabel = if (events.isNotEmpty()) {
            String.format(Locale.US, "%02d:00 – %02d:00", peakHour, (peakHour + 1) % 24)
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
            topArtists = artistCounts.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
            topAlbums = albumCounts.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
            topGenres = genreCounts.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
            peakHourLabel = peakHourLabel,
            topTracks = topTracks,
            uniqueTracksCount = trackAccMap.size,
            uniqueArtistsCount = artistCounts.size,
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
            sb.appendLine()
            sb.appendLine("Top ${topTracks.take(5).size} Most-Heard Songs:")
            topTracks.take(5).forEachIndexed { idx, (label, plays) ->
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
            val totalMb = folderTracks.sumOf { it.fileSizeMb.toDouble().coerceAtLeast(3.5) }
            val losslessRatio = folderTracks.count { isLosslessTrack(it) }.toDouble() / folderTracks.size.coerceAtLeast(1)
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
        val decoded = runCatching { Uri.decode(rawPath) }.getOrDefault(rawPath)
        val cleaned = decoded
            .substringBefore('?')
            .replace('\\', '/')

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
            return File(parent).path.ifBlank { "/Storage/Music" }
        }
        return "/Storage/Music/${track.album.ifBlank { "Root" }}"
    }
}
