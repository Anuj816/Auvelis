package com.anuj.obsidian.data.repository

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.exp

data class TasteProfile(
    val artistWeights: Map<String, Float> = emptyMap(),
    val genreWeights: Map<String, Float> = emptyMap(),
    val albumWeights: Map<String, Float> = emptyMap(),
    val playedKeys: Map<String, PlayedSongHistory> = emptyMap(),
    val topSeedArtists: List<String> = emptyList(),
    val topSeedGenres: List<String> = emptyList(),
    val topSeedTrack: PlayedSongHistory? = null,
    val preferredDurationSec: Int = 0,
    val recommendationSubtitle: String = "Play songs to personalize your recommendations"
)

data class RecommendationResult(
    val tracks: List<DownloadedTrack> = emptyList(),
    val subtitle: String = "Play songs to personalize your recommendations",
    val seedArtists: List<String> = emptyList(),
    val seedGenres: List<String> = emptyList()
)

/**
 * Pure, low-overhead Spotify-style recommendation scorer.
 * Builds a recency-decayed taste profile from durably stored PlayedSongHistory
 * and ranks both local library tracks and fetched online discovery tracks using:
 *  - Artist (primary + featured collaboration) affinity
 *  - Genre & album affinity
 *  - Active "Now Playing" radio coherence (similar artist/genre/album/duration)
 *  - Skip-ratio & completion-rate feedback (separates beloved favorites with an occasional skip from chronic skips)
 *  - Recent repeat suppression & discovery interleaving
 */
object RecommendationEngine {

    private const val ONE_DAY_MS = 24f * 60f * 60f * 1000f
    private const val RECENT_REPEAT_COOLDOWN_MS = 2L * 60L * 60L * 1000L // 2 hours
    private const val AUTOPLAY_HARD_COOLDOWN_MS = 45L * 60L * 1000L // 45 mins before re-picking autoplay
    private const val SESSION_ROTATION_WINDOW_MS = 30L * 60L * 1000L // 30-min smooth tie-break rotation

    private val ARTIST_SPLIT_REGEX = Regex(
        "\\s*(?:,|&|\\bfeat\\.?\\b|\\bft\\.?\\b|;|/|×|\\bx\\b)\\s*",
        RegexOption.IGNORE_CASE
    )

    private val tasteProfileLock = Any()

    private class CachedTasteProfile(
        val historySize: Int,
        val structuralFingerprint: Long,
        val tzOffsetMs: Long,
        val circadianBucket: Int,
        val cachedNowMs: Long,
        val profile: TasteProfile
    )

    @Volatile
    private var cachedTasteProfile: CachedTasteProfile? = null

    fun trimMemoryCache() {
        synchronized(tasteProfileLock) {
            cachedTasteProfile = null
        }
    }

    private fun computeHistoryFingerprint(history: List<PlayedSongHistory>): Long {
        var h = history.size.toLong() * 31L
        for (i in 0 until history.size) {
            val e = history[i]
            h = h * 31L + e.songKey.hashCode().toLong()
            h = h * 31L + e.playCount.toLong()
            h = h * 31L + e.completedCount.toLong()
            h = h * 31L + e.skipCount.toLong()
            h = h * 31L + e.lastPlayedTimestamp
        }
        return h
    }

    fun buildTasteProfile(
        history: List<PlayedSongHistory>,
        nowMs: Long = System.currentTimeMillis()
    ): TasteProfile {
        if (history.isEmpty()) {
            return TasteProfile()
        }

        val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
        val currentCircadianBucket = circadianBucket(nowMs, tzOffsetMs)
        val fingerprint = computeHistoryFingerprint(history)

        synchronized(tasteProfileLock) {
            val cached = cachedTasteProfile
            if (cached != null &&
                cached.historySize == history.size &&
                cached.structuralFingerprint == fingerprint &&
                cached.tzOffsetMs == tzOffsetMs &&
                cached.circadianBucket == currentCircadianBucket &&
                abs(nowMs - cached.cachedNowMs) < 60_000L
            ) {
                return cached.profile
            }
        }

        val artistScores = HashMap<String, Float>(history.size * 2)
        val displayArtistNames = HashMap<String, String>(history.size * 2)
        val genreScores = HashMap<String, Float>(history.size)
        val displayGenreNames = HashMap<String, String>(history.size)
        val albumScores = HashMap<String, Float>(history.size)
        val playedMap = HashMap<String, PlayedSongHistory>(history.size)

        var weightedDurationSum = 0.0
        var durationWeightTotal = 0.0
        var bestSeedTrack: PlayedSongHistory? = null
        var bestSeedScore = Float.NEGATIVE_INFINITY

        for (entry in history) {
            val key = entry.songKey
            playedMap[key] = entry

            val ageDays = ((nowMs - entry.lastPlayedTimestamp).coerceAtLeast(0L) / ONE_DAY_MS)
            // Half-life ~14 days so recent listens carry strong signal while older favorites stay relevant
            val recencyDecay = exp((-0.05f * ageDays).toDouble()).toFloat().coerceIn(0.18f, 1.0f)
            val circadianBoost = if (circadianBucket(entry.lastPlayedTimestamp, tzOffsetMs) == currentCircadianBucket) 1.15f else 1.0f

            val playPlusOne = (entry.playCount + 1).toFloat()
            val completionRate = (entry.completedCount + 0.5f) / playPlusOne
            val skipRatio = entry.skipCount.toFloat() / playPlusOne
            val chronicSkipExtra = if (entry.skipCount > entry.completedCount + 1) {
                (entry.skipCount - entry.completedCount) * 0.65f
            } else {
                0f
            }
            val skipPenalty = skipRatio * 1.9f + chronicSkipExtra
            val engagement = (
                entry.playCount * 1.15f +
                    entry.completedCount * 2.35f +
                    completionRate * 1.25f -
                    skipPenalty
                ).coerceAtLeast(0.08f)

            val weight = engagement * recencyDecay * circadianBoost

            val seedDecay = exp((-0.06f * ageDays).toDouble()).toFloat().coerceIn(0.2f, 1.0f)
            val seedTrackScore = engagement * seedDecay
            if (seedTrackScore > bestSeedScore && entry.skipCount <= entry.completedCount + 2) {
                bestSeedScore = seedTrackScore
                bestSeedTrack = entry
            }

            if (entry.durationSeconds in 45..900 && engagement > 0.4f) {
                weightedDurationSum += entry.durationSeconds.toDouble() * weight.toDouble()
                durationWeightTotal += weight.toDouble()
            }

            val artists = splitArtists(entry.artist)
            for ((idx, artist) in artists.withIndex()) {
                val norm = normalizeText(artist)
                if (!isMeaningfulArtist(norm)) continue
                val roleMultiplier = if (idx == 0) 1.0f else 0.58f
                artistScores[norm] = (artistScores[norm] ?: 0f) + weight * roleMultiplier
                if (!displayArtistNames.containsKey(norm)) {
                    displayArtistNames[norm] = artist
                }
            }

            val normGenre = normalizeText(entry.genre)
            if (isMeaningfulGenre(normGenre)) {
                genreScores[normGenre] = (genreScores[normGenre] ?: 0f) + weight
                if (!displayGenreNames.containsKey(normGenre)) {
                    displayGenreNames[normGenre] = entry.genre.trim()
                }
            }

            val normAlbum = normalizeText(entry.album)
            if (isMeaningfulAlbum(normAlbum)) {
                albumScores[normAlbum] = (albumScores[normAlbum] ?: 0f) + weight
            }
        }

        val topArtists = artistScores.entries
            .sortedByDescending { it.value }
            .take(6)
            .mapNotNull { displayArtistNames[it.key] }

        val topGenres = genreScores.entries
            .sortedByDescending { it.value }
            .take(3)
            .mapNotNull { displayGenreNames[it.key] }

        val avgPrefDuration = if (durationWeightTotal > 0.0) {
            (weightedDurationSum / durationWeightTotal).toInt().coerceIn(60, 600)
        } else {
            0
        }

        val subtitle = when {
            topArtists.size >= 2 -> "Inspired by ${topArtists[0]}, ${topArtists[1]} & more"
            topArtists.size == 1 -> "Because you listen to ${topArtists[0]}"
            topGenres.isNotEmpty() -> "Mix featuring ${topGenres[0]}"
            else -> "Tailored from your listening history"
        }

        val built = TasteProfile(
            artistWeights = artistScores,
            genreWeights = genreScores,
            albumWeights = albumScores,
            playedKeys = playedMap,
            topSeedArtists = topArtists,
            topSeedGenres = topGenres,
            topSeedTrack = bestSeedTrack ?: history.firstOrNull(),
            preferredDurationSec = avgPrefDuration,
            recommendationSubtitle = subtitle
        )
        synchronized(tasteProfileLock) {
            cachedTasteProfile = CachedTasteProfile(
                historySize = history.size,
                structuralFingerprint = fingerprint,
                tzOffsetMs = tzOffsetMs,
                circadianBucket = currentCircadianBucket,
                cachedNowMs = nowMs,
                profile = built
            )
        }
        return built
    }

    fun generateRecommendations(
        history: List<PlayedSongHistory>,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack> = emptyList(),
        currentlyPlaying: DownloadedTrack? = null,
        excludeSongKeys: Set<String> = emptySet(),
        maxResults: Int = 20,
        nowMs: Long = System.currentTimeMillis()
    ): RecommendationResult {
        val profile = buildTasteProfile(history, nowMs)
        return generateRecommendationsWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = onlineCandidates,
            currentlyPlaying = currentlyPlaying,
            excludeSongKeys = excludeSongKeys,
            maxResults = maxResults,
            nowMs = nowMs
        )
    }

    private fun generateRecommendationsWithProfile(
        profile: TasteProfile,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack>,
        currentlyPlaying: DownloadedTrack?,
        excludeSongKeys: Set<String>,
        maxResults: Int,
        nowMs: Long,
        excludeOnlineTracks: Boolean = false
    ): RecommendationResult {
        val currentKey = currentlyPlaying?.let { PlayedSongHistory.buildSongKey(it.title, it.artist) }

        // Combine candidate pool: playable library tracks + online discovery candidates
        val deduplicatedCandidates = LinkedHashMap<String, DownloadedTrack>(libraryTracks.size + onlineCandidates.size)
        for (track in onlineCandidates) {
            if (track.title.isBlank()) continue
            if (excludeOnlineTracks && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) continue
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            if (key == currentKey || excludeSongKeys.contains(key)) continue
            deduplicatedCandidates.putIfAbsent(key, track)
        }
        for (track in libraryTracks) {
            if (track.title.isBlank()) continue
            if (excludeOnlineTracks && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) continue
            if (!track.hasPlayableSource() && track.localFilePath.isBlank()) continue
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            if (key == currentKey || excludeSongKeys.contains(key)) continue
            // Prefer playable local track if present
            val existing = deduplicatedCandidates[key]
            if (existing == null || track.id > 0L) {
                deduplicatedCandidates[key] = track
            }
        }

        if (deduplicatedCandidates.isEmpty()) {
            return RecommendationResult(
                tracks = emptyList(),
                subtitle = profile.recommendationSubtitle,
                seedArtists = profile.topSeedArtists,
                seedGenres = profile.topSeedGenres
            )
        }

        val maxArtistWeight = profile.artistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxGenreWeight = profile.genreWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxAlbumWeight = profile.albumWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f

        // Precompute "Now Playing" radio coherence signals once outside candidate loop
        val currentArtistNorms: Set<String> = currentlyPlaying?.let { cur ->
            splitArtists(cur.artist)
                .map { normalizeText(it) }
                .filter { isMeaningfulArtist(it) }
                .toHashSet()
        } ?: emptySet()
        val currentGenreNorm = currentlyPlaying?.let { normalizeText(it.genre) }?.takeIf { isMeaningfulGenre(it) }
        val currentAlbumNorm = currentlyPlaying?.let { normalizeText(it.album) }?.takeIf { isMeaningfulAlbum(it) }
        val targetDurationSec = currentlyPlaying?.durationSeconds?.takeIf { it >= 60 }
            ?: profile.preferredDurationSec.takeIf { it >= 60 }
            ?: 0
        val sessionBucket = nowMs / SESSION_ROTATION_WINDOW_MS
        val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
        val nowCircadianBucket = circadianBucket(nowMs, tzOffsetMs)

        val scored = ArrayList<Pair<DownloadedTrack, Float>>(deduplicatedCandidates.size)
        for ((key, candidate) in deduplicatedCandidates) {
            var score = 0f

            // 1. Artist affinity (primary + multi-artist collaboration bonus)
            val candArtists = splitArtists(candidate.artist)
            var bestArtistAffinity = 0f
            var matchingArtistCount = 0
            var sharesCurrentArtist = false
            for (artist in candArtists) {
                val normArtist = normalizeText(artist)
                if (!isMeaningfulArtist(normArtist)) continue
                val w = profile.artistWeights[normArtist] ?: 0f
                if (w > 0f) {
                    matchingArtistCount++
                    if (w > bestArtistAffinity) bestArtistAffinity = w
                }
                if (currentArtistNorms.contains(normArtist)) {
                    sharesCurrentArtist = true
                }
            }
            score += (bestArtistAffinity / maxArtistWeight) * 5.0f
            if (matchingArtistCount >= 2) {
                score += 0.85f
            }

            // 2. Genre affinity
            val candGenre = normalizeText(candidate.genre)
            val hasMeaningfulCandGenre = isMeaningfulGenre(candGenre)
            var hasGenreAffinity = false
            if (hasMeaningfulCandGenre) {
                val gw = profile.genreWeights[candGenre] ?: 0f
                if (gw > 0f) {
                    hasGenreAffinity = true
                    score += (gw / maxGenreWeight) * 2.25f
                }
            }

            // 3. Album affinity
            val candAlbum = normalizeText(candidate.album)
            if (isMeaningfulAlbum(candAlbum)) {
                val aw = profile.albumWeights[candAlbum] ?: 0f
                if (aw > 0f) {
                    score += (aw / maxAlbumWeight) * 1.35f
                }
            }

            // 4. Active Track-Radio Coherence (makes Queue/Autoplay flow naturally from Now Playing)
            if (currentlyPlaying != null) {
                if (sharesCurrentArtist) {
                    score += 1.9f
                }
                if (currentGenreNorm != null && candGenre == currentGenreNorm) {
                    score += 1.35f
                }
                if (currentAlbumNorm != null && candAlbum == currentAlbumNorm) {
                    score += 0.55f
                }
            }

            // 5. Duration coherence & skit/snippet guard
            if (candidate.durationSeconds in 1..44) {
                score -= 1.45f
            } else if (targetDurationSec > 0 && candidate.durationSeconds >= 45) {
                val delta = abs(candidate.durationSeconds - targetDurationSec)
                if (delta <= 65) {
                    score += 0.45f * (1f - delta / 65f)
                }
            }

            // 6. Discovery novelty vs completion & skip-ratio feedback
            val pastEntry = profile.playedKeys[key]
            if (pastEntry == null) {
                val matchesTaste = bestArtistAffinity > 0f || hasGenreAffinity || sharesCurrentArtist
                score += if (matchesTaste) 2.65f else 0.9f
            } else {
                val playPlusOne = (pastEntry.playCount + 1).toFloat()
                val completionRatio = (pastEntry.completedCount + 0.5f) / playPlusOne
                val skipRatio = pastEntry.skipCount.toFloat() / playPlusOne
                val chronicPenalty = (pastEntry.skipCount - pastEntry.completedCount).coerceAtLeast(0) * 0.7f
                val totalSkipPenalty = (skipRatio * 3.8f + chronicPenalty).coerceAtMost(5.5f)

                score += completionRatio * 1.85f
                score -= totalSkipPenalty
                if (circadianBucket(pastEntry.lastPlayedTimestamp, tzOffsetMs) == nowCircadianBucket) {
                    score += 0.35f
                }

                // Cooldown suppression: push recently played tracks far down so mixes stay fresh
                val elapsed = (nowMs - pastEntry.lastPlayedTimestamp).coerceAtLeast(0L)
                if (elapsed < RECENT_REPEAT_COOLDOWN_MS) {
                    score -= 4.8f * (1f - elapsed.toFloat() / RECENT_REPEAT_COOLDOWN_MS.toFloat())
                }
            }

            // 7. Playback readiness & polish micro-signals
            if (candidate.localFilePath.startsWith("http", ignoreCase = true)) {
                score += 0.25f
            } else if (candidate.localFilePath.isNotBlank()) {
                score += 0.35f
            }
            if (candidate.albumArtUrl.isNotBlank()) {
                score += 0.12f
            }

            // Deterministic 30-min session tie-breaker rotation so equally scored tracks don't freeze in place
            val tieBreakHash = ((key.hashCode().toLong() * 31L) xor sessionBucket)
            val microVariety = ((tieBreakHash and 0xFFL).toFloat() / 255f) * 0.12f
            score += microVariety

            scored.add(candidate to score)
        }

        // Apply per-artist & discovery interleaving (Spotify Mix style: avoid artist blocks & surface fresh gems)
        scored.sortByDescending { it.second }
        val finalSelection = ArrayList<DownloadedTrack>(maxResults.coerceAtMost(scored.size))
        val artistAppearances = HashMap<String, Int>()
        val deferred = ArrayList<DownloadedTrack>()

        for ((track, _) in scored) {
            val primaryRaw = if (mayContainArtistDelimiter(track.artist)) {
                splitArtists(track.artist).firstOrNull().orEmpty()
            } else {
                track.artist
            }
            val primaryNorm = normalizeText(primaryRaw)
            val count = artistAppearances[primaryNorm] ?: 0
            if (count < 2 || primaryNorm.isBlank()) {
                finalSelection.add(track)
                if (primaryNorm.isNotBlank()) artistAppearances[primaryNorm] = count + 1
                if (finalSelection.size >= maxResults) break
            } else {
                deferred.add(track)
            }
        }
        if (finalSelection.size < maxResults && deferred.isNotEmpty()) {
            for (track in deferred) {
                finalSelection.add(track)
                if (finalSelection.size >= maxResults) break
            }
        }

        return RecommendationResult(
            tracks = finalSelection,
            subtitle = profile.recommendationSubtitle,
            seedArtists = profile.topSeedArtists,
            seedGenres = profile.topSeedGenres
        )
    }

    /**
     * Picks the single best next track to autoplay based on current track, stored listening history,
     * and session replay exclusions so autoplay never bounces between recent tracks.
     */
    fun pickNextAutoplayTrack(
        currentTrack: DownloadedTrack?,
        cachedRecommendations: List<DownloadedTrack>,
        history: List<PlayedSongHistory>,
        libraryTracks: List<DownloadedTrack>,
        recentTrackIds: Set<Long> = emptySet(),
        recentSongKeys: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        excludeOnlineTracks: Boolean = false
    ): DownloadedTrack? {
        val currentKey = currentTrack?.let { PlayedSongHistory.buildSongKey(it.title, it.artist) }
        val excludedKeys = HashSet<String>(recentSongKeys.size + 1).apply {
            addAll(recentSongKeys)
            if (currentKey != null) add(currentKey)
        }

        val profile = buildTasteProfile(history, nowMs)
        val playedLookup = profile.playedKeys

        fun isEligibleNonRecent(cand: DownloadedTrack, key: String): Boolean {
            if (excludeOnlineTracks && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(cand)) return false
            if (cand.id != 0L && cand.id == currentTrack?.id) return false
            if (excludedKeys.contains(key)) return false
            if (cand.id != 0L && recentTrackIds.contains(cand.id)) return false
            val past = playedLookup[key]
            if (past != null) {
                val elapsed = (nowMs - past.lastPlayedTimestamp).coerceAtLeast(0L)
                if (elapsed < AUTOPLAY_HARD_COOLDOWN_MS) return false
            }
            return true
        }

        val ranked = generateRecommendationsWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = cachedRecommendations,
            currentlyPlaying = currentTrack,
            excludeSongKeys = excludedKeys,
            maxResults = 16,
            nowMs = nowMs,
            excludeOnlineTracks = excludeOnlineTracks
        ).tracks

        ranked.firstOrNull { track ->
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            isEligibleNonRecent(track, key)
        }?.let { return it }

        // Fallback if all tracks were played within hard cooldown window: still obey session exclusions
        return ranked.firstOrNull { track ->
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) &&
                track.id != currentTrack?.id && !excludedKeys.contains(key) && !recentTrackIds.contains(track.id)
        } ?: ranked.firstOrNull {
            it.id != currentTrack?.id &&
                (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it))
        } ?: cachedRecommendations.firstOrNull {
            it.id != currentTrack?.id && !recentTrackIds.contains(it.id) &&
                (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it))
        }
    }

    fun splitArtists(rawArtist: String): List<String> {
        if (rawArtist.isBlank()) return emptyList()
        if (!mayContainArtistDelimiter(rawArtist)) {
            val trimmed = rawArtist.trim()
            return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
        }
        return rawArtist
            .split(ARTIST_SPLIT_REGEX)
            .mapNotNull { part -> part.trim().takeIf { it.isNotEmpty() } }
    }

    private fun mayContainArtistDelimiter(raw: String): Boolean {
        val len = raw.length
        for (i in 0 until len) {
            when (raw[i]) {
                ',', '&', ';', '/', '×' -> return true
                'f', 'F', 'x', 'X' -> {
                    val prevIsBoundary = i == 0 || !isRegexWordChar(raw[i - 1])
                    if (prevIsBoundary) return true
                }
            }
        }
        return false
    }

    private fun isRegexWordChar(c: Char): Boolean {
        return c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
    }

    private fun normalizeText(input: String): String {
        var start = 0
        var end = input.length
        while (start < end && input[start].isWhitespace()) start++
        while (end > start && input[end - 1].isWhitespace()) end--
        if (start >= end) return ""

        var hasNonAscii = false
        for (i in start until end) {
            if (input[i].code >= 128) {
                hasNonAscii = true
                break
            }
        }
        val source = if (hasNonAscii) input.substring(start, end).lowercase(Locale.US) else input
        val srcStart = if (hasNonAscii) 0 else start
        val srcEnd = if (hasNonAscii) source.length else end

        val sb = StringBuilder(srcEnd - srcStart)
        var lastWasSpace = false
        for (i in srcStart until srcEnd) {
            val c = source[i]
            if (c.isWhitespace()) {
                if (!lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                lastWasSpace = false
                if (!hasNonAscii && c in 'A'..'Z') {
                    sb.append((c.code + 32).toChar())
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    private fun isMeaningfulArtist(normArtist: String): Boolean {
        return normArtist.isNotBlank() &&
            normArtist != "unknown artist" &&
            normArtist != "unknown" &&
            normArtist != "various artists"
    }

    private fun isMeaningfulGenre(normGenre: String): Boolean {
        return normGenre.isNotBlank() &&
            normGenre != "unknown" &&
            normGenre != "lossless" &&
            normGenre != "lossless master" &&
            normGenre != "single"
    }

    private fun isMeaningfulAlbum(normAlbum: String): Boolean {
        return normAlbum.isNotBlank() &&
            normAlbum != "unknown" &&
            normAlbum != "unknown album" &&
            normAlbum != "single"
    }

    private fun circadianBucket(timestampMs: Long, tzOffsetMs: Long): Int {
        val localHours = (((timestampMs + tzOffsetMs) / 3_600_000L) % 24L).toInt().let {
            if (it < 0) it + 24 else it
        }
        return when (localHours) {
            in 5..11 -> 0  // Morning
            in 12..17 -> 1 // Afternoon
            in 18..22 -> 2 // Evening
            else -> 3      // Late Night
        }
    }
}
