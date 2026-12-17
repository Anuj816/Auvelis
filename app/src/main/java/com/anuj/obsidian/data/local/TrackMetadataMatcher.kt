package com.anuj.obsidian.data.local

/**
 * Pure-Kotlin metadata matcher used to verify that online artwork and MediaStore rows belong to the
 * exact requested song instead of another track by the same artist. Android-free so it stays JVM-testable.
 */
internal object TrackMetadataMatcher {
    private val BRACKET_REGEX = Regex("[（(\\[【{][^)）\\]】}]*[)）\\]】}]")
    private val SPACED_SEPARATOR_REGEX = Regex("^(.*)\\s+[-–—]\\s+([^-–—]+)$")
    private val FEAT_SUFFIX_REGEX = Regex(
        "^(.+?)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.+$",
        RegexOption.IGNORE_CASE
    )
    private val VERSION_MARKER_REGEX = Regex(
        "\\b(live|remix\\w*|acoustic|instrumental|karaoke|demo|cover|nightcore|sped\\s*up|slowed|reverb|extended|bootleg|mashup)\\b",
        RegexOption.IGNORE_CASE
    )
    private val REMASTER_REGEX = Regex(
        "\\b(?:re-?master(?:ed|ing)?|digitally\\s+remastered|mono|stereo)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val ARTIST_SPLIT_REGEX = Regex(
        "\\s*(?:,|;|/|&|\\+|\\s+x\\s+|\\bvs\\.?\\b|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)\\s*",
        RegexOption.IGNORE_CASE
    )

    private data class ParsedTitle(val base: String, val versions: Set<String>)

    private fun normalizeWords(raw: String): String =
        WHITESPACE_REGEX.replace(NON_ALNUM_REGEX.replace(raw.lowercase(), " "), " ").trim()

    private fun canonicalVersion(raw: String): String =
        NON_ALNUM_REGEX.replace(raw.lowercase(), "")

    private fun parseTitle(raw: String): ParsedTitle {
        val versions = linkedSetOf<String>()
        var working = BRACKET_REGEX.replace(raw.trim()) { match ->
            VERSION_MARKER_REGEX.findAll(match.value).forEach { versions.add(canonicalVersion(it.value)) }
            " "
        }
        SPACED_SEPARATOR_REGEX.find(working)?.let { match ->
            val suffix = match.groupValues[2]
            val hits = VERSION_MARKER_REGEX.findAll(suffix).toList()
            if (REMASTER_REGEX.containsMatchIn(suffix) || hits.isNotEmpty()) {
                hits.forEach { versions.add(canonicalVersion(it.value)) }
                working = match.groupValues[1]
            }
        }
        FEAT_SUFFIX_REGEX.find(working)?.let { working = it.groupValues[1] }
        return ParsedTitle(normalizeWords(working), versions)
    }

    internal fun artistTokens(raw: String): Set<String> {
        val cleaned = BRACKET_REGEX.replace(raw, " ").lowercase()
        val tokens = linkedSetOf<String>()
        val whole = normalizeWords(cleaned)
        if (whole.length >= 2) tokens.add(whole)
        ARTIST_SPLIT_REGEX.split(cleaned).forEach { part ->
            val normalized = normalizeWords(part)
            if (normalized.length >= 2) tokens.add(normalized)
        }
        return tokens
    }

    private fun artistsMatch(requestedArtist: String, candidateArtist: String): Boolean {
        if (requestedArtist.isBlank()) return true
        val requested = artistTokens(requestedArtist)
        if (requested.isEmpty()) return true
        return artistTokens(candidateArtist).any { it in requested }
    }

    fun matches(
        requestedTitle: String,
        requestedArtist: String,
        candidateTitle: String,
        candidateArtist: String
    ): Boolean {
        val requested = parseTitle(requestedTitle)
        if (requested.base.isEmpty()) return false
        val candidate = parseTitle(candidateTitle)
        if (candidate.base.isEmpty() || requested.base != candidate.base) return false
        if (requested.versions != candidate.versions) return false
        return artistsMatch(requestedArtist, candidateArtist)
    }
}
