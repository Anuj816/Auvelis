package com.anuj.obsidian.data.remote.unified

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiMatchScoring
import kotlin.math.abs

/**
 * Pure cross-provider song matching: decides whether a search result from ANOTHER provider is
 * the SAME recording as an item whose native provider failed, and ranks the plausible ones.
 *
 * Deliberately free of Android / network / service dependencies so it is unit-testable on the
 * JVM and stays the single source of truth for every surface that substitutes a provider.
 */
internal object CrossProviderMatchScoring {

    const val MIN_TITLE_SCORE = 0.72
    const val MIN_ARTIST_SCORE = 0.58
    const val MAX_DURATION_DIFF_SECONDS = 25

    // A remaster is the same recording; the strict edition matcher would otherwise reject it.
    private val REMASTER_TOKEN_REGEX =
        Regex("""\bremaster(?:ed)?(?:\s+\d{4})?\b""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    data class ScoredCandidate(
        val item: SearchResultItem,
        val titleScore: Double,
        val artistScore: Double,
        val durationPenalty: Double,
        val score: Double
    )

    fun stripRemasterSuffix(title: String): String =
        title.replace(REMASTER_TOKEN_REGEX, " ").replace(MULTI_SPACE_REGEX, " ").trim()

    /**
     * Scores [candidate] against [target]; returns null when it is a different song or a
     * different edition (live/remix/instrumental/cover/...), never a partial match.
     */
    fun scoreCandidate(target: SearchResultItem, candidate: SearchResultItem): ScoredCandidate? {
        if (candidate.title.isBlank()) return null
        val targetMeta = UnifiedTrackNormalizer.normalizeItem(target)
        val candidateMeta = UnifiedTrackNormalizer.normalizeItem(candidate)

        if (!UnifiedTrackNormalizer.isRecordingCompatible(
                reqTitle = stripRemasterSuffix(targetMeta.displayTitle),
                reqArtist = targetMeta.displayArtist,
                reqAlbum = target.album,
                reqDurationSec = target.durationSeconds,
                reqIsrc = target.isrc,
                reqArtistId = target.artistId,
                candTitle = stripRemasterSuffix(candidateMeta.displayTitle),
                candArtist = candidateMeta.displayArtist,
                candAlbum = candidate.album,
                candDurationSec = candidate.durationSeconds,
                candIsrc = candidate.isrc,
                candArtistId = candidate.artistId
            )
        ) {
            return null
        }

        val titleScore = MusicApiMatchScoring.calculateTrackTitleMatchScore(
            targetMeta.coreTitle,
            candidateMeta.coreTitle
        )
        if (titleScore < MIN_TITLE_SCORE) return null

        val artistKnown = !MusicApiMatchScoring.isPlaceholderArtist(targetMeta.displayArtist)
        val artistScore = if (artistKnown) {
            MusicApiMatchScoring.matchArtistsWithSingerId(
                targetMeta.displayArtist,
                target.artistId,
                candidateMeta.displayArtist,
                candidate.artistId
            )
        } else {
            0.75
        }
        if (artistKnown && artistScore < MIN_ARTIST_SCORE) return null

        val durationPenalty = if (target.durationSeconds > 15 && candidate.durationSeconds > 15) {
            val diff = abs(target.durationSeconds - candidate.durationSeconds)
            if (diff > MAX_DURATION_DIFF_SECONDS) return null
            (diff / 40.0).coerceAtMost(0.35)
        } else {
            0.0
        }

        // Artist agreement weighs almost as much as the title, so an exact artist outranks a
        // fuzzy one whenever the titles are equally close.
        val score = (titleScore * 0.55) + (artistScore * 0.45) - durationPenalty
        return ScoredCandidate(
            item = candidate,
            titleScore = titleScore,
            artistScore = artistScore,
            durationPenalty = durationPenalty,
            score = score
        )
    }

    fun rankCandidates(
        target: SearchResultItem,
        candidates: List<SearchResultItem>
    ): List<ScoredCandidate> =
        candidates.asSequence()
            .mapNotNull { scoreCandidate(target, it) }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.score }
                    .thenBy { abs(it.item.durationSeconds - target.durationSeconds) }
            )
            .toList()

    fun selectBestCandidate(
        target: SearchResultItem,
        candidates: List<SearchResultItem>
    ): SearchResultItem? = rankCandidates(target, candidates).firstOrNull()?.item
}
