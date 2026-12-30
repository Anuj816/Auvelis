package com.anuj.obsidian.data.repository

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.repository.discovery.DiscoveryBucket
import com.anuj.obsidian.data.repository.discovery.ExploreExploitRatios
import com.anuj.obsidian.data.repository.discovery.MusicSimilarityScorer
import com.anuj.obsidian.data.repository.discovery.PersonalizationFeedbackSnapshot
import com.anuj.obsidian.data.repository.discovery.PreparedTrackFeatures
import com.anuj.obsidian.data.repository.discovery.RecordingVariant
import com.anuj.obsidian.data.repository.discovery.SessionInteractionType
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

data class RecommendedTrackItem(
    val track: DownloadedTrack,
    val bucket: DiscoveryBucket,
    val score: Float,
    val confidence: Float,
    val reason: String
)

data class TasteProfile(
    val artistWeights: Map<String, Float> = emptyMap(),
    val genreWeights: Map<String, Float> = emptyMap(),
    val albumWeights: Map<String, Float> = emptyMap(),
    val playedKeys: Map<String, PlayedSongHistory> = emptyMap(),
    val topSeedArtists: List<String> = emptyList(),
    val topSeedGenres: List<String> = emptyList(),
    val topSeedTrack: PlayedSongHistory? = null,
    val preferredDurationSec: Int = 0,
    val recommendationSubtitle: String = "Play songs to personalize your recommendations",
    val longTermArtistWeights: Map<String, Float> = emptyMap(),
    val recentArtistWeights: Map<String, Float> = emptyMap(),
    val sessionArtistWeights: Map<String, Float> = emptyMap(),
    val contextualArtistWeights: Map<String, Float> = emptyMap(),
    val artistDisplayNames: Map<String, String> = emptyMap(),
    val genreDisplayNames: Map<String, String> = emptyMap(),
    val searchArtistHints: Map<String, Float> = emptyMap(),
    val searchGenreHints: Map<String, Float> = emptyMap(),
    val languageWeights: Map<String, Float> = emptyMap(),
    val preferredBpm: Float? = null,
    val preferredLufs: Float? = null,
    val favoriteSongKeys: Set<String> = emptySet(),
    val playlistSongKeys: Set<String> = emptySet(),
    val notInterestedSongKeys: Set<String> = emptySet(),
    val notInterestedArtists: Set<String> = emptySet(),
    val exploreExploitRatios: ExploreExploitRatios = ExploreExploitRatios(),
    val hasPersonalizedSignals: Boolean = false
)

data class RecommendationResult(
    val tracks: List<DownloadedTrack> = emptyList(),
    val subtitle: String = "Play songs to personalize your recommendations",
    val seedArtists: List<String> = emptyList(),
    val seedGenres: List<String> = emptyList(),
    val scoredItems: List<RecommendedTrackItem> = emptyList()
)

/**
 * Pure, low-overhead personalised music recommendation scorer for Auvelis.
 *
 * Separates long-term, recent, current-session, and contextual (circadian) listening taste
 * with recency decay and accidental-play damping; incorporates favorites, playlist additions,
 * search history exploration, and explicit negative feedback; and ranks candidates across
 * adaptive explore/exploit buckets (default 60% strong taste / 25% adjacent / 15% experimental)
 * with artist spacing, repetition cooldowns, viral dominance caps, and confidence weighting.
 */
object RecommendationEngine {

    private const val ONE_DAY_MS = 24f * 60f * 60f * 1000f
    private const val RECENT_REPEAT_COOLDOWN_MS = 2L * 60L * 60L * 1000L
    private const val AUTOPLAY_HARD_COOLDOWN_MS = 45L * 60L * 1000L
    private const val SESSION_ROTATION_WINDOW_MS = 30L * 60L * 1000L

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

    // normalizeText memo: pure function called per artist/genre/album/candidate in
    // taste-profile builds, similarity scoring, and stream-candidate matching.
    // Bounded; cleared with the taste-profile cache on memory pressure.
    private val normalizeTextMemo = ConcurrentHashMap<String, String>(256)
    private const val NORMALIZE_TEXT_MEMO_CAP = 16_384

    // splitArtists memo: artist strings repeat across the whole library/history;
    // the regex split path is the expensive branch. Callers treat results read-only.
    private val splitArtistsMemo = ConcurrentHashMap<String, List<String>>(256)
    private const val SPLIT_ARTISTS_MEMO_CAP = 16_384

    fun trimMemoryCache() {
        synchronized(tasteProfileLock) {
            cachedTasteProfile = null
        }
        normalizeTextMemo.clear()
        splitArtistsMemo.clear()
    }

    private fun computeProfileFingerprint(
        history: List<PlayedSongHistory>,
        favoriteTracks: List<DownloadedTrack>,
        playlistTracks: List<DownloadedTrack>,
        searchQueries: List<String>,
        feedback: PersonalizationFeedbackSnapshot
    ): Long {
        var h = history.size.toLong() * 31L
        for (i in history.indices) {
            val e = history[i]
            h = h * 31L + e.songKey.hashCode().toLong()
            h = h * 31L + e.playCount.toLong()
            h = h * 31L + e.completedCount.toLong()
            h = h * 31L + e.skipCount.toLong()
            h = h * 31L + e.lastPlayedTimestamp
        }
        h = h * 31L + favoriteTracks.size.toLong()
        for (i in 0 until minOf(40, favoriteTracks.size)) {
            h = h * 31L + favoriteTracks[i].id
        }
        h = h * 31L + playlistTracks.size.toLong()
        h = h * 31L + searchQueries.size.toLong()
        for (i in 0 until minOf(12, searchQueries.size)) {
            h = h * 31L + searchQueries[i].hashCode().toLong()
        }
        h = h * 31L + feedback.revision
        h = h * 31L + feedback.resetEpochMs
        h = h * 31L + feedback.sessionSignals.size.toLong()
        return h
    }

    fun buildTasteProfile(
        history: List<PlayedSongHistory>,
        nowMs: Long = System.currentTimeMillis(),
        favoriteTracks: List<DownloadedTrack> = emptyList(),
        playlistTracks: List<DownloadedTrack> = emptyList(),
        searchQueries: List<String> = emptyList(),
        feedback: PersonalizationFeedbackSnapshot = PersonalizationFeedbackSnapshot()
    ): TasteProfile {
        val resetEpoch = feedback.resetEpochMs
        val effectiveHistory = if (resetEpoch > 0L) {
            history.filter { it.lastPlayedTimestamp >= resetEpoch }
        } else {
            history
        }

        if (effectiveHistory.isEmpty() &&
            favoriteTracks.isEmpty() &&
            playlistTracks.isEmpty() &&
            searchQueries.isEmpty() &&
            feedback.sessionSignals.isEmpty()
        ) {
            return TasteProfile(
                notInterestedSongKeys = feedback.notInterestedSongKeys,
                notInterestedArtists = feedback.notInterestedArtists,
                exploreExploitRatios = feedback.exploreExploitRatios
            )
        }

        val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
        val currentCircadianBucket = circadianBucket(nowMs, tzOffsetMs)
        val fingerprint = computeProfileFingerprint(
            history = effectiveHistory,
            favoriteTracks = favoriteTracks,
            playlistTracks = playlistTracks,
            searchQueries = searchQueries,
            feedback = feedback
        )

        synchronized(tasteProfileLock) {
            val cached = cachedTasteProfile
            if (cached != null &&
                cached.historySize == effectiveHistory.size &&
                cached.structuralFingerprint == fingerprint &&
                cached.tzOffsetMs == tzOffsetMs &&
                cached.circadianBucket == currentCircadianBucket &&
                abs(nowMs - cached.cachedNowMs) < 60_000L
            ) {
                return cached.profile
            }
        }

        val favKeys = HashSet<String>(favoriteTracks.size)
        for (fav in favoriteTracks) {
            if (fav.title.isNotBlank()) favKeys.add(PlayedSongHistory.buildSongKey(fav.title, fav.artist))
        }
        val playlistKeys = HashSet<String>(playlistTracks.size + feedback.playlistBoostedSongKeys.size)
        for (pt in playlistTracks) {
            if (pt.title.isNotBlank()) playlistKeys.add(PlayedSongHistory.buildSongKey(pt.title, pt.artist))
        }
        playlistKeys.addAll(feedback.playlistBoostedSongKeys)

        val longTermArtists = HashMap<String, Float>()
        val recentArtists = HashMap<String, Float>()
        val sessionArtists = HashMap<String, Float>()
        val contextualArtists = HashMap<String, Float>()
        val combinedArtists = HashMap<String, Float>()
        val displayArtistNames = HashMap<String, String>()

        val genreScores = HashMap<String, Float>()
        val displayGenreNames = HashMap<String, String>()
        val albumScores = HashMap<String, Float>()
        val languageScores = HashMap<String, Float>()
        val playedMap = HashMap<String, PlayedSongHistory>(effectiveHistory.size)

        var weightedDurationSum = 0.0
        var durationWeightTotal = 0.0
        var weightedBpmSum = 0.0
        var bpmWeightTotal = 0.0
        var weightedLufsSum = 0.0
        var lufsWeightTotal = 0.0

        var bestSeedTrack: PlayedSongHistory? = null
        var bestSeedScore = Float.NEGATIVE_INFINITY

        fun addArtistWeight(target: MutableMap<String, Float>, rawArtist: String, weight: Float) {
            if (weight == 0f) return
            val artists = splitArtists(rawArtist)
            for ((idx, artist) in artists.withIndex()) {
                val norm = normalizeText(artist)
                if (!isMeaningfulArtist(norm)) continue
                val roleMultiplier = if (idx == 0) 1.0f else 0.58f
                target[norm] = (target[norm] ?: 0f) + weight * roleMultiplier
                if (!displayArtistNames.containsKey(norm)) {
                    displayArtistNames[norm] = artist
                }
            }
        }

        fun addGenreWeight(rawGenre: String, weight: Float) {
            if (weight <= 0f) return
            val normGenre = normalizeText(rawGenre)
            if (isMeaningfulGenre(normGenre)) {
                genreScores[normGenre] = (genreScores[normGenre] ?: 0f) + weight
                if (!displayGenreNames.containsKey(normGenre)) {
                    displayGenreNames[normGenre] = rawGenre.trim()
                }
            }
        }

        fun addAlbumWeight(rawAlbum: String, weight: Float) {
            if (weight <= 0f) return
            val normAlbum = normalizeText(rawAlbum)
            if (isMeaningfulAlbum(normAlbum)) {
                albumScores[normAlbum] = (albumScores[normAlbum] ?: 0f) + weight
            }
        }

        // 1. Listening history signals (separated into long-term, recent, and contextual horizons)
        for (entry in effectiveHistory) {
            val key = entry.songKey
            playedMap[key] = entry
            if (key in feedback.notInterestedSongKeys) continue

            val ageDays = ((nowMs - entry.lastPlayedTimestamp).coerceAtLeast(0L) / ONE_DAY_MS)
            // Long-term slow decay (~60d half-life) & Recent fast decay (~7d half-life)
            val longTermDecay = exp((-0.0115f * ageDays).toDouble()).toFloat().coerceIn(0.22f, 1.0f)
            val recentDecay = exp((-0.099f * ageDays).toDouble()).toFloat().coerceIn(0.05f, 1.0f)
            val isSameCircadian = circadianBucket(entry.lastPlayedTimestamp, tzOffsetMs) == currentCircadianBucket

            val playPlusOne = (entry.playCount + 1).toFloat()
            val completionRate = (entry.completedCount + 0.5f) / playPlusOne
            val skipRatio = entry.skipCount.toFloat() / playPlusOne
            val chronicSkipExtra = if (entry.skipCount > entry.completedCount + 1) {
                (entry.skipCount - entry.completedCount) * 0.85f
            } else {
                0f
            }
            val skipPenalty = skipRatio * 2.2f + chronicSkipExtra

            val isFavOrPlaylist = key in favKeys || key in playlistKeys
            // Accidental single-play guard: one uncompleted play without favorite/playlist confirmation
            // is dampened heavily so a stray tap never hijacks permanent taste.
            val accidentalPlayMultiplier = if (
                entry.playCount <= 1 && entry.completedCount == 0 && !isFavOrPlaylist
            ) {
                0.18f
            } else {
                1.0f
            }

            val rawEngagement = (
                entry.playCount * 1.15f +
                    entry.completedCount * 2.45f +
                    completionRate * 1.35f +
                    (if (key in favKeys) 2.1f else 0f) +
                    (if (key in playlistKeys) 1.3f else 0f) -
                    skipPenalty
                ) * accidentalPlayMultiplier

            val positiveEngagement = rawEngagement.coerceAtLeast(0.04f)
            val longTermWeight = positiveEngagement * longTermDecay
            val recentWeight = positiveEngagement * recentDecay
            val contextualWeight = if (isSameCircadian) positiveEngagement * longTermDecay * 0.45f else 0f
            val combinedWeight = (longTermWeight * 0.55f + recentWeight * 0.45f + contextualWeight)

            val entryArtists = splitArtists(entry.artist)
            for (aIdx in entryArtists.indices) {
                val artist = entryArtists[aIdx]
                val norm = normalizeText(artist)
                if (!isMeaningfulArtist(norm)) continue
                val roleMultiplier = if (aIdx == 0) 1.0f else 0.58f
                longTermArtists[norm] = (longTermArtists[norm] ?: 0f) + longTermWeight * roleMultiplier
                recentArtists[norm] = (recentArtists[norm] ?: 0f) + recentWeight * roleMultiplier
                if (contextualWeight > 0f) {
                    contextualArtists[norm] = (contextualArtists[norm] ?: 0f) + contextualWeight * roleMultiplier
                }
                if (!displayArtistNames.containsKey(norm)) {
                    displayArtistNames[norm] = artist
                }
            }
            addGenreWeight(entry.genre, combinedWeight)
            addAlbumWeight(entry.album, combinedWeight)

            val langHint = MusicSimilarityScorer.inferLanguageHint(
                title = entry.title,
                artist = entry.artist,
                album = entry.album,
                genre = entry.genre
            )
            if (langHint != null && positiveEngagement > 0.35f) {
                languageScores[langHint] = (languageScores[langHint] ?: 0f) + combinedWeight
            }

            val seedDecay = exp((-0.055f * ageDays).toDouble()).toFloat().coerceIn(0.2f, 1.0f)
            val seedTrackScore = rawEngagement * seedDecay
            val isConfirmedListen = entry.completedCount >= 1 || entry.playCount >= 2 || isFavOrPlaylist
            if (isConfirmedListen &&
                seedTrackScore > bestSeedScore &&
                entry.skipCount <= entry.completedCount + 2
            ) {
                bestSeedScore = seedTrackScore
                bestSeedTrack = entry
            }

            if (entry.durationSeconds in 45..900 && positiveEngagement > 0.4f) {
                weightedDurationSum += entry.durationSeconds.toDouble() * combinedWeight.toDouble()
                durationWeightTotal += combinedWeight.toDouble()
            }
        }

        // 2. Favorite & playlist tracks (durable positive signals even before many plays)
        fun ingestLibraryPositiveTrack(track: DownloadedTrack, weight: Float) {
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            if (key in feedback.notInterestedSongKeys) return
            addArtistWeight(longTermArtists, track.artist, weight)
            addGenreWeight(track.genre, weight * 0.9f)
            addAlbumWeight(track.album, weight * 0.65f)
            val lang = MusicSimilarityScorer.inferLanguageHint(track)
            if (lang != null) {
                languageScores[lang] = (languageScores[lang] ?: 0f) + weight * 0.6f
            }
            if (track.durationSeconds in 45..900) {
                weightedDurationSum += track.durationSeconds.toDouble() * weight.toDouble()
                durationWeightTotal += weight.toDouble()
            }
            track.bpm?.takeIf { it.isFinite() && it in 40f..220f }?.let { bpm ->
                weightedBpmSum += bpm.toDouble() * weight.toDouble()
                bpmWeightTotal += weight.toDouble()
            }
            track.loudnessLufs?.takeIf { it.isFinite() && it in -40f..0f }?.let { lufs ->
                weightedLufsSum += lufs.toDouble() * weight.toDouble()
                lufsWeightTotal += weight.toDouble()
            }
        }

        for (fav in favoriteTracks) {
            ingestLibraryPositiveTrack(fav, weight = 2.6f)
        }
        for (pt in playlistTracks) {
            ingestLibraryPositiveTrack(pt, weight = 1.55f)
        }

        // 3. Current-session listening signals (immediate mood adaptation)
        for (sig in feedback.sessionSignals) {
            val ageMin = ((nowMs - sig.timestampMs).coerceAtLeast(0L) / 60_000f)
            val sessionDecay = exp((-0.015f * ageMin).toDouble()).toFloat().coerceIn(0.25f, 1.0f)
            val delta = when (sig.interaction) {
                SessionInteractionType.COMPLETED -> 2.4f
                SessionInteractionType.FAVORITED -> 3.0f
                SessionInteractionType.PLAYLIST_ADDED -> 2.0f
                SessionInteractionType.PLAY_START -> 0.45f
                SessionInteractionType.SKIPPED -> -1.35f
                SessionInteractionType.NOT_INTERESTED -> -3.5f
            } * sessionDecay
            addArtistWeight(sessionArtists, sig.artist, delta)
            if (delta > 0f) {
                addGenreWeight(sig.genre, delta * 0.7f)
                addAlbumWeight(sig.album, delta * 0.5f)
            }
        }

        // 4. Search & exploration signals (soft boost — never overpowers real listens)
        val searchArtistHints = HashMap<String, Float>()
        val searchGenreHints = HashMap<String, Float>()
        for ((idx, rawQuery) in searchQueries.take(15).withIndex()) {
            val q = normalizeText(rawQuery)
            if (q.length < 3) continue
            val queryDecay = (1.0f - idx * 0.05f).coerceAtLeast(0.30f)
            searchArtistHints[q] = (searchArtistHints[q] ?: 0f) + 0.85f * queryDecay
            searchGenreHints[q] = (searchGenreHints[q] ?: 0f) + 0.65f * queryDecay
        }

        // 5. Merge horizons into unified artist affinity (suppressing explicitly disliked artists)
        val allArtistKeys = HashSet<String>(
            longTermArtists.size + recentArtists.size + sessionArtists.size + contextualArtists.size
        ).apply {
            addAll(longTermArtists.keys)
            addAll(recentArtists.keys)
            addAll(sessionArtists.keys)
            addAll(contextualArtists.keys)
        }
        for (artistKey in allArtistKeys) {
            if (artistKey in feedback.notInterestedArtists) continue
            val lt = longTermArtists[artistKey] ?: 0f
            val rec = recentArtists[artistKey] ?: 0f
            val ses = sessionArtists[artistKey] ?: 0f
            val ctx = contextualArtists[artistKey] ?: 0f
            val merged = (lt * 0.48f + rec * 0.36f + ses * 0.28f + ctx * 0.18f)
            if (merged > 0.05f) {
                combinedArtists[artistKey] = merged
            }
        }

        val topArtists = combinedArtists.entries
            .sortedByDescending { it.value }
            .take(6)
            .mapNotNull { displayArtistNames[it.key] }

        val topGenres = genreScores.entries
            .sortedByDescending { it.value }
            .take(4)
            .mapNotNull { displayGenreNames[it.key] }

        val avgPrefDuration = if (durationWeightTotal > 0.0) {
            (weightedDurationSum / durationWeightTotal).toInt().coerceIn(60, 600)
        } else {
            0
        }
        val avgBpm = if (bpmWeightTotal > 0.0) (weightedBpmSum / bpmWeightTotal).toFloat() else null
        val avgLufs = if (lufsWeightTotal > 0.0) (weightedLufsSum / lufsWeightTotal).toFloat() else null

        val hasSignals = combinedArtists.isNotEmpty() || genreScores.isNotEmpty() || searchArtistHints.isNotEmpty()

        val subtitle = when {
            topArtists.size >= 2 -> "Inspired by ${topArtists[0]}, ${topArtists[1]} & more"
            topArtists.size == 1 -> "Because you listen to ${topArtists[0]}"
            topGenres.isNotEmpty() -> "Mix featuring ${topGenres[0]}"
            searchQueries.isNotEmpty() -> "Exploring picks around ${searchQueries.first().trim()}"
            else -> "Play songs to personalize your recommendations"
        }

        val built = TasteProfile(
            artistWeights = combinedArtists,
            genreWeights = genreScores,
            albumWeights = albumScores,
            playedKeys = playedMap,
            topSeedArtists = topArtists,
            topSeedGenres = topGenres,
            topSeedTrack = bestSeedTrack ?: effectiveHistory.firstOrNull(),
            preferredDurationSec = avgPrefDuration,
            recommendationSubtitle = subtitle,
            longTermArtistWeights = longTermArtists,
            recentArtistWeights = recentArtists,
            sessionArtistWeights = sessionArtists,
            contextualArtistWeights = contextualArtists,
            artistDisplayNames = displayArtistNames,
            genreDisplayNames = displayGenreNames,
            searchArtistHints = searchArtistHints,
            searchGenreHints = searchGenreHints,
            languageWeights = languageScores,
            preferredBpm = avgBpm,
            preferredLufs = avgLufs,
            favoriteSongKeys = favKeys,
            playlistSongKeys = playlistKeys,
            notInterestedSongKeys = feedback.notInterestedSongKeys,
            notInterestedArtists = feedback.notInterestedArtists,
            exploreExploitRatios = feedback.exploreExploitRatios,
            hasPersonalizedSignals = hasSignals
        )
        synchronized(tasteProfileLock) {
            cachedTasteProfile = CachedTasteProfile(
                historySize = effectiveHistory.size,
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
        nowMs: Long = System.currentTimeMillis(),
        favoriteTracks: List<DownloadedTrack> = emptyList(),
        playlistTracks: List<DownloadedTrack> = emptyList(),
        searchQueries: List<String> = emptyList(),
        feedback: PersonalizationFeedbackSnapshot = PersonalizationFeedbackSnapshot(),
        excludeOnlineTracks: Boolean = false
    ): RecommendationResult {
        val profile = buildTasteProfile(
            history = history,
            nowMs = nowMs,
            favoriteTracks = favoriteTracks,
            playlistTracks = playlistTracks,
            searchQueries = searchQueries,
            feedback = feedback
        )
        return generateRecommendationsWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = onlineCandidates,
            currentlyPlaying = currentlyPlaying,
            excludeSongKeys = excludeSongKeys,
            maxResults = maxResults,
            nowMs = nowMs,
            excludeOnlineTracks = excludeOnlineTracks
        )
    }

    private class IndexedRecommendedItem(
        val item: RecommendedTrackItem,
        val canonical: String,
        val primaryArtistNorm: String
    )

    fun generateRecommendationsWithProfile(
        profile: TasteProfile,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack> = emptyList(),
        currentlyPlaying: DownloadedTrack? = null,
        excludeSongKeys: Set<String> = emptySet(),
        maxResults: Int = 20,
        nowMs: Long = System.currentTimeMillis(),
        excludeOnlineTracks: Boolean = false,
        preparedFeaturesCache: MutableMap<DownloadedTrack, PreparedTrackFeatures>? = null
    ): RecommendationResult {
        if (maxResults <= 0) {
            return RecommendationResult(
                subtitle = profile.recommendationSubtitle,
                seedArtists = profile.topSeedArtists,
                seedGenres = profile.topSeedGenres
            )
        }
        val currentFeatures = currentlyPlaying?.let {
            preparedFeaturesCache?.getOrPut(it) { MusicSimilarityScorer.prepareFeatures(it) }
                ?: MusicSimilarityScorer.prepareFeatures(it)
        }
        val currentKey = currentFeatures?.songKey
        val currentCanonical = currentFeatures?.canonicalIdentity

        // Deduplicate cross-provider tracks using version-aware canonical identity,
        // preferring playable local files over remote streams and richer metadata over sparse entries.
        val deduplicated = LinkedHashMap<String, PreparedTrackFeatures>(libraryTracks.size + onlineCandidates.size)
        val onlineIdentityKeys = HashSet<String>()

        fun considerCandidate(track: DownloadedTrack, isOnlineSource: Boolean) {
            if (track.title.isBlank()) return
            if (excludeOnlineTracks && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) return
            if (!isOnlineSource && !track.hasPlayableSource() && track.localFilePath.isBlank()) return
            val features = preparedFeaturesCache?.getOrPut(track) { MusicSimilarityScorer.prepareFeatures(track) }
                ?: MusicSimilarityScorer.prepareFeatures(track)
            val songKey = features.songKey
            if (songKey == currentKey || songKey in excludeSongKeys || songKey in profile.notInterestedSongKeys) return
            val primaryArtist = features.primaryArtistNorm
            if (primaryArtist.isNotBlank() && primaryArtist in profile.notInterestedArtists) return
            val canonical = features.canonicalIdentity
            if (canonical == currentCanonical) return

            val existing = deduplicated[canonical]
            if (existing == null) {
                deduplicated[canonical] = features
                if (isOnlineSource) onlineIdentityKeys.add(canonical)
            } else {
                val existingLocal = existing.track.id > 0L && !existing.track.localFilePath.startsWith("http", ignoreCase = true)
                val newLocal = track.id > 0L && !track.localFilePath.startsWith("http", ignoreCase = true)
                if (newLocal && !existingLocal) {
                    deduplicated[canonical] = features
                    onlineIdentityKeys.remove(canonical)
                } else if (newLocal == existingLocal) {
                    if (features.metadataRichnessConfidence > existing.metadataRichnessConfidence + 0.08f) {
                        deduplicated[canonical] = features
                    }
                }
            }
        }

        for (i in libraryTracks.indices) considerCandidate(libraryTracks[i], isOnlineSource = false)
        for (i in onlineCandidates.indices) considerCandidate(onlineCandidates[i], isOnlineSource = true)

        if (deduplicated.isEmpty()) {
            return RecommendationResult(
                tracks = emptyList(),
                subtitle = profile.recommendationSubtitle,
                seedArtists = profile.topSeedArtists,
                seedGenres = profile.topSeedGenres
            )
        }

        val maxArtistWeight = profile.artistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxRecentArtistWeight = profile.recentArtistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxGenreWeight = profile.genreWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxAlbumWeight = profile.albumWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxLangWeight = profile.languageWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f

        val targetDurationSec = currentlyPlaying?.durationSeconds?.takeIf { it >= 60 }
            ?: profile.preferredDurationSec.takeIf { it >= 60 }
            ?: 0
        val sessionBucket = nowMs / SESSION_ROTATION_WINDOW_MS
        val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
        val nowCircadianBucket = circadianBucket(nowMs, tzOffsetMs)
        val hasSearchArtistHints = profile.searchArtistHints.isNotEmpty()
        val hasSearchGenreHints = profile.searchGenreHints.isNotEmpty()
        val prefBpm = profile.preferredBpm
        val prefLufs = profile.preferredLufs

        val strongBucket = ArrayList<IndexedRecommendedItem>()
        val adjacentBucket = ArrayList<IndexedRecommendedItem>()
        val experimentalBucket = ArrayList<IndexedRecommendedItem>()

        for ((canonical, features) in deduplicated) {
            val candidate = features.track
            val songKey = features.songKey
            val isOnlineCandidate = canonical in onlineIdentityKeys
            val candGenre = features.genreNorm
            val candAlbum = features.albumNorm
            val variant = features.variant

            var score = 0f
            var bestArtistAffinity = 0f
            var bestArtistDisplay = ""
            var recentArtistAffinity = 0f
            var matchingArtistCount = 0
            var searchHintBoost = 0f

            val rawArtists = features.rawArtists
            for (aIdx in rawArtists.indices) {
                val artist = rawArtists[aIdx]
                val normArtist = features.normalizedArtists.getOrNull(aIdx) ?: normalizeText(artist)
                if (!isMeaningfulArtist(normArtist)) continue
                val w = profile.artistWeights[normArtist] ?: 0f
                if (w > 0f) {
                    matchingArtistCount++
                    if (w > bestArtistAffinity) {
                        bestArtistAffinity = w
                        bestArtistDisplay = profile.artistDisplayNames[normArtist] ?: artist
                    }
                }
                val rw = profile.recentArtistWeights[normArtist] ?: 0f
                if (rw > recentArtistAffinity) recentArtistAffinity = rw

                val sw = profile.sessionArtistWeights[normArtist] ?: 0f
                if (sw < -0.8f) {
                    score += sw * 0.9f // Immediate session skip fatigue penalty
                } else if (sw > 0.3f) {
                    score += (sw * 0.55f).coerceAtMost(1.4f)
                }

                if (hasSearchArtistHints) {
                    for ((q, qWeight) in profile.searchArtistHints) {
                        if (normArtist.contains(q) || q.contains(normArtist)) {
                            searchHintBoost = maxOf(searchHintBoost, qWeight)
                        }
                    }
                }
            }

            val normArtistAffinity = (bestArtistAffinity / maxArtistWeight).coerceIn(0f, 1f)
            score += normArtistAffinity * 4.8f
            score += (recentArtistAffinity / maxRecentArtistWeight).coerceIn(0f, 1f) * 1.15f
            if (matchingArtistCount >= 2) score += 0.8f
            score += searchHintBoost * 1.1f

            // Genre affinity
            var normGenreAffinity = 0f
            if (features.meaningfulGenre) {
                val gw = profile.genreWeights[candGenre] ?: 0f
                if (gw > 0f) {
                    normGenreAffinity = (gw / maxGenreWeight).coerceIn(0f, 1f)
                    score += normGenreAffinity * 2.35f
                }
                if (hasSearchGenreHints) {
                    for ((q, qWeight) in profile.searchGenreHints) {
                        if (candGenre.contains(q) || q.contains(candGenre)) {
                            score += qWeight * 0.55f
                        }
                    }
                }
            }

            // Album affinity
            var hasAlbumAffinity = false
            if (features.meaningfulAlbum) {
                val aw = profile.albumWeights[candAlbum] ?: 0f
                if (aw > 0f) {
                    hasAlbumAffinity = true
                    score += (aw / maxAlbumWeight).coerceIn(0f, 1f) * 1.3f
                }
            }

            // Multi-dimensional similarity with currently playing track (when active)
            val currentSim = currentFeatures?.let { MusicSimilarityScorer.computeSimilarity(it, features) }
            if (currentSim != null) {
                score += currentSim.score * (0.65f + 0.35f * currentSim.confidence) * 3.1f
            }

            // Real acoustic proximity to taste profile (ONLY when real BPM / LUFS exist)
            val candBpm = features.validBpm
            if (prefBpm != null && candBpm != null) {
                val delta = abs(prefBpm - candBpm)
                if (delta <= 25f) {
                    score += (1f - delta / 25f) * 0.55f
                }
            }
            val candLufs = features.validLufs
            if (prefLufs != null && candLufs != null) {
                val delta = abs(prefLufs - candLufs)
                if (delta <= 8f) {
                    score += (1f - delta / 8f) * 0.35f
                }
            }

            // Language / script alignment
            val candLang = features.languageHint
            val langAffinity = if (candLang != null) {
                ((profile.languageWeights[candLang] ?: 0f) / maxLangWeight).coerceIn(0f, 1f)
            } else {
                0f
            }
            score += langAffinity * 0.65f

            // Wrong-version & skit guard
            if (variant == RecordingVariant.KARAOKE) {
                score -= 4.0f
            } else if (variant == RecordingVariant.SLOWED || variant == RecordingVariant.SPED_UP) {
                if (currentFeatures?.variant != variant) score -= 1.25f
            }
            if (candidate.durationSeconds in 1..44) {
                score -= 1.55f
            } else if (targetDurationSec > 0 && candidate.durationSeconds >= 45) {
                val delta = abs(candidate.durationSeconds - targetDurationSec)
                if (delta <= 65) {
                    score += 0.42f * (1f - delta / 65f)
                }
            }

            // Completion, skip, favorite, playlist, freshness & novelty signals
            val pastEntry = profile.playedKeys[songKey]
            val isFavorite = candidate.isFavorite || songKey in profile.favoriteSongKeys
            val isPlaylist = songKey in profile.playlistSongKeys
            if (isFavorite) score += 1.4f
            if (isPlaylist) score += 0.85f

            val matchesCoreTaste = normArtistAffinity >= 0.20f || hasAlbumAffinity || isFavorite || isPlaylist
            val matchesAdjacentTaste = normGenreAffinity >= 0.15f ||
                (currentSim != null && currentSim.score >= 0.45f) ||
                searchHintBoost > 0f ||
                langAffinity >= 0.25f

            if (pastEntry == null) {
                score += when {
                    matchesCoreTaste -> 2.55f
                    matchesAdjacentTaste -> 1.85f
                    else -> 0.55f
                }
            } else {
                val playPlusOne = (pastEntry.playCount + 1).toFloat()
                val completionRatio = (pastEntry.completedCount + 0.5f) / playPlusOne
                val skipRatio = pastEntry.skipCount.toFloat() / playPlusOne
                val chronicPenalty = (pastEntry.skipCount - pastEntry.completedCount).coerceAtLeast(0) * 0.85f
                val totalSkipPenalty = (skipRatio * 4.2f + chronicPenalty).coerceAtMost(6.5f)

                score += completionRatio * 1.9f
                score -= totalSkipPenalty
                if (circadianBucket(pastEntry.lastPlayedTimestamp, tzOffsetMs) == nowCircadianBucket) {
                    score += 0.35f
                }
                val elapsed = (nowMs - pastEntry.lastPlayedTimestamp).coerceAtLeast(0L)
                if (elapsed < RECENT_REPEAT_COOLDOWN_MS) {
                    score -= 5.0f * (1f - elapsed.toFloat() / RECENT_REPEAT_COOLDOWN_MS.toFloat())
                }
            }

            // Viral dominance guard: unrelated online chart tracks must not drown out personal taste
            if (isOnlineCandidate && profile.hasPersonalizedSignals && !matchesCoreTaste && !matchesAdjacentTaste) {
                score -= 1.35f
            }

            // Metadata confidence & playback readiness
            val richnessConfidence = features.metadataRichnessConfidence
            val confidence = if (currentSim != null) {
                ((richnessConfidence + currentSim.confidence) * 0.5f).coerceIn(0.3f, 1.0f)
            } else {
                richnessConfidence
            }
            if (candidate.localFilePath.isNotBlank() && !candidate.localFilePath.startsWith("http", ignoreCase = true)) {
                score += 0.32f
            } else if (candidate.localFilePath.startsWith("http", ignoreCase = true)) {
                score += 0.18f
            }
            if (candidate.albumArtUrl.isNotBlank()) score += 0.10f

            // Weighted confidence moderation so sparse metadata neither disqualifies nor dominates
            score *= (0.78f + 0.22f * confidence)

            // Deterministic 30-min tie-break rotation
            val tieBreakHash = ((songKey.hashCode().toLong() * 31L) xor sessionBucket)
            score += ((tieBreakHash and 0xFFL).toFloat() / 255f) * 0.12f

            val bucket = when {
                !profile.hasPersonalizedSignals -> DiscoveryBucket.STRONG
                matchesCoreTaste && (pastEntry == null || pastEntry.skipCount <= pastEntry.completedCount + 1) ->
                    DiscoveryBucket.STRONG
                matchesAdjacentTaste -> DiscoveryBucket.ADJACENT
                else -> DiscoveryBucket.EXPERIMENTAL
            }

            val reason = when {
                bestArtistDisplay.isNotBlank() && pastEntry == null -> "More from $bestArtistDisplay"
                bestArtistDisplay.isNotBlank() -> "Matches your taste in $bestArtistDisplay"
                currentSim != null && currentSim.score >= 0.55f ->
                    "Similar to ${currentFeatures.track.title}"
                normGenreAffinity >= 0.2f && features.meaningfulGenre ->
                    "Matches your ${profile.genreDisplayNames[candGenre] ?: candidate.genre} vibe"
                searchHintBoost > 0f -> "Based on your recent searches"
                bucket == DiscoveryBucket.EXPERIMENTAL -> "Fresh pick to explore"
                else -> "Curated from your library"
            }

            val indexed = IndexedRecommendedItem(
                item = RecommendedTrackItem(
                    track = candidate,
                    bucket = bucket,
                    score = score,
                    confidence = confidence,
                    reason = reason
                ),
                canonical = canonical,
                primaryArtistNorm = features.primaryArtistNorm
            )
            when (bucket) {
                DiscoveryBucket.STRONG -> strongBucket.add(indexed)
                DiscoveryBucket.ADJACENT -> adjacentBucket.add(indexed)
                DiscoveryBucket.EXPERIMENTAL -> experimentalBucket.add(indexed)
            }
        }

        strongBucket.sortByDescending { it.item.score }
        adjacentBucket.sortByDescending { it.item.score }
        experimentalBucket.sortByDescending { it.item.score }

        val ratios = profile.exploreExploitRatios
        val targetStrong = (maxResults * ratios.strongRatio).roundToInt().coerceAtLeast(1)
        val targetAdjacent = (maxResults * ratios.adjacentRatio).roundToInt()
        val targetExperimental = (maxResults - targetStrong - targetAdjacent).coerceAtLeast(0)

        val selected = selectWithBucketQuotasAndDiversity(
            strong = strongBucket,
            adjacent = adjacentBucket,
            experimental = experimentalBucket,
            targetStrong = targetStrong,
            targetAdjacent = targetAdjacent,
            targetExperimental = targetExperimental,
            maxResults = maxResults
        )

        return RecommendationResult(
            tracks = selected.map { it.track },
            subtitle = profile.recommendationSubtitle,
            seedArtists = profile.topSeedArtists,
            seedGenres = profile.topSeedGenres,
            scoredItems = selected
        )
    }

    private fun selectWithBucketQuotasAndDiversity(
        strong: MutableList<IndexedRecommendedItem>,
        adjacent: MutableList<IndexedRecommendedItem>,
        experimental: MutableList<IndexedRecommendedItem>,
        targetStrong: Int,
        targetAdjacent: Int,
        targetExperimental: Int,
        maxResults: Int
    ): List<RecommendedTrackItem> {
        val result = ArrayList<RecommendedTrackItem>(maxResults)
        val usedCanonicals = HashSet<String>(maxResults * 2)
        val artistCounts = HashMap<String, Int>()
        var lastArtistNorm = ""

        val queues = arrayOf(strong, adjacent, experimental)
        val quotas = intArrayOf(targetStrong, targetAdjacent, targetExperimental)
        val takenPerBucket = IntArray(3)

        fun tryPopFrom(bucketIndex: Int, allowRelaxedArtistCap: Boolean): Boolean {
            val list = queues[bucketIndex]
            var pickIdx = -1
            for (i in list.indices) {
                val cand = list[i]
                if (cand.canonical in usedCanonicals) continue
                val artistNorm = cand.primaryArtistNorm
                val count = artistCounts[artistNorm] ?: 0
                val violatesBackToBack = artistNorm.isNotBlank() && artistNorm == lastArtistNorm
                val violatesCap = artistNorm.isNotBlank() && count >= 2
                if (!allowRelaxedArtistCap && (violatesBackToBack || violatesCap)) continue
                pickIdx = i
                break
            }
            if (pickIdx < 0) return false
            val chosen = list.removeAt(pickIdx)
            usedCanonicals.add(chosen.canonical)
            val artistNorm = chosen.primaryArtistNorm
            if (artistNorm.isNotBlank()) {
                artistCounts[artistNorm] = (artistCounts[artistNorm] ?: 0) + 1
                lastArtistNorm = artistNorm
            }
            result.add(chosen.item)
            takenPerBucket[bucketIndex]++
            return true
        }

        // Interleave STRONG -> STRONG -> ADJACENT -> STRONG -> EXPERIMENTAL pattern to keep feed balanced
        val pattern = intArrayOf(0, 0, 1, 0, 2, 0, 1)
        var step = 0
        var stalledRounds = 0
        while (result.size < maxResults && stalledRounds < pattern.size) {
            val bIdx = pattern[step % pattern.size]
            step++
            if (takenPerBucket[bIdx] < quotas[bIdx] && tryPopFrom(bIdx, allowRelaxedArtistCap = false)) {
                stalledRounds = 0
            } else {
                stalledRounds++
            }
        }

        // Fill remaining slots respecting diversity cap first (Strong -> Adjacent -> Experimental)
        for (bIdx in 0..2) {
            while (result.size < maxResults && tryPopFrom(bIdx, allowRelaxedArtistCap = false)) {
                // keep filling
            }
        }
        // Final graceful fallback for single-artist libraries where artist cap must relax
        for (bIdx in 0..2) {
            while (result.size < maxResults && tryPopFrom(bIdx, allowRelaxedArtistCap = true)) {
                // keep filling
            }
        }
        return result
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
        excludeOnlineTracks: Boolean = false,
        feedback: PersonalizationFeedbackSnapshot = PersonalizationFeedbackSnapshot()
    ): DownloadedTrack? {
        val currentKey = currentTrack?.let { PlayedSongHistory.buildSongKey(it.title, it.artist) }
        val excludedKeys = HashSet<String>(recentSongKeys.size + feedback.notInterestedSongKeys.size + 1).apply {
            addAll(recentSongKeys)
            addAll(feedback.notInterestedSongKeys)
            if (currentKey != null) add(currentKey)
        }

        val profile = buildTasteProfile(history = history, nowMs = nowMs, feedback = feedback)
        val playedLookup = profile.playedKeys

        fun isEligibleNonRecent(cand: DownloadedTrack, key: String): Boolean {
            if (excludeOnlineTracks && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(cand)) return false
            if (cand.id != 0L && cand.id == currentTrack?.id) return false
            if (excludedKeys.contains(key)) return false
            if (cand.id != 0L && recentTrackIds.contains(cand.id)) return false
            val primaryArtist = MusicSimilarityScorer.extractPrimaryArtistNorm(cand.artist)
            if (primaryArtist.isNotBlank() && primaryArtist in profile.notInterestedArtists) return false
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

        return ranked.firstOrNull { track ->
            val key = PlayedSongHistory.buildSongKey(track.title, track.artist)
            (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) &&
                track.id != currentTrack?.id && !excludedKeys.contains(key) && !recentTrackIds.contains(track.id)
        } ?: ranked.firstOrNull {
            it.id != currentTrack?.id &&
                (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it))
        } ?: cachedRecommendations.firstOrNull {
            val key = PlayedSongHistory.buildSongKey(it.title, it.artist)
            it.id != currentTrack?.id &&
                !recentTrackIds.contains(it.id) &&
                !excludedKeys.contains(key) &&
                (!excludeOnlineTracks || !com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(it))
        }
    }

    fun splitArtists(rawArtist: String): List<String> {
        if (rawArtist.length < 2) return computeSplitArtists(rawArtist)
        splitArtistsMemo[rawArtist]?.let { return it }
        val result = computeSplitArtists(rawArtist)
        if (splitArtistsMemo.size < SPLIT_ARTISTS_MEMO_CAP) {
            splitArtistsMemo[rawArtist] = result
        }
        return result
    }

    private fun computeSplitArtists(rawArtist: String): List<String> {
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

    internal fun normalizeText(input: String): String {
        if (input.length < 2) return computeNormalizedText(input)
        normalizeTextMemo[input]?.let { return it }
        val normalized = computeNormalizedText(input)
        if (normalizeTextMemo.size < NORMALIZE_TEXT_MEMO_CAP) {
            normalizeTextMemo[input] = normalized
        }
        return normalized
    }

    private fun computeNormalizedText(input: String): String {
        var start = 0
        var end = input.length
        while (start < end && input[start].isWhitespace()) start++
        while (end > start && input[end - 1].isWhitespace()) end--
        if (start >= end) return ""

        var hasNonAscii = false
        var needsRewrite = start > 0 || end < input.length
        var prevSpace = false
        for (i in start until end) {
            val c = input[i]
            val code = c.code
            if (code >= 128) {
                hasNonAscii = true
                needsRewrite = true
                break
            }
            if (c in 'A'..'Z') {
                needsRewrite = true
                prevSpace = false
            } else if (c == ' ') {
                if (prevSpace) needsRewrite = true
                prevSpace = true
            } else if (c.isWhitespace()) {
                needsRewrite = true
                prevSpace = true
            } else {
                prevSpace = false
            }
        }
        if (!needsRewrite) return input

        val source = if (hasNonAscii) input.substring(start, end).lowercase(Locale.ROOT) else input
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

    private fun isMeaningfulArtist(normArtist: String): Boolean =
        MusicSimilarityScorer.isMeaningfulArtist(normArtist)

    private fun isMeaningfulGenre(normGenre: String): Boolean =
        MusicSimilarityScorer.isMeaningfulGenre(normGenre)

    private fun isMeaningfulAlbum(normAlbum: String): Boolean =
        MusicSimilarityScorer.isMeaningfulAlbum(normAlbum)

    private fun circadianBucket(timestampMs: Long, tzOffsetMs: Long): Int {
        val localHours = (((timestampMs + tzOffsetMs) / 3_600_000L) % 24L).toInt().let {
            if (it < 0) it + 24 else it
        }
        return when (localHours) {
            in 5..11 -> 0
            in 12..17 -> 1
            in 18..22 -> 2
            else -> 3
        }
    }
}
