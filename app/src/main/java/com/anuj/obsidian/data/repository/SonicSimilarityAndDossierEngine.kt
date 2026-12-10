package com.anuj.obsidian.data.repository

import android.content.Context
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.dj.HarmonicAutomixEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class SonicRadioCandidate(
    val track: DownloadedTrack,
    val similarityPercent: Int,
    val matchReasonBadge: String
)

data class ArtistAlbumDossier(
    val artistName: String,
    val albumName: String,
    val biographySummary: String,
    val discographyYears: List<Pair<String, String>>,
    val totalLibraryTracks: Int,
    val losslessCount: Int,
    val averageBpm: Int,
    val dominantKey: String,
    val averageLufs: Float,
    val topGenres: List<String>
)

/**
 * 1. Offline Acoustic & Metadata Sonic Similarity Graph ("Track Radio" / "Sound-Alike Mix"):
 *    Weights Camelot harmonic key compatibility (35%), BPM tempo proximity (25%),
 *    EBU R128 loudness energy (15%), Genre/Artist affinity (15%), and Era proximity (10%).
 * 2. Artist & Album Deep-Dive Dossier:
 *    Synthesizes local discography timeline, acoustic signature, and resolution breakdown,
 *    enriched on demand via Wikipedia REST API with offline JSON disk caching.
 */
object SonicSimilarityAndDossierEngine {

    private val bioMemoryCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val diskCacheLock = Any()
    @Volatile
    private var diskBioCacheLoaded = false

    private val httpClient by lazy {
        com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private class ScoredRadioEntry(
        val track: DownloadedTrack,
        val camelotCode: com.anuj.obsidian.audio.dj.CamelotCode,
        val safeBpmInt: Int,
        val pct: Int,
        val index: Int
    )

    fun generateSonicSimilarRadio(
        seedTrack: DownloadedTrack,
        library: List<DownloadedTrack>,
        maxTracks: Int = 25
    ): List<SonicRadioCandidate> {
        if (library.isEmpty()) return emptyList()
        val k = maxTracks.coerceAtLeast(1)
        val seedCamelot = HarmonicAutomixEngine.resolveCamelotCode(seedTrack)
        val seedBpm = HarmonicAutomixEngine.resolveEffectiveBpm(seedTrack)
        val seedLufs = seedTrack.loudnessLufs ?: -14f
        val seedYear = extractYear(seedTrack.releaseDate)

        // Min-heap keeping lowest percentage / highest original index at the root for O(N log K) bounded eviction
        val topHeap = PriorityQueue<ScoredRadioEntry>(k + 1) { a, b ->
            val cmp = a.pct.compareTo(b.pct)
            if (cmp != 0) cmp else b.index.compareTo(a.index)
        }

        for (idx in library.indices) {
            val cand = library[idx]
            if (cand.id == seedTrack.id) continue

            val candCamelot = HarmonicAutomixEngine.resolveCamelotCode(cand)
            val candBpm = HarmonicAutomixEngine.resolveEffectiveBpm(cand)
            val candLufs = cand.loudnessLufs ?: -14f
            val candYear = extractYear(cand.releaseDate)

            val harmonicScore = HarmonicAutomixEngine.computeHarmonicCompatibility(seedCamelot, candCamelot)
            val tempoScore = HarmonicAutomixEngine.computeTempoCompatibility(seedBpm, candBpm)
            val energyScore = (1f - (abs(seedLufs - candLufs) / 14f)).coerceIn(0.2f, 1f)

            var genreArtistScore = 0.35f
            if (cand.genre.isNotBlank() && cand.genre.equals(seedTrack.genre, ignoreCase = true)) {
                genreArtistScore += 0.35f
            }
            if (cand.artist.equals(seedTrack.artist, ignoreCase = true)) {
                genreArtistScore += 0.30f
            }

            val yearDiff = abs(seedYear - candYear)
            val eraScore = (1f - (yearDiff / 30f)).coerceIn(0.3f, 1f)

            val totalScore = (
                harmonicScore * 0.35f +
                    tempoScore * 0.25f +
                    energyScore * 0.15f +
                    genreArtistScore.coerceAtMost(1f) * 0.15f +
                    eraScore * 0.10f
                ).coerceIn(0.1f, 0.99f)

            val safeScore = if (totalScore.isFinite()) totalScore else 0.5f
            val safeBpm = if (candBpm.isFinite() && candBpm > 0f) candBpm else 120f
            val pct = (safeScore * 100f).roundToInt().coerceIn(45, 99)

            if (topHeap.size < k) {
                topHeap.add(ScoredRadioEntry(cand, candCamelot, safeBpm.roundToInt(), pct, idx))
            } else {
                val worst = topHeap.peek()
                if (worst != null && pct > worst.pct) {
                    topHeap.poll()
                    topHeap.add(ScoredRadioEntry(cand, candCamelot, safeBpm.roundToInt(), pct, idx))
                }
            }
        }

        if (topHeap.isEmpty()) return emptyList()
        val winners = ArrayList<ScoredRadioEntry>(topHeap.size).apply {
            addAll(topHeap)
            sortWith { a, b ->
                val cmp = b.pct.compareTo(a.pct)
                if (cmp != 0) cmp else a.index.compareTo(b.index)
            }
        }
        return winners.map { winner ->
            SonicRadioCandidate(
                track = winner.track,
                similarityPercent = winner.pct,
                matchReasonBadge = "${winner.pct}% Match • ${winner.camelotCode} • ${winner.safeBpmInt} BPM"
            )
        }
    }

    suspend fun buildOrFetchDossier(
        context: Context,
        seedTrack: DownloadedTrack,
        library: List<DownloadedTrack>
    ): ArtistAlbumDossier = withContext(Dispatchers.IO) {
        val artist = seedTrack.artist.trim().ifBlank { "Unknown Artist" }
        val album = seedTrack.album.trim().ifBlank { "Single / Studio Session" }

        val artistTracks = library.filter { it.artist.equals(artist, ignoreCase = true) }
            .ifEmpty { listOf(seedTrack) }

        val albumYearMap = LinkedHashMap<String, String>()
        val keyCounts = HashMap<String, Int>()
        val genreCounts = HashMap<String, Int>()
        var losslessCount = 0
        var bpmSum = 0.0
        var lufsSum = 0.0

        for (t in artistTracks) {
            val albKey = t.album.ifBlank { t.title }
            val existingYear = albumYearMap[albKey]
            val parsedYr = extractFourDigitYearString(t.releaseDate)
            if (existingYear == null) {
                albumYearMap[albKey] = parsedYr ?: "Studio"
            } else if (existingYear == "Studio" && parsedYr != null) {
                albumYearMap[albKey] = parsedYr
            }

            if (t.format.equals("FLAC", ignoreCase = true) ||
                t.format.equals("WAV", ignoreCase = true) ||
                t.format.equals("ALAC", ignoreCase = true) ||
                t.bitrateKbps >= 700
            ) {
                losslessCount++
            }

            bpmSum += HarmonicAutomixEngine.resolveEffectiveBpm(t).toDouble()
            lufsSum += (t.loudnessLufs ?: -14.0f).toDouble()

            val camelotStr = HarmonicAutomixEngine.resolveCamelotCode(t).toString()
            keyCounts[camelotStr] = (keyCounts[camelotStr] ?: 0) + 1

            val trimmedGenre = t.genre.trim()
            if (trimmedGenre.isNotEmpty()) {
                genreCounts[trimmedGenre] = (genreCounts[trimmedGenre] ?: 0) + 1
            }
        }

        val discography = albumYearMap.entries
            .map { (alb, yr) -> yr to alb }
            .sortedBy { it.first }
            .take(12)

        val avgBpm = (bpmSum / artistTracks.size).toInt().coerceIn(60, 200)
        val dominantKey = keyCounts.maxByOrNull { it.value }?.key
            ?: HarmonicAutomixEngine.resolveCamelotCode(seedTrack).toString()
        val avgLufs = (lufsSum / artistTracks.size).toFloat()
        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(3)
            .map { it.key }
            .ifEmpty { listOf("Lossless Studio") }

        val cachedBio = readCachedBio(context, artist)
        val bio = if (!cachedBio.isNullOrBlank()) {
            cachedBio
        } else {
            val fetched = fetchWikipediaArtistBio(artist)
            if (!fetched.isNullOrBlank()) {
                saveCachedBio(context, artist, fetched)
                fetched
            } else {
                buildLocalAcousticDossierSummary(
                    artist = artist,
                    album = album,
                    trackCount = artistTracks.size,
                    losslessCount = losslessCount,
                    avgBpm = avgBpm,
                    dominantKey = dominantKey,
                    avgLufs = avgLufs,
                    genres = topGenres
                )
            }
        }

        ArtistAlbumDossier(
            artistName = artist,
            albumName = album,
            biographySummary = bio,
            discographyYears = discography,
            totalLibraryTracks = artistTracks.size,
            losslessCount = losslessCount,
            averageBpm = avgBpm,
            dominantKey = dominantKey,
            averageLufs = avgLufs,
            topGenres = topGenres
        )
    }

    private fun extractFourDigitYearString(rawDate: String): String? {
        if (rawDate.length < 4) return null
        var runLen = 0
        for (i in 0 until rawDate.length) {
            if (rawDate[i] in '0'..'9') {
                runLen++
                if (runLen == 4) {
                    return rawDate.substring(i - 3, i + 1)
                }
            } else {
                runLen = 0
            }
        }
        return null
    }

    private fun fetchWikipediaArtistBio(artist: String): String? {
        if (artist.equals("Unknown Artist", ignoreCase = true)) return null
        return runCatching {
            val primaryArtist = artist.substringBefore(",").substringBefore("&").substringBefore(" feat").trim()
            val encoded = URLEncoder.encode(primaryArtist.replace(' ', '_'), "UTF-8")
            val req = Request.Builder()
                .url("https://en.wikipedia.org/api/rest_v1/page/summary/$encoded")
                .header("User-Agent", "AuvelisAudio/2.6.1 (Android)")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val json = JSONObject(raw)
                val extract = json.optString("extract", "").trim()
                if (extract.length >= 40) extract else null
            }
        }.getOrNull()
    }

    private fun ensureDiskCacheLoaded(context: Context) {
        if (diskBioCacheLoaded) return
        synchronized(diskCacheLock) {
            if (diskBioCacheLoaded) return
            runCatching {
                val file = File(context.filesDir, "obsidian_artist_dossiers.json")
                if (file.exists()) {
                    val json = JSONObject(file.readText(Charsets.UTF_8))
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = json.optString(key, "")
                        if (value.isNotBlank()) {
                            bioMemoryCache.putIfAbsent(key, value)
                        }
                    }
                }
            }
            diskBioCacheLoaded = true
        }
    }

    private fun readCachedBio(context: Context, artist: String): String? {
        val normKey = artist.lowercase(Locale.US)
        bioMemoryCache[normKey]?.let { return it }
        ensureDiskCacheLoaded(context)
        return bioMemoryCache[normKey]
    }

    private fun saveCachedBio(context: Context, artist: String, bio: String) {
        val normKey = artist.lowercase(Locale.US)
        ensureDiskCacheLoaded(context)
        bioMemoryCache[normKey] = bio
        runCatching {
            synchronized(diskCacheLock) {
                val file = File(context.filesDir, "obsidian_artist_dossiers.json")
                val json = JSONObject()
                for ((k, v) in bioMemoryCache) {
                    json.put(k, v)
                }
                file.writeText(json.toString(), Charsets.UTF_8)
            }
        }.onFailure {
            ObsidianCrashLogger.logException(it, "SonicSimilarityAndDossierEngine.saveCachedBio")
        }
    }

    private fun buildLocalAcousticDossierSummary(
        artist: String,
        album: String,
        trackCount: Int,
        losslessCount: Int,
        avgBpm: Int,
        dominantKey: String,
        avgLufs: Float,
        genres: List<String>
    ): String {
        val lufsDesc = when {
            avgLufs > -10.5f -> "modern high-density mastering"
            avgLufs > -15.0f -> "balanced studio dynamic range"
            else -> "wide audiophile dynamic headroom"
        }
        return "$artist is represented in your Auvelis library with $trackCount track(s) ($losslessCount lossless master(s)), " +
            "anchored by \"$album\" across ${genres.joinToString(", ")}. " +
            "Acoustic profiling shows an average tempo of $avgBpm BPM, a harmonic center around Camelot $dominantKey, " +
            "and an integrated loudness signature of ${com.anuj.obsidian.util.formatFixed(avgLufs, 1)} LUFS ($lufsDesc)."
    }

    private fun extractYear(rawDate: String): Int {
        if (rawDate.length < 4) return 2022
        var runLen = 0
        var acc = 0
        for (i in 0 until rawDate.length) {
            val c = rawDate[i]
            if (c in '0'..'9') {
                acc = acc * 10 + (c - '0')
                runLen++
                if (runLen == 4) {
                    if (acc in 1900..2100) return acc
                    acc %= 1000
                    runLen = 3
                }
            } else {
                runLen = 0
                acc = 0
            }
        }
        return 2022
    }
}
