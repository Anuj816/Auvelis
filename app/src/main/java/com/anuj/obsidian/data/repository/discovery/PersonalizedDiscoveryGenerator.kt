package com.anuj.obsidian.data.repository.discovery

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.repository.RecommendationEngine
import com.anuj.obsidian.data.repository.RecommendedTrackItem
import com.anuj.obsidian.data.repository.TasteProfile
import kotlin.math.abs

@Immutable
data class DailyMixCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val clusterBasis: String,
    val accentIndex: Int,
    val tracks: List<DownloadedTrack>
)

@Immutable
data class BecauseYouListenShelf(
    val id: String,
    val title: String,
    val subtitle: String,
    val anchorLabel: String,
    val tracks: List<DownloadedTrack>
)

@Immutable
data class SongRadioPlaylist(
    val seedTrack: DownloadedTrack,
    val title: String,
    val subtitle: String,
    val tracks: List<DownloadedTrack>
)

@Immutable
data class PersonalizedDiscoveryBundle(
    val discoverForYou: List<RecommendedTrackItem> = emptyList(),
    val discoverSubtitle: String = "Play songs to personalize your recommendations",
    val dailyMixes: List<DailyMixCollection> = emptyList(),
    val becauseYouListenTo: List<BecauseYouListenShelf> = emptyList(),
    val hiddenGems: List<RecommendedTrackItem> = emptyList(),
    val seedArtists: List<String> = emptyList(),
    val seedGenres: List<String> = emptyList(),
    val isOfflineFallback: Boolean = false
)

data class DiscoveryQualityMetrics(
    val rankingRelevance: Float,
    val artistDiversity: Float,
    val noveltyRatio: Float,
    val repeatRate: Float,
    val completionRate: Float,
    val skipRate: Float
)

/**
 * Generates Auvelis's five distinct personalised discovery experiences without copying proprietary
 * algorithms or hardcoding static genre lists:
 *  A. Discover for You (adaptive explore/exploit blend)
 *  B. Daily Mixes (2–5 dynamic clusters derived strictly from user's real listening & library)
 *  C. Song Radio (coherent sequence around a seed track with smooth energy/BPM flow when available)
 *  D. Because You Listen To (anchor artist / album / track shelves with clear explanations)
 *  E. Hidden Gems (lesser-played / deep-cut tracks matching user taste, never random unrelated noise)
 */
object PersonalizedDiscoveryGenerator {

    fun generateBundle(
        history: List<PlayedSongHistory>,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack> = emptyList(),
        currentlyPlaying: DownloadedTrack? = null,
        favoriteTracks: List<DownloadedTrack> = emptyList(),
        playlistTracks: List<DownloadedTrack> = emptyList(),
        searchQueries: List<String> = emptyList(),
        feedback: PersonalizationFeedbackSnapshot = PersonalizationFeedbackSnapshot(),
        offlineMode: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): PersonalizedDiscoveryBundle {
        val profile = RecommendationEngine.buildTasteProfile(
            history = history,
            nowMs = nowMs,
            favoriteTracks = favoriteTracks,
            playlistTracks = playlistTracks,
            searchQueries = searchQueries,
            feedback = feedback
        )
        return generateBundleWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = onlineCandidates,
            currentlyPlaying = currentlyPlaying,
            offlineMode = offlineMode,
            nowMs = nowMs
        )
    }

    /**
     * Bundle generation from a prebuilt [TasteProfile]. The ViewModel builds the
     * profile in its own distinct-until-changed stage, so pool/current-track
     * churn re-runs only this scoring core — never the profile rebuild.
     */
    fun generateBundleWithProfile(
        profile: TasteProfile,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack> = emptyList(),
        currentlyPlaying: DownloadedTrack? = null,
        offlineMode: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): PersonalizedDiscoveryBundle {
        val effectiveOnline = if (offlineMode) emptyList() else onlineCandidates

        // Single per-pass IdentityHashMap so each track's artists, genre, album, variant, BPM, key,
        // language hint, and canonical identity are parsed ONCE and shared across all 4 shelves.
        val preparedCache = java.util.IdentityHashMap<DownloadedTrack, PreparedTrackFeatures>(
            (libraryTracks.size + effectiveOnline.size + 4).coerceAtLeast(16)
        )

        val mergedPool = buildMergedPlayablePool(
            libraryTracks = libraryTracks,
            onlineCandidates = effectiveOnline,
            profile = profile,
            excludeOnline = offlineMode,
            preparedCache = preparedCache
        )

        val discoverResult = RecommendationEngine.generateRecommendationsWithProfile(
            profile = profile,
            libraryTracks = libraryTracks,
            onlineCandidates = effectiveOnline,
            currentlyPlaying = currentlyPlaying,
            maxResults = 20,
            nowMs = nowMs,
            excludeOnlineTracks = offlineMode,
            preparedFeaturesCache = preparedCache
        )

        val dailyMixes = buildDynamicDailyMixes(
            profile = profile,
            pool = mergedPool,
            nowMs = nowMs
        )

        val becauseShelves = buildBecauseYouListenShelves(
            profile = profile,
            pool = mergedPool,
            currentlyPlaying = currentlyPlaying,
            preparedCache = preparedCache
        )

        val featuredCanonicals = HashSet<String>(8).apply {
            val limit = minOf(6, discoverResult.tracks.size)
            for (i in 0 until limit) {
                val t = discoverResult.tracks[i]
                val f = preparedCache[t] ?: MusicSimilarityScorer.prepareFeatures(t)
                add(f.canonicalIdentity)
            }
        }
        val hiddenGems = buildHiddenGems(
            profile = profile,
            pool = mergedPool,
            alreadyFeatured = featuredCanonicals
        )

        return PersonalizedDiscoveryBundle(
            discoverForYou = discoverResult.scoredItems,
            discoverSubtitle = discoverResult.subtitle,
            dailyMixes = dailyMixes,
            becauseYouListenTo = becauseShelves,
            hiddenGems = hiddenGems,
            seedArtists = profile.topSeedArtists,
            seedGenres = profile.topSeedGenres,
            isOfflineFallback = offlineMode || effectiveOnline.isEmpty()
        )
    }

    /**
     * Builds a coherent Song Radio queue around [seedTrack] with multi-dimensional similarity,
     * diversity spacing, repetition control, and smooth BPM/loudness transitions when real audio
     * metadata is available.
     */
    fun buildSongRadio(
        seedTrack: DownloadedTrack,
        history: List<PlayedSongHistory>,
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack> = emptyList(),
        feedback: PersonalizationFeedbackSnapshot = PersonalizationFeedbackSnapshot(),
        offlineMode: Boolean = false,
        maxTracks: Int = 25,
        nowMs: Long = System.currentTimeMillis()
    ): SongRadioPlaylist {
        val effectiveOnline = if (offlineMode) emptyList() else onlineCandidates
        val profile = RecommendationEngine.buildTasteProfile(
            history = history,
            nowMs = nowMs,
            feedback = feedback
        )
        val seedFeatures = MusicSimilarityScorer.prepareFeatures(seedTrack)
        val seedCanonical = seedFeatures.canonicalIdentity
        val preparedCache = java.util.IdentityHashMap<DownloadedTrack, PreparedTrackFeatures>(
            (libraryTracks.size + effectiveOnline.size + 2).coerceAtLeast(16)
        )
        val rawPool = buildMergedPlayablePool(
            libraryTracks = libraryTracks,
            onlineCandidates = effectiveOnline,
            profile = profile,
            excludeOnline = offlineMode,
            preparedCache = preparedCache
        )
        val pool = ArrayList<PreparedTrackFeatures>(rawPool.size)
        for (i in rawPool.indices) {
            val f = rawPool[i]
            if (f.canonicalIdentity == seedCanonical || (f.track.id > 0L && f.track.id == seedTrack.id)) continue
            pool.add(f)
        }

        if (pool.isEmpty()) {
            return SongRadioPlaylist(
                seedTrack = seedTrack,
                title = "${seedTrack.title} Radio",
                subtitle = "Built around ${seedTrack.artist.ifBlank { seedTrack.title }}",
                tracks = listOf(seedTrack)
            )
        }

        val maxArtistWeight = profile.artistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f

        class RadioCandidate(
            val features: PreparedTrackFeatures,
            val combinedScore: Float
        )

        val scored = ArrayList<RadioCandidate>(pool.size)
        for (i in pool.indices) {
            val candFeatures = pool[i]
            val sim = MusicSimilarityScorer.computeSimilarity(seedFeatures, candFeatures)
            val tasteBoost = ((profile.artistWeights[candFeatures.primaryArtistNorm] ?: 0f) / maxArtistWeight) * 0.25f
            val past = profile.playedKeys[candFeatures.songKey]
            val skipPenalty = if (past != null && past.skipCount > past.completedCount) {
                ((past.skipCount - past.completedCount) * 0.22f).coerceAtMost(0.75f)
            } else {
                0f
            }
            val recentPenalty = if (past != null && (nowMs - past.lastPlayedTimestamp) in 0L..1_800_000L) {
                0.35f
            } else {
                0f
            }
            val total = sim.score * (0.65f + 0.35f * sim.confidence) + tasteBoost - skipPenalty - recentPenalty
            scored.add(RadioCandidate(candFeatures, total))
        }
        scored.sortByDescending { it.combinedScore }

        // Smooth sequential greedy walk from seedTrack: balances relevance, artist diversity,
        // and smooth BPM / loudness progression whenever real metadata is present.
        val takeLimit = minOf(scored.size, (maxTracks * 3).coerceAtLeast(40))
        val remaining = ArrayList<RadioCandidate>(takeLimit)
        for (i in 0 until takeLimit) remaining.add(scored[i])

        val ordered = ArrayList<DownloadedTrack>(maxTracks + 1)
        ordered.add(seedTrack)

        val artistCounts = HashMap<String, Int>()
        val seedPrimary = seedFeatures.primaryArtistNorm
        if (seedPrimary.isNotBlank()) artistCounts[seedPrimary] = 1
        var prevFeatures = seedFeatures

        while (ordered.size < maxTracks && remaining.isNotEmpty()) {
            var bestIdx = -1
            var bestStepScore = Float.NEGATIVE_INFINITY
            val prevArtist = prevFeatures.primaryArtistNorm
            val pBpm = prevFeatures.validBpm
            val pLufs = prevFeatures.validLufs

            for (i in remaining.indices) {
                val cand = remaining[i]
                val candFeatures = cand.features
                val candArtist = candFeatures.primaryArtistNorm
                val count = artistCounts[candArtist] ?: 0
                val backToBackPenalty = if (candArtist.isNotBlank() && candArtist == prevArtist) 0.55f else 0f
                val capPenalty = if (candArtist.isNotBlank() && count >= 2) 0.45f * (count - 1) else 0f

                // Smooth BPM & loudness continuity ONLY when both adjacent tracks carry real metadata
                var transitionBonus = 0f
                val cBpm = candFeatures.validBpm
                if (pBpm != null && cBpm != null) {
                    val delta = abs(pBpm - cBpm)
                    if (delta <= 16f) transitionBonus += (1f - delta / 16f) * 0.22f
                }
                val cLufs = candFeatures.validLufs
                if (pLufs != null && cLufs != null) {
                    val delta = abs(pLufs - cLufs)
                    if (delta <= 5f) transitionBonus += (1f - delta / 5f) * 0.14f
                }

                val stepScore = cand.combinedScore + transitionBonus - backToBackPenalty - capPenalty
                if (stepScore > bestStepScore) {
                    bestStepScore = stepScore
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            val chosen = remaining.removeAt(bestIdx)
            ordered.add(chosen.features.track)
            val chosenArtist = chosen.features.primaryArtistNorm
            if (chosenArtist.isNotBlank()) {
                artistCounts[chosenArtist] = (artistCounts[chosenArtist] ?: 0) + 1
            }
            prevFeatures = chosen.features
        }

        val subtitle = buildString {
            append("Similar to ")
            append(seedTrack.title)
            val artist = seedTrack.artist.trim()
            if (artist.isNotBlank() && !artist.equals("Unknown Artist", ignoreCase = true)) {
                append(" by ")
                append(artist)
            }
        }
        return SongRadioPlaylist(
            seedTrack = seedTrack,
            title = "${seedTrack.title} Radio",
            subtitle = subtitle,
            tracks = ordered
        )
    }

    /**
     * Dynamically builds 2–5 Daily Mixes clustered strictly from the user's actual listening history
     * and library affinities — zero hardcoded genre lists.
     */
    private fun buildDynamicDailyMixes(
        profile: TasteProfile,
        pool: List<PreparedTrackFeatures>,
        nowMs: Long
    ): List<DailyMixCollection> {
        if (pool.size < 4) return emptyList()

        // Discover natural clusters from real listening affinities (top genres + top artists)
        data class ClusterSeed(
            val key: String,
            val label: String,
            val isGenre: Boolean,
            val seedArtists: Set<String>,
            val seedGenre: String?,
            val weight: Float
        )

        val seeds = ArrayList<ClusterSeed>()
        val usedArtistsInSeeds = HashSet<String>()

        // 1. Cluster by actual genres discovered in user's history/library
        val genreGroups = HashMap<String, ArrayList<PreparedTrackFeatures>>()
        val artistGroupsMap = HashMap<String, ArrayList<PreparedTrackFeatures>>()
        for (i in pool.indices) {
            val f = pool[i]
            if (f.meaningfulGenre) {
                genreGroups.getOrPut(f.genreNorm) { ArrayList() }.add(f)
            }
            if (f.primaryArtistNorm.isNotBlank()) {
                artistGroupsMap.getOrPut(f.primaryArtistNorm) { ArrayList() }.add(f)
            }
        }

        val rankedGenres = genreGroups.entries
            .filter { it.value.size >= 3 }
            .sortedByDescending { (genre, list) ->
                (profile.genreWeights[genre] ?: 0f) * 2.5f + list.size.toFloat() * 0.35f
            }
            .take(5)

        for ((genreNorm, tracksInGenre) in rankedGenres) {
            val displayGenre = profile.genreDisplayNames[genreNorm]
                ?: tracksInGenre.firstOrNull()?.track?.genre?.trim().orEmpty()
            val genreArtistCounts = HashMap<String, Int>()
            for (i in tracksInGenre.indices) {
                val p = tracksInGenre[i].primaryArtistNorm
                if (p.isNotBlank()) genreArtistCounts[p] = (genreArtistCounts[p] ?: 0) + 1
            }
            val topArtistsInGenre = genreArtistCounts.entries
                .sortedByDescending { (art, count) -> (profile.artistWeights[art] ?: 0f) + count * 0.5f }
                .take(4)
                .map { it.key }
                .toSet()
            seeds.add(
                ClusterSeed(
                    key = "genre_$genreNorm",
                    label = displayGenre,
                    isGenre = true,
                    seedArtists = topArtistsInGenre,
                    seedGenre = genreNorm,
                    weight = (profile.genreWeights[genreNorm] ?: 0f) + tracksInGenre.size * 0.3f
                )
            )
            usedArtistsInSeeds.addAll(topArtistsInGenre)
        }

        // 2. Also cluster by dominant artist cohorts (for libraries with missing or uniform genres)
        val artistGroups = artistGroupsMap.entries
            .sortedByDescending { (art, list) -> (profile.artistWeights[art] ?: 0f) * 2f + list.size * 0.4f }

        if (seeds.size < 4 && artistGroups.size >= 2) {
            val unclusteredArtists = artistGroups.filter { it.key !in usedArtistsInSeeds }
            val sourceGroups = if (unclusteredArtists.size >= 2) unclusteredArtists else artistGroups
            val chunkSize = if (sourceGroups.size >= 6) 2 else 1
            var idx = 0
            while (idx < sourceGroups.size && seeds.size < 5) {
                val slice = sourceGroups.subList(idx, minOf(idx + chunkSize, sourceGroups.size))
                val cohortArtists = slice.map { it.key }.toSet()
                val primaryDisplay = slice.mapNotNull { (art, tracks) ->
                    profile.artistDisplayNames[art]
                        ?: tracks.firstOrNull()?.rawArtists?.firstOrNull()
                }
                if (primaryDisplay.isNotEmpty()) {
                    seeds.add(
                        ClusterSeed(
                            key = "artist_${cohortArtists.joinToString("_")}",
                            label = primaryDisplay.joinToString(" & "),
                            isGenre = false,
                            seedArtists = cohortArtists,
                            seedGenre = null,
                            weight = slice.sumOf { ((profile.artistWeights[it.key] ?: 0f) + it.value.size).toDouble() }.toFloat()
                        )
                    )
                }
                idx += chunkSize
            }
        }

        if (seeds.isEmpty()) return emptyList()

        val maxMixes = minOf(5, seeds.size)
        val mixes = ArrayList<DailyMixCollection>(maxMixes)
        val globallyUsedCanonicals = HashSet<String>()

        class ScoredMixCandidate(val features: PreparedTrackFeatures, val affinity: Float)

        for (mixIdx in 0 until maxMixes) {
            val seed = seeds[mixIdx]
            val candidatesForMix = ArrayList<ScoredMixCandidate>()
            for (i in pool.indices) {
                val f = pool[i]
                var affinity = 0f
                if (seed.seedGenre != null && f.genreNorm == seed.seedGenre) affinity += 3.2f
                if (f.artistNorms.any { it in seed.seedArtists }) affinity += 3.5f
                if (affinity <= 0f) continue

                if (f.canonicalIdentity in globallyUsedCanonicals) affinity -= 1.6f
                val past = profile.playedKeys[f.songKey]
                if (past != null) {
                    if (past.skipCount > past.completedCount + 1) affinity -= 2.4f
                    if ((nowMs - past.lastPlayedTimestamp) in 0L..3_600_000L) affinity -= 1.2f
                } else {
                    affinity += 0.65f
                }
                candidatesForMix.add(ScoredMixCandidate(f, affinity))
            }
            candidatesForMix.sortByDescending { it.affinity }

            val picked = ArrayList<DownloadedTrack>(12)
            val pickedFeaturedNames = LinkedHashSet<String>(4)
            val mixArtistCounts = HashMap<String, Int>()
            val mixCanonicals = HashSet<String>(16)
            for (i in candidatesForMix.indices) {
                val f = candidatesForMix[i].features
                val canonical = f.canonicalIdentity
                if (canonical in mixCanonicals) continue
                val primary = f.primaryArtistNorm
                val count = mixArtistCounts[primary] ?: 0
                if (primary.isNotBlank() && count >= 3 && candidatesForMix.size > 8) continue
                mixCanonicals.add(canonical)
                globallyUsedCanonicals.add(canonical)
                if (primary.isNotBlank()) mixArtistCounts[primary] = count + 1
                picked.add(f.track)
                if (pickedFeaturedNames.size < 3 && primary.isNotBlank()) {
                    val display = f.rawArtists.firstOrNull()?.trim()
                    if (!display.isNullOrBlank()) pickedFeaturedNames.add(display)
                }
                if (picked.size >= 12) break
            }

            if (picked.size < 2) continue

            val featuredArtistNames = pickedFeaturedNames.toList()
            val mixSubtitle = when {
                featuredArtistNames.size >= 2 -> "${featuredArtistNames.joinToString(", ")} & more"
                featuredArtistNames.size == 1 -> "${featuredArtistNames[0]} & similar vibes"
                else -> seed.label
            }
            val mixNumber = mixes.size + 1
            mixes.add(
                DailyMixCollection(
                    id = "daily_mix_${mixNumber}_${seed.key}",
                    title = "Daily Mix $mixNumber",
                    subtitle = mixSubtitle,
                    clusterBasis = seed.label,
                    accentIndex = (mixNumber - 1) % 5,
                    tracks = picked
                )
            )
        }

        // Guarantee at least 2 distinct mixes whenever the user has >= 6 playable tracks across >= 2 artists/clusters
        if (mixes.size == 1 && pool.size >= 6) {
            val remaining = ArrayList<DownloadedTrack>(12)
            val namesSet = LinkedHashSet<String>(4)
            for (i in pool.indices) {
                val f = pool[i]
                if (f.canonicalIdentity in globallyUsedCanonicals) continue
                remaining.add(f.track)
                if (namesSet.size < 3 && f.primaryArtistNorm.isNotBlank()) {
                    val display = f.rawArtists.firstOrNull()?.trim()
                    if (!display.isNullOrBlank()) namesSet.add(display)
                }
                if (remaining.size >= 12) break
            }
            if (remaining.size >= 2) {
                val names = namesSet.toList()
                mixes.add(
                    DailyMixCollection(
                        id = "daily_mix_2_discovery",
                        title = "Daily Mix 2",
                        subtitle = if (names.isNotEmpty()) "${names.joinToString(", ")} & more" else "More from your collection",
                        clusterBasis = "Discovery Blend",
                        accentIndex = 1,
                        tracks = remaining
                    )
                )
            }
        }

        return mixes
    }

    /**
     * Builds "Because you listen to <Artist / Track>" shelves with explicit rationale.
     */
    /**
     * Selection with an internet quota: online candidates must not be crowded
     * out by same-artist library tracks (which match the anchor near-perfectly
     * and otherwise fill every slot). Caps local picks at ~60% when online
     * options exist, then backfills by score.
     */
    private fun selectMixedOnlineBlend(
        scored: List<Pair<DownloadedTrack, Float>>,
        limit: Int
    ): List<DownloadedTrack> {
        if (scored.isEmpty()) return emptyList()
        fun isOnline(track: DownloadedTrack) =
            com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)
        val onlineFlags = scored.map { isOnline(it.first) }
        if (onlineFlags.none { it }) {
            return scored.take(limit).map { it.first }
        }
        val maxLocal = maxOf(1, (limit * 0.6f).toInt())
        val result = ArrayList<DownloadedTrack>(minOf(limit, scored.size))
        val chosenKeys = HashSet<String>(limit * 2)
        var localCount = 0
        for (i in scored.indices) {
            if (result.size >= limit) break
            val online = onlineFlags[i]
            val track = scored[i].first
            if (!online && localCount >= maxLocal) continue
            if (!online) localCount++
            if (chosenKeys.add("${track.id}|${track.localFilePath}|${track.title}")) result.add(track)
        }
        if (result.size < limit) {
            for ((track, _) in scored) {
                if (result.size >= limit) break
                if (chosenKeys.add("${track.id}|${track.localFilePath}|${track.title}")) result.add(track)
            }
        }
        return result
    }

    private fun buildBecauseYouListenShelves(
        profile: TasteProfile,
        pool: List<PreparedTrackFeatures>,
        currentlyPlaying: DownloadedTrack?,
        preparedCache: MutableMap<DownloadedTrack, PreparedTrackFeatures>
    ): List<BecauseYouListenShelf> {
        if (pool.size < 3) return emptyList()
        val shelves = ArrayList<BecauseYouListenShelf>(3)

        // Shelf 1 & 2: Anchor top artists from real taste profile
        val artistLimit = minOf(2, profile.topSeedArtists.size)
        for (aIdx in 0 until artistLimit) {
            val artistDisplay = profile.topSeedArtists[aIdx]
            val anchorNorm = MusicSimilarityScorer.normalizeToken(artistDisplay)
            var anchorSample: PreparedTrackFeatures? = null
            var anchorGenre: String? = null
            for (i in pool.indices) {
                val f = pool[i]
                if (anchorNorm in f.artistNorms) {
                    if (anchorSample == null) anchorSample = f
                    if (anchorGenre == null && f.meaningfulGenre) anchorGenre = f.genreNorm
                    if (anchorGenre != null) break
                }
            }

            val scored = ArrayList<Pair<DownloadedTrack, Float>>()
            for (i in pool.indices) {
                val cand = pool[i]
                val sameArtist = anchorNorm in cand.artistNorms
                val sim = anchorSample?.let { MusicSimilarityScorer.computeSimilarity(it, cand) }
                val sameGenre = anchorGenre != null && cand.meaningfulGenre && cand.genreNorm == anchorGenre

                val relevance = when {
                    sameArtist -> 3.0f + (sim?.score ?: 0.5f)
                    sim != null && sim.score >= 0.42f -> sim.score * 2.6f * (0.7f + 0.3f * sim.confidence)
                    sameGenre -> 1.45f
                    else -> 0f
                }
                if (relevance >= 0.9f) {
                    scored.add(cand.track to relevance)
                }
            }
            scored.sortByDescending { it.second }
            val related = selectMixedOnlineBlend(scored, 12)

            if (related.size >= 2) {
                shelves.add(
                    BecauseYouListenShelf(
                        id = "because_artist_$anchorNorm",
                        title = "Because you listen to $artistDisplay",
                        subtitle = "Tracks by $artistDisplay and closely matching artists",
                        anchorLabel = artistDisplay,
                        tracks = related
                    )
                )
            }
        }

        // Optional Shelf 3: Anchor on current playing track or top seed track
        val anchorTrack = currentlyPlaying ?: profile.topSeedTrack?.toDownloadedTrack()
        if (anchorTrack != null && anchorTrack.title.isNotBlank() && shelves.size < 3) {
            val anchorFeatures = preparedCache.getOrPut(anchorTrack) {
                MusicSimilarityScorer.prepareFeatures(anchorTrack)
            }
            val anchorCanonical = anchorFeatures.canonicalIdentity
            val scored = ArrayList<Pair<DownloadedTrack, Float>>()
            for (i in pool.indices) {
                val cand = pool[i]
                if (cand.canonicalIdentity == anchorCanonical) continue
                val sim = MusicSimilarityScorer.computeSimilarity(anchorFeatures, cand)
                if (sim.score >= 0.35f) {
                    scored.add(cand.track to (sim.score * (0.7f + 0.3f * sim.confidence)))
                }
            }
            scored.sortByDescending { it.second }
            val similarTracks = selectMixedOnlineBlend(scored, 12)

            if (similarTracks.size >= 2) {
                shelves.add(
                    BecauseYouListenShelf(
                        id = "because_track_${anchorCanonical.hashCode()}",
                        title = "More like ${anchorTrack.title}",
                        subtitle = "Matched on artist, genre, mood and sound",
                        anchorLabel = anchorTrack.title,
                        tracks = similarTracks
                    )
                )
            }
        }

        return shelves
    }

    /**
     * Surfaces lesser-played / zero-play deep cuts that genuinely align with the user's taste
     * profile — never random unrelated tracks.
     */
    private fun buildHiddenGems(
        profile: TasteProfile,
        pool: List<PreparedTrackFeatures>,
        alreadyFeatured: Set<String>
    ): List<RecommendedTrackItem> {
        if (pool.isEmpty()) return emptyList()
        val maxArtistWeight = profile.artistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxGenreWeight = profile.genreWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxAlbumWeight = profile.albumWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f

        class GemCandidate(val item: RecommendedTrackItem, val primaryArtistNorm: String)

        val gems = ArrayList<GemCandidate>()
        for (i in pool.indices) {
            val f = pool[i]
            if (f.canonicalIdentity in alreadyFeatured) continue
            val past = profile.playedKeys[f.songKey]
            // Must be lesser-played (0–1 plays) and not skipped
            if (past != null && (past.playCount > 1 || past.skipCount > 0)) continue
            if (f.variant == RecordingVariant.KARAOKE) continue

            var bestArtistWeight = 0f
            var matchedArtistNorm: String? = null
            for (a in f.artistNorms) {
                val w = profile.artistWeights[a] ?: 0f
                if (w > 0f && matchedArtistNorm == null) matchedArtistNorm = a
                if (w > bestArtistWeight) bestArtistWeight = w
            }
            val genreWeight = if (f.meaningfulGenre) profile.genreWeights[f.genreNorm] ?: 0f else 0f
            val albumWeight = if (f.meaningfulAlbum) profile.albumWeights[f.albumNorm] ?: 0f else 0f

            val tasteMatchScore = (bestArtistWeight / maxArtistWeight) * 3.4f +
                (genreWeight / maxGenreWeight) * 2.2f +
                (albumWeight / maxAlbumWeight) * 1.4f

            // When user has taste signals, strictly require genuine taste alignment (no random noise)
            if (profile.hasPersonalizedSignals && tasteMatchScore < 0.45f) continue

            val confidence = f.metadataRichnessConfidence
            val unplayedBonus = if (past == null) 1.2f else 0.45f
            val totalScore = (tasteMatchScore + unplayedBonus) * (0.75f + 0.25f * confidence)

            val matchedArtist = matchedArtistNorm?.let { profile.artistDisplayNames[it] }
            val reason = when {
                matchedArtist != null -> "Deep cut from $matchedArtist"
                genreWeight > 0f -> "Unplayed ${profile.genreDisplayNames[f.genreNorm] ?: f.track.genre} gem"
                else -> "Hidden gem in your library"
            }
            gems.add(
                GemCandidate(
                    item = RecommendedTrackItem(
                        track = f.track,
                        bucket = DiscoveryBucket.ADJACENT,
                        score = totalScore,
                        confidence = confidence,
                        reason = reason
                    ),
                    primaryArtistNorm = f.primaryArtistNorm
                )
            )
        }

        gems.sortByDescending { it.item.score }
        // Artist spacing for hidden gems too
        val finalGems = ArrayList<RecommendedTrackItem>(12)
        val counts = HashMap<String, Int>()
        for (i in gems.indices) {
            val gem = gems[i]
            val primary = gem.primaryArtistNorm
            val count = counts[primary] ?: 0
            if (primary.isNotBlank() && count >= 2 && gems.size > 10) continue
            if (primary.isNotBlank()) counts[primary] = count + 1
            finalGems.add(gem.item)
            if (finalGems.size >= 12) break
        }
        return finalGems
    }

    private fun buildMergedPlayablePool(
        libraryTracks: List<DownloadedTrack>,
        onlineCandidates: List<DownloadedTrack>,
        profile: TasteProfile,
        excludeOnline: Boolean,
        preparedCache: MutableMap<DownloadedTrack, PreparedTrackFeatures>
    ): List<PreparedTrackFeatures> {
        val byCanonical = LinkedHashMap<String, PreparedTrackFeatures>(libraryTracks.size + onlineCandidates.size)

        fun accept(track: DownloadedTrack, isOnline: Boolean) {
            if (track.title.isBlank()) return
            if (excludeOnline && com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper.isOnlineTrack(track)) return
            if (!isOnline && !track.hasPlayableSource() && track.localFilePath.isBlank()) return
            val features = preparedCache.getOrPut(track) { MusicSimilarityScorer.prepareFeatures(track) }
            if (features.songKey in profile.notInterestedSongKeys) return
            val primaryArtist = features.primaryArtistNorm
            if (primaryArtist.isNotBlank() && primaryArtist in profile.notInterestedArtists) return
            val canonical = features.canonicalIdentity
            val existing = byCanonical[canonical]
            if (existing == null || (track.id > 0L && existing.track.id <= 0L)) {
                byCanonical[canonical] = features
            }
        }

        for (i in libraryTracks.indices) accept(libraryTracks[i], isOnline = false)
        for (i in onlineCandidates.indices) accept(onlineCandidates[i], isOnline = true)
        return ArrayList(byCanonical.values)
    }

    /**
     * Evaluates objective recommendation quality metrics over a generated track list and user
     * listening history: relevance, artist diversity, novelty, repeat rate, completion & skip rates.
     */
    fun evaluateQualityMetrics(
        recommendedTracks: List<DownloadedTrack>,
        profile: TasteProfile,
        history: List<PlayedSongHistory>
    ): DiscoveryQualityMetrics {
        if (recommendedTracks.isEmpty()) {
            return DiscoveryQualityMetrics(0f, 0f, 0f, 0f, 0f, 0f)
        }
        val maxArtist = profile.artistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxGenre = profile.genreWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f

        var relevanceSum = 0f
        var novelCount = 0
        val seenCanonicals = HashSet<String>(recommendedTracks.size)
        var duplicateCount = 0
        val uniqueArtists = HashSet<String>()

        for (track in recommendedTracks) {
            val canonical = MusicSimilarityScorer.canonicalTrackIdentity(track.title, track.artist, track.album)
            if (!seenCanonicals.add(canonical)) duplicateCount++
            val primaryArtist = MusicSimilarityScorer.extractPrimaryArtistNorm(track.artist)
            if (primaryArtist.isNotBlank()) uniqueArtists.add(primaryArtist)

            val songKey = PlayedSongHistory.buildSongKey(track.title, track.artist)
            if (!profile.playedKeys.containsKey(songKey)) novelCount++

            val artistAff = ((profile.artistWeights[primaryArtist] ?: 0f) / maxArtist).coerceIn(0f, 1f)
            val genreNorm = MusicSimilarityScorer.normalizeToken(track.genre)
            val genreAff = ((profile.genreWeights[genreNorm] ?: 0f) / maxGenre).coerceIn(0f, 1f)
            relevanceSum += maxOf(artistAff, genreAff)
        }

        val totalPlays = history.sumOf { it.playCount }.coerceAtLeast(1).toFloat()
        val totalCompletions = history.sumOf { it.completedCount }.toFloat()
        val totalSkips = history.sumOf { it.skipCount }.toFloat()

        return DiscoveryQualityMetrics(
            rankingRelevance = (relevanceSum / recommendedTracks.size).coerceIn(0f, 1f),
            artistDiversity = (uniqueArtists.size.toFloat() / recommendedTracks.size.toFloat()).coerceIn(0f, 1f),
            noveltyRatio = (novelCount.toFloat() / recommendedTracks.size.toFloat()).coerceIn(0f, 1f),
            repeatRate = (duplicateCount.toFloat() / recommendedTracks.size.toFloat()).coerceIn(0f, 1f),
            completionRate = (totalCompletions / totalPlays).coerceIn(0f, 1f),
            skipRate = (totalSkips / totalPlays).coerceIn(0f, 1f)
        )
    }
}
