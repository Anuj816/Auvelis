package com.anuj.obsidian.util

import com.anuj.obsidian.data.model.DownloadedTrack
import java.util.Locale

/**
 * Fuzzy identity matching for "is this online result already in my library?".
 *
 * Online providers decorate titles ("(feat. X)", " - Remastered", "[Official Video]") and
 * format artists differently ("A & B" vs "A, B"), so exact title::artist keys miss most of
 * the time. Matching normalizes the title (dropping only decoration, not real title words)
 * and requires at least one shared artist token.
 */
internal object DownloadedTrackMatcher {

    private val BRACKETED = Regex("""[\(\[\{]([^\)\]\}]*)[\)\]\}]""")
    private val NON_ALNUM = Regex("""[^\p{L}\p{Nd}]+""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val ARTIST_SPLIT = Regex(
        """\s*(?:,|&|/|\+|;|\bfeat\.?\b|\bft\.?\b|\bwith\b|\band\b)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val PLACEHOLDER_ARTISTS = setOf(
        "unknown artist", "unknown", "various artists", "various", ""
    )

    /** Bracket/dash contents that are release decoration rather than part of the title. */
    private val DECORATION = Regex(
        """^(?:feat\.?|ft\.?|with\b|prod\.?|remaster|live|version|official|video|audio|lyric|edit|mix|deluxe|acoustic|instrumental|demo|bonus|radio|remix|mono|stereo|hd|hq|\d{4}\b)""",
        RegexOption.IGNORE_CASE
    )

    private fun isDecoration(text: String): Boolean = DECORATION.containsMatchIn(text.trim())

    fun normalizeTitle(raw: String): String {
        var s = raw.lowercase(Locale.ROOT)
        s = BRACKETED.replace(s) { m ->
            if (isDecoration(m.groupValues[1])) " " else m.value
        }
        val dash = s.lastIndexOf(" - ")
        if (dash > 0 && isDecoration(s.substring(dash + 3))) {
            s = s.substring(0, dash)
        }
        return NON_ALNUM.replace(s, " ").trim().replace(MULTI_SPACE, " ")
    }

    fun artistTokens(raw: String): Set<String> {
        val cleaned = raw.lowercase(Locale.ROOT).trim()
        if (cleaned in PLACEHOLDER_ARTISTS) return emptySet()
        return ARTIST_SPLIT.split(cleaned)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()
    }

    /** True when titles normalize equal and the artists are compatible. */
    fun matches(queryTitle: String, queryArtist: String, candidate: DownloadedTrack): Boolean {
        if (normalizeTitle(queryTitle) != normalizeTitle(candidate.title)) return false
        val queryTokens = artistTokens(queryArtist)
        val candidateTokens = artistTokens(candidate.artist)
        if (queryTokens.isEmpty() || candidateTokens.isEmpty()) return true
        return queryTokens.any { q ->
            candidateTokens.any { c -> c == q || c.contains(q) || q.contains(c) }
        }
    }
}

/**
 * Immutable lookup over the library: exact title::artist first, then normalized-title
 * candidates filtered by artist compatibility.
 */
internal class DownloadedTrackIndex(tracks: List<DownloadedTrack>) {

    // Exposed read-only: the exact-key lookup flow reuses this instead of
    // rebuilding an identical map from the library on every emission.
    val exact: Map<String, DownloadedTrack>
    private val byNormalizedTitle: Map<String, List<DownloadedTrack>>

    init {
        val exactMap = HashMap<String, DownloadedTrack>((tracks.size * 4) / 3 + 1)
        val titleMap = HashMap<String, MutableList<DownloadedTrack>>()
        for (track in tracks) {
            exactMap[matchKey(track.title, track.artist)] = track
            titleMap.getOrPut(DownloadedTrackMatcher.normalizeTitle(track.title)) { ArrayList(2) }
                .add(track)
        }
        exact = exactMap
        byNormalizedTitle = titleMap
    }

    fun find(title: String, artist: String): DownloadedTrack? {
        exact[matchKey(title, artist)]?.let { return it }
        val candidates = byNormalizedTitle[DownloadedTrackMatcher.normalizeTitle(title)] ?: return null
        return candidates.firstOrNull { DownloadedTrackMatcher.matches(title, artist, it) }
    }

    private fun matchKey(title: String, artist: String): String =
        "${title.trim().lowercase(Locale.ROOT)}::${artist.trim().lowercase(Locale.ROOT)}"
}
