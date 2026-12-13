package com.anuj.obsidian.data.remote.lyrics

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Verifies LRC timestamp integrity, scores candidate metadata fidelity against normalized track
 * metadata, enforces version/artist/duration compatibility, and rejects low-confidence matches.
 *
 * Strictly never invents synthetic timestamps or fabricates lyrics.
 */
object LyricsMatchVerifier {

    private val LRC_LINE_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]""")
    private val LRC_WORD_TAG_REGEX = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")
    private val META_LINE_REGEX = Regex("""^\[(?:ti|ar|al|au|by|re|ve|length|offset):.*\]$""", RegexOption.IGNORE_CASE)
    private val TRAILING_EMBED_REGEX = Regex("""\d*Embed$""")
    private val PLAIN_SKIP_PATTERNS = listOf(
        Regex("""^\d+\s*Contributors?$""", RegexOption.IGNORE_CASE),
        Regex("""^Translations?$""", RegexOption.IGNORE_CASE),
        Regex("""^Lyrics\s+powered\s+by\b""", RegexOption.IGNORE_CASE),
        Regex("""^Embed$""", RegexOption.IGNORE_CASE),
        Regex("""^You\s+might\s+also\s+like$""", RegexOption.IGNORE_CASE),
        Regex("""^\*+\s*This\s+Lyrics\s+is\s+NOT\s+for\s+Commercial\s+use\s*\*+$""", RegexOption.IGNORE_CASE)
    )
    private val STUB_NO_LYRICS_PATTERNS = listOf(
        "纯音乐",
        "没有填词",
        "暂无歌词",
        "此歌曲为没有填词的纯音乐",
        "instrumental only",
        "lyrics will be added soon",
        "we do not have the lyrics for",
        "not licensed to display",
        "lyrics are currently unavailable"
    )
    private val MUSIXMATCH_FREE_TRUNCATION_MARKER = "This Lyrics is NOT for Commercial use"

    data class ValidatedLyricsPayload(
        val text: String,
        val isSynced: Boolean,
        val validLineCount: Int
    )

    fun validateAndCleanSyncedLrc(rawLrc: String): ValidatedLyricsPayload? {
        if (rawLrc.isBlank()) return null
        if (rawLrc.contains(MUSIXMATCH_FREE_TRUNCATION_MARKER, ignoreCase = true)) return null
        val lower = rawLrc.lowercase(Locale.ROOT)
        if (STUB_NO_LYRICS_PATTERNS.any { lower.contains(it) }) return null

        val outLines = ArrayList<String>(64)
        var timedLyricLines = 0
        var lastFirstTsMs = -1L
        var backtracks = 0

        for (rawLine in rawLrc.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (META_LINE_REGEX.matches(trimmed)) {
                outLines.add(trimmed)
                continue
            }
            val matches = LRC_LINE_TAG_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) continue

            var lineValid = true
            var firstTs = -1L
            var lastTagEnd = 0
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: -1L
                val sec = m.groupValues[2].toLongOrNull() ?: -1L
                val fracStr = m.groupValues[3]
                if (min !in 0L..99L || sec !in 0L..59L) {
                    lineValid = false
                    break
                }
                val fracMs = when (fracStr.length) {
                    0 -> 0L
                    1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                    else -> fracStr.take(3).toLongOrNull() ?: 0L
                }
                val tsMs = min * 60_000L + sec * 1_000L + fracMs
                if (firstTs < 0L) firstTs = tsMs
                lastTagEnd = m.range.last + 1
            }
            if (!lineValid || firstTs < 0L) continue

            val textAfter = trimmed.substring(lastTagEnd)
                .replace(LRC_WORD_TAG_REGEX, "")
                .trim()
            if (textAfter.isBlank()) continue
            if (textAfter.lowercase(Locale.ROOT).let { t -> STUB_NO_LYRICS_PATTERNS.any { t.contains(it) } }) {
                return null
            }

            // Detect badly unordered LRC timestamps while allowing normal LRC multi-chorus repeats
            if (firstTs < lastFirstTsMs && (lastFirstTsMs - firstTs) > 2000L) {
                backtracks++
            }
            lastFirstTsMs = firstTs
            timedLyricLines++
            outLines.add(trimmed.replace(LRC_WORD_TAG_REGEX, ""))
        }

        if (timedLyricLines < 3) return null
        // Reject corrupted LRC if more than a third of lines jump backwards significantly
        if (backtracks > (timedLyricLines / 3).coerceAtLeast(2)) return null

        val cleaned = outLines.joinToString("\n").trim()
        if (cleaned.length < 24) return null
        return ValidatedLyricsPayload(text = cleaned, isSynced = true, validLineCount = timedLyricLines)
    }

    fun validateAndCleanPlainLyrics(rawPlain: String): ValidatedLyricsPayload? {
        if (rawPlain.isBlank()) return null
        if (rawPlain.contains(MUSIXMATCH_FREE_TRUNCATION_MARKER, ignoreCase = true)) return null
        val lower = rawPlain.lowercase(Locale.ROOT)
        if (STUB_NO_LYRICS_PATTERNS.any { lower.contains(it) }) return null
        // Reject HTML error pages mistakenly treated as text
        if (lower.contains("<!doctype html") || lower.contains("<html") || lower.contains("<head>")) return null

        val cleanedLines = ArrayList<String>(48)
        for (line in rawPlain.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (PLAIN_SKIP_PATTERNS.any { it.containsMatchIn(trimmed) }) continue
            val stripped = trimmed
                .replace(LRC_LINE_TAG_REGEX, "")
                .replace(LRC_WORD_TAG_REGEX, "")
                .replace(TRAILING_EMBED_REGEX, "")
                .trim()
            if (stripped.isNotBlank()) {
                cleanedLines.add(stripped)
            }
        }
        if (cleanedLines.size < 3) return null
        val joined = cleanedLines.joinToString("\n").trim()
        if (joined.length < 36) return null
        return ValidatedLyricsPayload(text = joined, isSynced = false, validLineCount = cleanedLines.size)
    }

    fun verifyAndScore(
        metadata: NormalizedLyricsMetadata,
        candidate: LyricsCandidate
    ): VerifiedLyricsCandidate? {
        if (candidate.isTruncatedPreview) {
            return null
        }

        val validated = if (candidate.isSynced) {
            validateAndCleanSyncedLrc(candidate.rawLyrics)
                ?: validateAndCleanPlainLyrics(candidate.rawLyrics)
        } else {
            validateAndCleanPlainLyrics(candidate.rawLyrics)
        } ?: return null

        val reasons = ArrayList<String>(8)
        var score = 0

        // 1. ISRC exact check if available on both sides
        val candIsrc = candidate.matchedIsrc.trim().uppercase(Locale.ROOT)
        if (metadata.isrc.isNotBlank() && candIsrc.isNotBlank()) {
            if (metadata.isrc == candIsrc) {
                score += 45
                reasons.add("isrc_exact")
            } else {
                // Conflicting authentic ISRCs indicate a different recording
                return null
            }
        }

        // 2. Title similarity against precomputed normalized cleanTitle, relaxedTitle, and alternateTitles
        val normTargetTitles = metadata.normalizedTargetTitles.ifEmpty {
            LinkedHashSet<String>().apply {
                add(LyricsMetadataNormalizer.normalizeForComparison(metadata.cleanTitle))
                if (metadata.relaxedTitle.isNotBlank()) {
                    add(LyricsMetadataNormalizer.normalizeForComparison(metadata.relaxedTitle))
                }
                metadata.alternateTitles.forEach { alt ->
                    add(LyricsMetadataNormalizer.normalizeForComparison(alt))
                }
            }.filter { it.isNotBlank() }
        }

        val normCandTitle = LyricsMetadataNormalizer.normalizeForComparison(candidate.matchedTitle)
        var titleSim = 0.0
        if (candidate.hasTrackMetadata && normCandTitle.isNotBlank()) {
            titleSim = normTargetTitles.maxOfOrNull { target ->
                computeTextSimilarity(target, normCandTitle)
            } ?: 0.0

            when {
                titleSim >= 0.92 -> {
                    score += 40
                    reasons.add("title_exact")
                }
                titleSim >= 0.72 -> {
                    score += 28
                    reasons.add("title_high")
                }
                titleSim >= 0.50 -> {
                    score += 14
                    reasons.add("title_partial")
                }
                else -> {
                    return null
                }
            }
        } else if (!candidate.hasTrackMetadata) {
            // URL-exact lookup endpoints (e.g. Lyrics.ovh / ChartLyrics) where server doesn't echo track metadata
            score += 26
            reasons.add("url_path_exact_title")
            titleSim = 0.85
        } else {
            return null
        }

        // 3. Artist similarity
        val normCandArtist = LyricsMetadataNormalizer.normalizeForComparison(candidate.matchedArtist)
        var artistSim = 0.0
        if (metadata.allArtists.isNotEmpty()) {
            if (candidate.hasTrackMetadata && normCandArtist.isNotBlank()) {
                val candArtists = LyricsMetadataNormalizer.splitArtists(candidate.matchedArtist)
                    .map { LyricsMetadataNormalizer.normalizeForComparison(it) }
                    .ifEmpty { listOf(normCandArtist) }
                val targetArtists = metadata.normalizedTargetArtists.ifEmpty {
                    metadata.allArtists
                        .map { LyricsMetadataNormalizer.normalizeForComparison(it) }
                        .filter { it.isNotBlank() }
                }

                artistSim = targetArtists.maxOfOrNull { ta ->
                    candArtists.maxOfOrNull { ca -> computeTextSimilarity(ta, ca) } ?: 0.0
                } ?: 0.0
                artistSim = max(
                    artistSim,
                    targetArtists.maxOfOrNull { computeTextSimilarity(it, normCandArtist) } ?: 0.0
                )

                when {
                    artistSim >= 0.88 -> {
                        score += 34
                        reasons.add("artist_exact")
                    }
                    artistSim >= 0.65 -> {
                        score += 24
                        reasons.add("artist_high")
                    }
                    artistSim >= 0.42 -> {
                        score += 10
                        reasons.add("artist_partial")
                    }
                    else -> {
                        // Conflicting artist -> reject to prevent wrong-song lyrics
                        return null
                    }
                }
            } else if (!candidate.hasTrackMetadata) {
                score += 22
                reasons.add("url_path_exact_artist")
                artistSim = 0.85
            } else {
                // Missing artist on candidate when target artist is known
                score -= 10
            }
        } else if (normCandArtist.isNotBlank()) {
            // Target had no artist metadata; stay conservative so only strong title/duration fits pass
            score += 10
            artistSim = 0.60
        }

        // 4. Version compatibility check (never confuse Remix/Live/Acoustic/Slowed/SpedUp/Cover/Instrumental)
        val candVersionSource = "${candidate.matchedTitle} ${candidate.matchedAlbum}"
        val candVersions = LyricsMetadataNormalizer.extractVersionQualifiers(candVersionSource)
        val targetVersions = metadata.versionQualifiers
        val strictVersions = setOf("remix", "live", "acoustic", "unplugged", "cover", "karaoke", "slowed", "sped_up", "nightcore", "extended", "lo_fi", "instrumental")

        val strictTarget = targetVersions.intersect(strictVersions)
        val strictCand = candVersions.intersect(strictVersions)

        if (strictCand.isNotEmpty() && strictTarget.isEmpty()) {
            // Target is studio original, candidate is Remix/Live/Cover/Instrumental/Slowed/etc. -> reject!
            return null
        }
        if ("instrumental" in targetVersions && !validated.isSynced && !("instrumental" in candVersions)) {
            // If user explicitly asked for an Instrumental track, don't attach vocal-only plain lyrics silently unless synced matches
            score -= 20
        }
        if (strictTarget.isNotEmpty()) {
            val shared = strictTarget.intersect(strictCand)
            if (shared.isNotEmpty()) {
                score += 16
                reasons.add("version_match:${shared.joinToString(",")}")
            } else if (strictCand.isNotEmpty()) {
                // Conflicting versions (e.g. target = Remix, candidate = Acoustic) -> reject
                return null
            } else {
                // Target has version tag (e.g. Live/Slowed/Remix), candidate is plain studio recording:
                // Reject synced studio lyrics for tempo-shifted/live tracks so timing isn't wrong!
                if (validated.isSynced && ("live" in strictTarget || "remix" in strictTarget || "slowed" in strictTarget || "sped_up" in strictTarget || "nightcore" in strictTarget || "extended" in strictTarget)) {
                    score -= 32
                } else {
                    score -= 12
                }
                reasons.add("version_studio_fallback")
            }
        } else if ("remastered" in targetVersions && "remastered" in candVersions) {
            score += 6
            reasons.add("remaster_match")
        }

        // 5. Album similarity bonus
        val normTargetAlbum = metadata.normalizedTargetAlbum.ifBlank {
            LyricsMetadataNormalizer.normalizeForComparison(metadata.cleanAlbum)
        }
        val normCandAlbum = LyricsMetadataNormalizer.normalizeForComparison(candidate.matchedAlbum)
        if (normTargetAlbum.isNotBlank() && normCandAlbum.isNotBlank()) {
            val albumSim = computeTextSimilarity(normTargetAlbum, normCandAlbum)
            if (albumSim >= 0.75) {
                score += 10
                reasons.add("album_match")
            }
        }

        // 6. Duration compatibility check
        if (metadata.durationSeconds > 20 && candidate.matchedDurationSec > 20) {
            val diff = abs(metadata.durationSeconds - candidate.matchedDurationSec)
            when {
                diff <= 3 -> {
                    score += 18
                    reasons.add("duration_exact")
                }
                diff <= 8 -> {
                    score += 12
                    reasons.add("duration_close")
                }
                diff <= 15 -> {
                    score += 4
                    reasons.add("duration_ok")
                }
                diff > 35 -> {
                    // Reject clearly mismatched duration (>35s apart indicates wrong edit/medley/song)
                    return null
                }
                else -> {
                    score -= 12
                    reasons.add("duration_drift_${diff}s")
                }
            }
        }

        // Extra confidence guard: never return HIGH if title similarity < 0.65 or artist conflict
        val confidence = when {
            score >= 70 && titleSim >= 0.65 && (metadata.allArtists.isEmpty() || artistSim >= 0.60) ->
                LyricsConfidence.HIGH
            score >= 46 && titleSim >= 0.50 ->
                LyricsConfidence.MEDIUM
            else ->
                LyricsConfidence.LOW
        }

        if (confidence == LyricsConfidence.LOW || confidence == LyricsConfidence.NONE) {
            return null
        }

        return VerifiedLyricsCandidate(
            candidate = candidate,
            cleanedLyrics = validated.text,
            isSynced = validated.isSynced,
            confidence = confidence,
            score = score,
            reasons = reasons
        )
    }

    /**
     * Comparator ordering highest-trust matches first:
     * 1. Confidence tier (HIGH before MEDIUM)
     * 2. Valid synced LRC before plain text (within same tier)
     * 3. Higher verification score
     * 4. Greater line count
     */
    val CANDIDATE_RANK_COMPARATOR: Comparator<VerifiedLyricsCandidate> = Comparator { a, b ->
        val confCmp = a.confidence.ordinal.compareTo(b.confidence.ordinal)
        if (confCmp != 0) return@Comparator confCmp
        if (a.isSynced != b.isSynced) return@Comparator if (a.isSynced) -1 else 1
        val scoreCmp = b.score.compareTo(a.score)
        if (scoreCmp != 0) return@Comparator scoreCmp
        b.cleanedLyrics.length.compareTo(a.cleanedLyrics.length)
    }

    internal fun computeTextSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val compactA = a.replace(" ", "")
        val compactB = b.replace(" ", "")
        if (compactA == compactB) return 0.98

        val tokensA = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tokensB = b.split(' ').filter { it.isNotBlank() }.toSet()
        val jaccard = if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
            val inter = tokensA.intersect(tokensB).size.toDouble()
            val union = tokensA.union(tokensB).size.toDouble()
            inter / union
        } else {
            0.0
        }

        val containsScore = when {
            compactA.length >= 4 && compactB.contains(compactA) ->
                (compactA.length.toDouble() / compactB.length.toDouble()).coerceAtLeast(0.65)
            compactB.length >= 4 && compactA.contains(compactB) ->
                (compactB.length.toDouble() / compactA.length.toDouble()).coerceAtLeast(0.65)
            else -> 0.0
        }

        val maxLen = max(a.length, b.length)
        val editSim = if (maxLen <= 64 && abs(a.length - b.length) * 2 <= maxLen) {
            1.0 - (levenshtein(a, b).toDouble() / maxLen.toDouble())
        } else {
            0.0
        }

        return max(jaccard, max(containsScore, editSim))
    }

    private fun levenshtein(lhs: String, rhs: String): Int {
        val m = lhs.length
        val n = rhs.length
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            val lc = lhs[i - 1]
            for (j in 1..n) {
                val cost = if (lc == rhs[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }
}
