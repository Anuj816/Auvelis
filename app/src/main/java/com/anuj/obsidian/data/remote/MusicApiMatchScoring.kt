package com.anuj.obsidian.data.remote

import java.util.concurrent.ConcurrentHashMap

/**
 * Modular track/artist normalization, canonical singer fingerprinting,
 * and fuzzy match scoring engine extracted from MusicApiService.
 */
internal object MusicApiMatchScoring {
    internal val PAREN_BRACKET_REGEX = Regex("""\(.*?\)|\[.*?\]""")
    private val TITLE_SUFFIX_EDITION_REGEX = Regex("""\s+-\s+(remaster|remastered|live|acoustic|deluxe|radio edit|mono|stereo|version|feat\.?).*$""", RegexOption.IGNORE_CASE)
    internal val NON_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9\s]""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]""")
    internal val WHITESPACE_REGEX = Regex("""\s+""")
    private val DIACRITICS_REGEX = Regex("""\p{M}+""")
    private val ARTIST_SPLIT_REGEX = Regex("""[,;&/+•]|\b(?:feat\.?|featuring|ft\.?|with|and|vs\.?|x)\b""", RegexOption.IGNORE_CASE)
    private val ARTIST_NOISE_SUFFIX_REGEX = Regex("""\b(feat|featuring|ft|with|and|vs|prod|produced|by|official|vevo|records|channel|topic)\b.*""")
    // Bounded memos: match scoring normalizes the same candidate titles/artists on
    // every resolve; both functions are pure per input string.
    private val normalizeMemo = ConcurrentHashMap<String, String>(256)
    private val cleanTitleMemo = ConcurrentHashMap<String, String>(256)
    private const val MATCH_MEMO_CAP = 8_192

    private val ARTIST_STOP_WORDS = setOf(
        "feat", "ft", "featuring", "with", "and", "vs", "prod", "by",
        "official", "vevo", "records", "music", "topic", "channel"
    )

    fun cleanHtmlEntities(text: String): String {
        if (text.indexOf('&') < 0) return text.trim()
        return text.replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .trim()
    }

    fun isPlaceholderArtist(artist: String): Boolean {
        val clean = cleanHtmlEntities(artist).trim().lowercase()
        if (clean.isBlank()) return true
        return clean == "unknown" ||
            clean == "unknown artist" ||
            clean == "spotify" ||
            clean == "spotify artist" ||
            clean == "spotify playlist" ||
            clean == "various artists" ||
            clean.startsWith("playlist by ") ||
            clean.startsWith("by spotify")
    }

    fun cleanSearchTitleForMatch(title: String): String {
        if (title.length < 2) return computeCleanSearchTitleForMatch(title)
        cleanTitleMemo[title]?.let { return it }
        val cleaned = computeCleanSearchTitleForMatch(title)
        if (cleanTitleMemo.size < MATCH_MEMO_CAP) {
            cleanTitleMemo[title] = cleaned
        }
        return cleaned
    }

    private fun computeCleanSearchTitleForMatch(title: String): String {
        val cleaned = cleanHtmlEntities(title)
            .replace(PAREN_BRACKET_REGEX, " ")
            .replace(TITLE_SUFFIX_EDITION_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        return cleaned.ifBlank { cleanHtmlEntities(title).trim() }
    }

    fun normalizeText(text: String): String {
        if (text.length < 2) return computeNormalizeText(text)
        normalizeMemo[text]?.let { return it }
        val normalized = computeNormalizeText(text)
        if (normalizeMemo.size < MATCH_MEMO_CAP) {
            normalizeMemo[text] = normalized
        }
        return normalized
    }

    private fun computeNormalizeText(text: String): String {
        if (text.isBlank()) return ""
        val len = text.length
        var isPureAscii = true
        for (i in 0 until len) {
            if (text[i].code >= 0x80) {
                isPureAscii = false
                break
            }
        }
        if (isPureAscii) {
            val sb = StringBuilder(len)
            var pendingSpace = false
            for (i in 0 until len) {
                val c = text[i]
                when {
                    c in 'a'..'z' || c in '0'..'9' -> {
                        if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                        pendingSpace = false
                        sb.append(c)
                    }
                    c in 'A'..'Z' -> {
                        if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                        pendingSpace = false
                        sb.append((c.code + 32).toChar())
                    }
                    else -> {
                        if (sb.isNotEmpty()) pendingSpace = true
                    }
                }
            }
            return sb.toString()
        }
        val sanitized = text.replace('\u00A0', ' ')
        val normalized = java.text.Normalizer.normalize(sanitized, java.text.Normalizer.Form.NFD)
        return normalized.replace(DIACRITICS_REGEX, "")
            .lowercase()
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    fun splitArtistsList(artist: String): List<String> {
        if (artist.isBlank()) return emptyList()
        return cleanHtmlEntities(artist)
            .replace('\u00A0', ' ')
            .split(ARTIST_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() && !isPlaceholderArtist(it) }
    }

    fun generateSingerFingerprint(artist: String): String {
        if (isPlaceholderArtist(artist)) return "art_unknown"
        val primary = splitArtistsList(artist).firstOrNull() ?: artist
        val normalized = normalizeText(primary)
            .replace(ARTIST_NOISE_SUFFIX_REGEX, "")
            .replace(NON_ALNUM_REGEX, "")
            .trim()
        return if (normalized.isNotBlank()) "singer_$normalized" else "singer_unknown"
    }

    fun calculateTrackTitleMatchScore(reqTitle: String, candTitle: String): Double {
        if (reqTitle.isBlank() || candTitle.isBlank()) return 0.0
        val cleanReq = cleanSearchTitleForMatch(reqTitle)
        val cleanCand = cleanSearchTitleForMatch(candTitle)
        val normReq = normalizeText(cleanReq)
        val normCand = normalizeText(cleanCand)
        if (normReq.isBlank() || normCand.isBlank()) return 0.0

        if (normReq == normCand) return 1.0
        val minLen = minOf(normReq.length, normCand.length)
        val maxLen = maxOf(normReq.length, normCand.length)
        if (minLen >= 4 && (normCand.startsWith("$normReq ") || normReq.startsWith("$normCand "))) {
            return (0.85 + 0.12 * (minLen.toDouble() / maxLen.toDouble())).coerceAtMost(0.97)
        }

        val reqTokens = extractMinLenTokens(normReq)
        val candTokens = extractMinLenTokens(normCand)

        if (reqTokens.isNotEmpty() && candTokens.isNotEmpty()) {
            val intersectionCount = if (reqTokens.size <= candTokens.size) {
                reqTokens.count { candTokens.contains(it) }
            } else {
                candTokens.count { reqTokens.contains(it) }
            }
            if (intersectionCount == reqTokens.size && reqTokens.size == candTokens.size) {
                return 0.96
            }
            if (intersectionCount == reqTokens.size && reqTokens.size >= 2) {
                return 0.88
            }
            if (intersectionCount > 0) {
                val ratio = (2.0 * intersectionCount) / (reqTokens.size + candTokens.size)
                if (ratio >= 0.55) return ratio.coerceIn(0.0, 1.0)
            }
        }

        return calculateSimilarityScore(normReq, normCand)
    }

    private fun extractMinLenTokens(normText: String): Set<String> {
        val len = normText.length
        if (len < 2) return emptySet()
        var set: HashSet<String>? = null
        var start = 0
        while (start < len) {
            while (start < len && normText[start] == ' ') start++
            var end = start
            while (end < len && normText[end] != ' ') end++
            if (end - start >= 2) {
                val target = set ?: HashSet<String>(8).also { set = it }
                target.add(normText.substring(start, end))
            }
            start = end + 1
        }
        return set ?: emptySet()
    }

    private class PreparedArtist(
        val raw: String,
        val fingerprint: String,
        val normalized: String,
        val tokens: Set<String>
    )

    private fun prepareArtist(single: String): PreparedArtist {
        val fp = generateSingerFingerprint(single)
        val norm = normalizeText(
            if (single.indexOf('(') >= 0 || single.indexOf('[') >= 0) single.replace(PAREN_BRACKET_REGEX, "") else single
        )
        val tokens = if (norm.isBlank()) {
            emptySet()
        } else {
            norm.split(' ').mapNotNullTo(HashSet()) { tok ->
                val t = tok.trim()
                if (t.length >= 2 && !ARTIST_STOP_WORDS.contains(t)) t else null
            }
        }
        return PreparedArtist(single, fp, norm, tokens)
    }

    fun matchArtistsWithSingerId(
        reqArtist: String,
        reqArtistId: String,
        candArtist: String,
        candArtistId: String
    ): Double {
        if (isPlaceholderArtist(reqArtist)) return 1.0
        if (isPlaceholderArtist(candArtist)) return 0.0

        if (reqArtistId.isNotBlank() && candArtistId.isNotBlank() &&
            !reqArtistId.equals("art_unknown", ignoreCase = true) &&
            reqArtistId.equals(candArtistId, ignoreCase = true)
        ) {
            return 1.0
        }
        if (reqArtist.trim().equals(candArtist.trim(), ignoreCase = true)) {
            return 1.0
        }

        val reqList = splitArtistsList(reqArtist).ifEmpty { listOf(reqArtist.trim()) }
        val candList = splitArtistsList(candArtist).ifEmpty { listOf(candArtist.trim()) }
        val reqPrepared = Array(reqList.size) { prepareArtist(reqList[it]) }
        val candPrepared = Array(candList.size) { prepareArtist(candList[it]) }
        var bestPairScore = 0.0
        for (r in reqPrepared) {
            for (c in candPrepared) {
                val pairScore = matchPreparedArtist(r, c)
                if (pairScore > bestPairScore) {
                    bestPairScore = pairScore
                    if (bestPairScore >= 0.98) return bestPairScore
                }
            }
        }
        return bestPairScore
    }

    private fun matchPreparedArtist(req: PreparedArtist, cand: PreparedArtist): Double {
        if (req.fingerprint != "art_unknown" && req.fingerprint != "singer_unknown" && req.fingerprint == cand.fingerprint) {
            return 1.0
        }

        val normReq = req.normalized
        val normCand = cand.normalized
        if (normReq.isBlank() || normCand.isBlank()) return 0.0

        if (normReq == normCand) return 1.0
        val minLen = minOf(normReq.length, normCand.length)
        if (minLen >= 4 && (normCand.contains(normReq) || normReq.contains(normCand))) {
            return 0.92
        }

        val reqTokens = req.tokens
        val candTokens = cand.tokens

        if (reqTokens.isNotEmpty() && candTokens.isNotEmpty()) {
            val intersectionCount = if (reqTokens.size <= candTokens.size) {
                reqTokens.count { candTokens.contains(it) }
            } else {
                candTokens.count { reqTokens.contains(it) }
            }
            if (intersectionCount == reqTokens.size && reqTokens.size == candTokens.size) {
                return 0.95
            }
            if (intersectionCount > 0) {
                val ratio = (2.0 * intersectionCount) / (reqTokens.size + candTokens.size)
                if (ratio >= 0.50) return ratio.coerceIn(0.0, 1.0)
            }
        }

        val levSim = calculateSimilarityScore(normReq, normCand)
        if (levSim >= 0.85) return levSim

        return 0.0
    }

    fun calculateSimilarityScore(s1: String, s2: String): Double {
        if (s1.isBlank() || s2.isBlank()) return 0.0
        val longer = if (s1.length >= s2.length) s1.lowercase() else s2.lowercase()
        val shorter = if (s1.length < s2.length) s1.lowercase() else s2.lowercase()
        val longerLength = longer.length
        if (longerLength == 0) return 1.0
        val costs = IntArray(shorter.length + 1)
        for (i in 0..shorter.length) costs[i] = i
        for (i in 1..longer.length) {
            var nw = costs[0]
            costs[0] = i
            for (j in 1..shorter.length) {
                val cj = kotlin.math.min(
                    1 + kotlin.math.min(costs[j], costs[j - 1]),
                    if (longer[i - 1] == shorter[j - 1]) nw else nw + 1
                )
                nw = costs[j]
                costs[j] = cj
            }
        }
        return (longerLength - costs[shorter.length]).toDouble() / longerLength.toDouble()
    }
}
