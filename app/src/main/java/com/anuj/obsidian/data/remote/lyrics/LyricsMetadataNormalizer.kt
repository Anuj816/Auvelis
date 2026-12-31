package com.anuj.obsidian.data.remote.lyrics

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dedicated metadata normalization layer for noisy YouTube titles, uploader channel suffixes,
 * featured artist notations, and version qualifiers.
 *
 * Removes promotional video clutter ("Official Music Video", "4K", "Lyrics Video", "- Topic")
 * while explicitly preserving meaningful musical version qualifiers (Live, Remix, Acoustic,
 * Instrumental, Slowed, Sped Up, Remastered, Extended Mix, etc.).
 */
object LyricsMetadataNormalizer {

    // Bounded memos: lyrics verification normalizes every candidate's
    // title/artist/album; the same strings repeat across tracks and retries.
    private val normalizeForComparisonMemo = ConcurrentHashMap<String, String>(256)
    private val splitArtistsMemo = ConcurrentHashMap<String, List<String>>(256)
    private const val LYRICS_MEMO_CAP = 8_192

    private val NON_ALNUM_CACHE_REGEX = Regex("""[^a-z0-9]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val LEADING_TRACK_NUM_REGEX = Regex("""^(?:\d{1,2}[-.]\s*|\d{1,3}[\s.\-_]+(?=[A-Za-z\u00C0-\uFFFF]))""")
    private val AUDIO_EXT_REGEX = Regex("""\.(?:mp3|flac|m4a|wav|aac|ogg|opus|alac|wma)$""", RegexOption.IGNORE_CASE)
    private val SYNTHETIC_ISRC_REGEX = Regex("""^(?:USFLAC|JAM)\d+$""", RegexOption.IGNORE_CASE)
    private val VALID_ISRC_REGEX = Regex("""^[A-Z]{2}[A-Z0-9]{3}\d{7}$""")
    private val YT_VIDEO_ID_URL_REGEX = Regex(
        """(?:[?&]v=|/vi(?:_webp)?/|youtu\.be/|/embed/|/shorts/|yt://|yt:)([A-Za-z0-9_-]{11})(?:[/?#&]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val YT_RAW_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")

    // Purely promotional / release packaging clutter — safe to remove
    private val PROMO_BRACKET_REGEX = Regex(
        """\s*[\(\[【「]\s*(?:official(?:\s+(?:music|hd|4k|lyric(?:s)?))?\s*(?:video|audio|visualizer|mv|m/v)|lyric(?:s)?\s*video|lyrics?|audio(?:\s+only)?|visualizer|music\s+video|color\s+coded(?:\s+lyrics)?|full\s*(?:song|audio|video|hd)|(?:ultra\s+)?4k|hd|hq|mv|m/v|320\s*kbps|explicit|clean(?:\s+version)?|prod\.?\s+by\s+[^)\]]+|directed\s+by\s+[^)\]]+)\s*[\)\]】」]""",
        RegexOption.IGNORE_CASE
    )
    private val PROMO_PIPE_OR_DASH_SUFFIX_REGEX = Regex(
        """(?:\s*\|\s*[^|]+$|\s*[-|]\s*(?:official(?:\s+music)?\s+video|official\s+audio|official\s+lyric(?:s)?\s+video|lyric(?:s)?\s+video|lyrics?|full\s*(?:song|audio|video)|audio\s+only|visualizer|hd|4k|hq|mv|m/v)$)""",
        RegexOption.IGNORE_CASE
    )
    private val SOUNDTRACK_BRACKET_REGEX = Regex(
        """\s*[\(\[]\s*from\s+(?:the\s+(?:motion\s+picture|soundtrack|album|movie|film|series)\s*)?["'“”]?([^)\]]+?)["'“”]?\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val RELEASE_PACKAGING_BRACKET_REGEX = Regex(
        """\s*[\(\[]\s*(?:deluxe(?:\s+edition)?|expanded(?:\s+edition)?|bonus\s+track(?:\s+version)?|anniversary(?:\s+edition)?|special\s+edition|reissue)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )

    // Featured artist extraction patterns
    private val FEAT_BRACKET_REGEX = Regex(
        """\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring|with)\s+([^)\]]+?)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_TRAILING_REGEX = Regex(
        """\s+(?:feat\.?|ft\.?|featuring)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_ARTIST_SPLIT_REGEX = Regex(
        """\s*(?:,|;|&|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bwith\b|\bx\b|/)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val CHANNEL_SUFFIX_REGEX = Regex(
        """\s*(?:-\s*topic|\bofficial\s*channel\b|\bofficial\b|\bvevo\b)$""",
        RegexOption.IGNORE_CASE
    )
    private val PAREN_EXTRACT_REGEX = Regex("""\s*[\(\[]\s*([^)\]]{2,80}?)\s*[\)\]]""")
    private val TRAILING_DASH_REGEX = Regex("""\s*-\s*$""")
    private val YEAR_ONLY_REGEX = Regex("""^(?:19|20)\d{2}$""")

    // Version qualifiers that define recording identity and must NEVER be blindly removed from cleanTitle
    val VERSION_QUALIFIER_PATTERNS: List<Pair<String, Regex>> = listOf(
        "remix" to Regex("""\b(?:remix|rework|bootleg|flip|mashup|vip\s+mix|dub\s+mix|dj\s+mix)\b""", RegexOption.IGNORE_CASE),
        "live" to Regex("""\b(?:live(?:\s+(?:at|in|from|on|session|version|performance))?|concert|in\s+concert)\b""", RegexOption.IGNORE_CASE),
        "acoustic" to Regex("""\bacoustic\b""", RegexOption.IGNORE_CASE),
        "unplugged" to Regex("""\bunplugged\b""", RegexOption.IGNORE_CASE),
        "instrumental" to Regex("""\binstrumental\b|\bbeat\s+only\b""", RegexOption.IGNORE_CASE),
        "karaoke" to Regex("""\bkaraoke\b""", RegexOption.IGNORE_CASE),
        "cover" to Regex("""\bcover\b|\btribute\b""", RegexOption.IGNORE_CASE),
        "slowed" to Regex("""\bslowed(?:\s*(?:\+|&|and)?\s*reverb)?\b|\bchopped\b""", RegexOption.IGNORE_CASE),
        "reverb" to Regex("""\breverb\b""", RegexOption.IGNORE_CASE),
        "sped_up" to Regex("""\bsped\s*up\b|\bspeed\s*up\b|\bfast\s+version\b""", RegexOption.IGNORE_CASE),
        "nightcore" to Regex("""\bnightcore\b""", RegexOption.IGNORE_CASE),
        "remastered" to Regex("""\b(?:remaster(?:ed)?|20\d\d\s+remaster|19\d\d\s+remaster)\b""", RegexOption.IGNORE_CASE),
        "extended" to Regex("""\b(?:extended(?:\s+(?:mix|version|edit))?|club\s+mix)\b""", RegexOption.IGNORE_CASE),
        "radio_edit" to Regex("""\bradio\s+edit\b|\bsingle\s+version\b""", RegexOption.IGNORE_CASE),
        "acapella" to Regex("""\b(?:a\s*capella|acapella)\b""", RegexOption.IGNORE_CASE),
        "demo" to Regex("""\bdemo\b""", RegexOption.IGNORE_CASE),
        "lo_fi" to Regex("""\blo[\s-]?fi\b""", RegexOption.IGNORE_CASE),
        "orchestral" to Regex("""\b(?:orchestral|symphonic)\b""", RegexOption.IGNORE_CASE),
        "8d" to Regex("""\b(?:8d|16d)(?:\s+audio)?\b""", RegexOption.IGNORE_CASE)
    )

    private val VERSION_ANY_REGEX = Regex(
        """\b(?:remix|rework|bootleg|flip|mashup|vip\s+mix|dub\s+mix|live|concert|acoustic|unplugged|instrumental|karaoke|cover|tribute|slowed|reverb|sped\s*up|speed\s*up|nightcore|remaster(?:ed)?|extended(?:\s+(?:mix|version|edit))?|club\s+mix|radio\s+edit|single\s+version|a\s*capella|acapella|demo|lo[\s-]?fi|orchestral|symphonic|8d|16d)\b""",
        RegexOption.IGNORE_CASE
    )
    private val VERSION_BRACKET_STRIP_REGEX = Regex(
        """\s*[\(\[]\s*(?:[^)\]]*?\b(?:remix|rework|bootleg|live|acoustic|unplugged|instrumental|karaoke|cover|slowed|reverb|sped\s*up|speed\s*up|nightcore|remaster(?:ed)?|extended(?:\s+(?:mix|version|edit))?|club\s+mix|radio\s+edit|single\s+version|demo|lo[\s-]?fi)\b[^)\]]*?)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val VERSION_DASH_STRIP_REGEX = Regex(
        """\s*-\s*(?:[^-]*?\b(?:remix|rework|bootleg|live|acoustic|unplugged|instrumental|karaoke|cover|slowed|reverb|sped\s*up|speed\s*up|nightcore|remaster(?:ed)?|extended(?:\s+(?:mix|version|edit))?|club\s+mix|radio\s+edit|single\s+version|demo|lo[\s-]?fi)\b.*)$""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_ARTISTS = setOf(
        "",
        "unknown",
        "unknown artist",
        "various artists",
        "youtube",
        "youtube music",
        "music",
        "audio",
        "none",
        "null"
    )

    private val LABEL_OR_CHANNEL_ARTIST_REGEX = Regex(
        """\b(?:t[\s-]*series|sony\s*music|zee\s*music|yrf|yash\s*raj|tips(?:\s*official)?|speed\s*records|records?|entertainment|productions?|official|vevo|music\s*(?:india|world|label|channel|tv|box|network)?|films?|media|studios?|channel|tv|distribution|label|saregama|shemaroo|eros)\b""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_ALBUMS = setOf(
        "",
        "unknown",
        "unknown album",
        "single",
        "youtube",
        "youtube music",
        "none",
        "null"
    )

    fun normalize(input: LyricsTrackInput): NormalizedLyricsMetadata {
        val rawTitle = normalizeTypography(input.title).trim()
        val rawArtist = normalizeTypography(input.artist).trim()
        val rawAlbum = normalizeTypography(input.album).trim()

        var workingTitle = stripPromoClutter(rawTitle)
            .replace(LEADING_TRACK_NUM_REGEX, "")
            .replace(AUDIO_EXT_REGEX, "")
            .trim()
        var workingArtist = cleanUploaderSuffix(rawArtist)

        // Attempt "Artist - Song Title" extraction when artist is missing/generic/label or matches left side,
        // WITHOUT mis-splitting version tags on the right side (e.g. "Dard - Sped Up Version").
        val dashIdx = workingTitle.indexOf(" - ")
        if (dashIdx in 2..50) {
            val left = workingTitle.substring(0, dashIdx).trim()
            val right = workingTitle.substring(dashIdx + 3).trim()
            val rightHasVersionTagOnly = VERSION_ANY_REGEX.containsMatchIn(right) && right.split(' ').size <= 5
            val rightLooksPromo = PROMO_BRACKET_REGEX.containsMatchIn("($right)")
            if (left.isNotBlank() && right.isNotBlank() && !rightHasVersionTagOnly && !rightLooksPromo) {
                val artistLower = workingArtist.lowercase(Locale.ROOT)
                val rawArtistLower = rawArtist.lowercase(Locale.ROOT)
                val leftLower = left.lowercase(Locale.ROOT)
                val artistIsGeneric = artistLower in GENERIC_ARTISTS ||
                    LABEL_OR_CHANNEL_ARTIST_REGEX.containsMatchIn(rawArtistLower) ||
                    LABEL_OR_CHANNEL_ARTIST_REGEX.containsMatchIn(artistLower) ||
                    (artistLower.isNotBlank() && (artistLower.contains(leftLower) || leftLower.contains(artistLower)))
                val leftLooksInstrumentalTrackTitle = VERSION_ANY_REGEX.containsMatchIn(left)
                if (artistIsGeneric && !leftLooksInstrumentalTrackTitle && !left.contains("episode", ignoreCase = true)) {
                    workingArtist = cleanUploaderSuffix(left)
                    workingTitle = right
                }
            }
        }

        // Pull soundtrack/movie hints if any before stripping soundtrack bracket
        var derivedAlbum = if (rawAlbum.lowercase(Locale.ROOT) in GENERIC_ALBUMS) "" else rawAlbum
        val soundtrackMatch = SOUNDTRACK_BRACKET_REGEX.find(workingTitle)
        if (soundtrackMatch != null) {
            val soundtrackName = soundtrackMatch.groupValues[1].trim()
            if (derivedAlbum.isBlank() && soundtrackName.isNotBlank()) {
                derivedAlbum = soundtrackName
            }
            workingTitle = workingTitle.removeRange(soundtrackMatch.range).trim()
        }

        // Extract featured artists from brackets & trailing "feat."
        val extractedFeat = LinkedHashSet<String>()
        PAREN_EXTRACT_REGEX.findAll(workingTitle).forEach { m ->
            val inside = m.groupValues[1].trim()
            val featMatch = FEAT_BRACKET_REGEX.find("(${inside})")
            if (featMatch != null) {
                splitArtists(featMatch.groupValues[1]).forEach { extractedFeat.add(it) }
            }
        }
        workingTitle = FEAT_BRACKET_REGEX.replace(workingTitle, " ")
        val trailingFeat = FEAT_TRAILING_REGEX.find(workingTitle)
        if (trailingFeat != null) {
            splitArtists(trailingFeat.groupValues[1]).forEach { extractedFeat.add(it) }
            workingTitle = workingTitle.removeRange(trailingFeat.range).trim()
        }

        // Strip purely packaging editions (Deluxe / Bonus Track) without touching musical versions
        workingTitle = RELEASE_PACKAGING_BRACKET_REGEX.replace(workingTitle, " ")
            .replace(TRAILING_DASH_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .ifBlank { rawTitle.trim() }

        // Parse primary & featured artists from artist field
        val artistTokens = splitArtists(workingArtist)
            .filter { it.lowercase(Locale.ROOT) !in GENERIC_ARTISTS }
        val primaryArtist = artistTokens.firstOrNull().orEmpty()
        val allArtists = LinkedHashSet<String>().apply {
            addAll(artistTokens)
            addAll(extractedFeat)
        }.toList()
        val featuredOnly = allArtists.drop(if (primaryArtist.isNotBlank()) 1 else 0)

        // Identify version qualifiers from both original title & cleaned title (never lost!)
        val versionQualifiers = extractVersionQualifiers("$rawTitle $workingTitle")
        val isInstrumental = "instrumental" in versionQualifiers || "karaoke" in versionQualifiers

        // Collect alternate titles (e.g. "Title (Alt Title)" when bracketed part is neither version nor year nor promo,
        // or "Main Title / Alt Title", or "Title (Without Bracketed Version)"? wait - version tags stay in cleanTitle)
        val alternateTitles = extractAlternateTitles(workingTitle, versionQualifiers, extractedFeat)

        // Compute relaxedTitle (stripped of version suffix ONLY for query fallback when providers omit "- Remastered")
        val relaxedTitle = computeRelaxedTitle(workingTitle)

        val cleanIsrc = input.isrc.trim().uppercase(Locale.ROOT).takeIf { rawIsrc ->
            rawIsrc.length >= 10 &&
                !SYNTHETIC_ISRC_REGEX.matches(rawIsrc) &&
                (VALID_ISRC_REGEX.matches(rawIsrc) || rawIsrc.all { it.isLetterOrDigit() })
        }.orEmpty()

        val canonicalCacheKey = buildCanonicalCacheKey(
            title = workingTitle,
            primaryArtist = primaryArtist,
            versionQualifiers = versionQualifiers,
            isrc = cleanIsrc,
            durationSeconds = input.durationSeconds
        )

        val extractedVideoId = extractYoutubeVideoId(
            input.youtubeVideoId,
            input.albumArtUrl,
            input.localFilePath
        )

        val normalizedTargetTitles = LinkedHashSet<String>(4).apply {
            normalizeForComparison(workingTitle).takeIf { it.isNotBlank() }?.let { add(it) }
            if (relaxedTitle.isNotBlank()) {
                normalizeForComparison(relaxedTitle).takeIf { it.isNotBlank() }?.let { add(it) }
            }
            alternateTitles.forEach { alt ->
                normalizeForComparison(alt).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }.toList()

        val normalizedTargetArtists = allArtists
            .map { normalizeForComparison(it) }
            .filter { it.isNotBlank() }
            .distinct()

        val normalizedTargetAlbum = normalizeForComparison(derivedAlbum)

        return NormalizedLyricsMetadata(
            originalTitle = input.title.trim(),
            originalArtist = input.artist.trim(),
            originalAlbum = input.album.trim(),
            cleanTitle = workingTitle,
            relaxedTitle = relaxedTitle,
            alternateTitles = alternateTitles,
            primaryArtist = primaryArtist,
            featuredArtists = featuredOnly,
            allArtists = allArtists,
            cleanAlbum = derivedAlbum,
            durationSeconds = input.durationSeconds.coerceAtLeast(0),
            isrc = cleanIsrc,
            versionQualifiers = versionQualifiers,
            isInstrumentalTrack = isInstrumental,
            canonicalCacheKey = canonicalCacheKey,
            youtubeVideoId = extractedVideoId,
            normalizedTargetTitles = normalizedTargetTitles,
            normalizedTargetArtists = normalizedTargetArtists,
            normalizedTargetAlbum = normalizedTargetAlbum
        )
    }

    fun extractYoutubeVideoId(vararg sources: String): String {
        for (src in sources) {
            val trimmed = src.trim()
            if (trimmed.isEmpty()) continue
            if (YT_RAW_ID_REGEX.matches(trimmed)) return trimmed
            val match = YT_VIDEO_ID_URL_REGEX.find(trimmed)
            if (match != null) return match.groupValues[1]
        }
        return ""
    }

    fun extractVersionQualifiers(text: String): Set<String> {
        if (text.isBlank() || !VERSION_ANY_REGEX.containsMatchIn(text)) return emptySet()
        val out = LinkedHashSet<String>(4)
        for ((key, regex) in VERSION_QUALIFIER_PATTERNS) {
            if (regex.containsMatchIn(text)) {
                out.add(key)
            }
        }
        return out
    }

    internal fun normalizeTypography(text: String): String {
        if (text.isBlank()) return ""
        return text
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2013', '-')
            .replace('\u2014', '-')
            .replace('\u2212', '-')
            .replace('\u3000', ' ')
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#039;", "'", ignoreCase = true)
            .replace("&#39;", "'", ignoreCase = true)
    }

    internal fun stripPromoClutter(title: String): String {
        var cur = title
        // Repeat up to 2 passes in case stacked brackets exist: "[Official Video] [4K]"
        repeat(2) {
            cur = PROMO_BRACKET_REGEX.replace(cur, " ")
        }
        cur = PROMO_PIPE_OR_DASH_SUFFIX_REGEX.replace(cur, "")
        return cur
            .replace(TRAILING_DASH_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    internal fun cleanUploaderSuffix(artist: String): String {
        return artist
            .replace(CHANNEL_SUFFIX_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    internal fun splitArtists(rawArtist: String): List<String> {
        if (rawArtist.length < 2) return computeSplitArtists(rawArtist)
        splitArtistsMemo[rawArtist]?.let { return it }
        val result = computeSplitArtists(rawArtist)
        if (splitArtistsMemo.size < LYRICS_MEMO_CAP) {
            splitArtistsMemo[rawArtist] = result
        }
        return result
    }

    private fun computeSplitArtists(rawArtist: String): List<String> {
        if (rawArtist.isBlank()) return emptyList()
        return rawArtist
            .split(MULTI_ARTIST_SPLIT_REGEX)
            .map { cleanUploaderSuffix(it).replace(PAREN_EXTRACT_REGEX, "").trim() }
            .filter { it.isNotBlank() && it.lowercase(Locale.ROOT) !in GENERIC_ARTISTS }
            .distinctBy { it.lowercase(Locale.ROOT) }
    }

    private fun extractAlternateTitles(
        cleanTitle: String,
        versionQualifiers: Set<String>,
        extractedFeat: Set<String>
    ): List<String> {
        val alternates = LinkedHashSet<String>()

        // Dual title separated by " / " (e.g. "Zara Zara / Rehnaa Hai Terre Dil Mein")
        if (cleanTitle.contains(" / ")) {
            cleanTitle.split(" / ").map { it.trim() }.filter { it.length >= 2 }.forEach {
                alternates.add(it)
            }
        }

        // Parenthesized alternate script or subtitle that is NOT a version tag, year, or feat credit
        for (match in PAREN_EXTRACT_REGEX.findAll(cleanTitle)) {
            val inner = match.groupValues[1].trim()
            if (inner.length < 2) continue
            if (YEAR_ONLY_REGEX.matches(inner)) continue
            if (VERSION_ANY_REGEX.containsMatchIn(inner)) continue
            if (extractedFeat.any { it.equals(inner, ignoreCase = true) }) continue
            val withoutParen = cleanTitle.removeRange(match.range).replace(MULTI_SPACE_REGEX, " ").trim()
            if (withoutParen.length >= 2 && withoutParen != cleanTitle) {
                alternates.add(withoutParen)
            }
            // Only treat inner itself as alternate title if it looks substantial (multiple chars or non-Latin)
            if (inner.length >= 3 || inner.any { it.code > 0x024F }) {
                alternates.add(inner)
            }
        }

        // Dash-appended movie/subtitle if not a version qualifier (e.g., "Kesariya - Brahmastra")
        val dashIdx = cleanTitle.lastIndexOf(" - ")
        if (dashIdx > 2 && versionQualifiers.isEmpty()) {
            val base = cleanTitle.substring(0, dashIdx).trim()
            if (base.length >= 2) alternates.add(base)
        }

        alternates.removeAll { it.equals(cleanTitle, ignoreCase = true) || it.length < 2 }
        return alternates.toList()
    }

    private fun computeRelaxedTitle(cleanTitle: String): String {
        val relaxed = cleanTitle
            .replace(VERSION_BRACKET_STRIP_REGEX, " ")
            .replace(VERSION_DASH_STRIP_REGEX, "")
            .replace(TRAILING_DASH_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return relaxed.ifBlank { cleanTitle }
    }

    // Compiled once: normalizeForComparison runs for every candidate during matching.
    private val NON_ALPHANUMERIC_REGEX = Regex("""[^\p{L}\p{N}\s]""")

    fun normalizeForComparison(text: String): String {
        if (text.length < 2) return computeNormalizeForComparison(text)
        normalizeForComparisonMemo[text]?.let { return it }
        val normalized = computeNormalizeForComparison(text)
        if (normalizeForComparisonMemo.size < LYRICS_MEMO_CAP) {
            normalizeForComparisonMemo[text] = normalized
        }
        return normalized
    }

    private fun computeNormalizeForComparison(text: String): String {
        if (text.isBlank()) return ""
        val nfd = Normalizer.normalize(normalizeTypography(text), Normalizer.Form.NFKC)
        return nfd.lowercase(Locale.ROOT)
            .replace(NON_ALPHANUMERIC_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private val LRC_LANGUAGE_TAG_REGEX = Regex("""(?m)^\s*\[language:\s*([A-Za-z_-]{2,12})\]""", RegexOption.IGNORE_CASE)
    private val LRC_BRACKET_PREFIX_REGEX = Regex("""^\[[^\]]*\]\s*""")
    private val LATIN_TOKEN_SPLIT_REGEX = Regex("""[^\p{L}]+""")

    private val LANGUAGE_LABELS = mapOf(
        "en" to "English", "es" to "Spanish", "pt" to "Portuguese", "fr" to "French",
        "de" to "German", "it" to "Italian", "hi" to "Hindi", "bn" to "Bengali",
        "ta" to "Tamil", "te" to "Telugu", "kn" to "Kannada", "ml" to "Malayalam",
        "gu" to "Gujarati", "pa" to "Punjabi", "or" to "Odia", "ur" to "Urdu",
        "fa" to "Persian", "ar" to "Arabic", "he" to "Hebrew", "el" to "Greek",
        "ru" to "Russian", "uk" to "Ukrainian", "zh" to "Chinese", "ja" to "Japanese",
        "ko" to "Korean", "th" to "Thai", "am" to "Amharic", "hy" to "Armenian",
        "ka" to "Georgian", "si" to "Sinhala", "my" to "Burmese", "km" to "Khmer",
        "lo" to "Lao", "mn" to "Mongolian", "id" to "Indonesian", "tr" to "Turkish",
        "pl" to "Polish", "vi" to "Vietnamese", "nl" to "Dutch"
    )

    private val LATIN_STOPWORDS: Map<String, Set<String>> = mapOf(
        "en" to setOf("the", "and", "you", "are", "with", "this", "that", "have", "will", "your", "love", "from", "when", "what", "all", "her"),
        "es" to setOf("el", "la", "los", "las", "una", "uno", "con", "por", "para", "que", "del", "amor", "corazon", "corazón", "esta", "este", "como"),
        "pt" to setOf("o", "os", "as", "um", "uma", "com", "por", "para", "que", "não", "nao", "do", "da", "dos", "das", "amor", "meu", "minha"),
        "fr" to setOf("le", "les", "des", "une", "avec", "pour", "que", "dans", "est", "sur", "pas", "amour", "mon", "ma", "mes", "nous"),
        "de" to setOf("der", "die", "das", "und", "mit", "für", "fur", "ist", "ein", "eine", "ich", "nicht", "liebe", "und", "vom", "zum", "zur"),
        "it" to setOf("il", "lo", "di", "con", "per", "che", "del", "della", "una", "uno", "amore", "sono", "noi", "non", "nel", "nella"),
        "id" to setOf("yang", "dan", "aku", "kamu", "dengan", "untuk", "dari", "ini", "itu", "tidak", "cinta", "hati", "adalah")
    )

    /**
     * Best-effort language detection for a lyrics payload: explicit LRC [language:]
     * tag first, then Unicode script dominance, then Latin stopword scoring.
     * Returns (code, label); und/Unknown when no signal is strong enough.
     */
    fun detectLyricsLanguage(lyrics: String): Pair<String, String> {
        if (lyrics.isBlank()) return "und" to "Unknown"
        LRC_LANGUAGE_TAG_REGEX.find(lyrics)?.let { match ->
            val code = match.groupValues[1].lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
            LANGUAGE_LABELS[code]?.let { return code to it }
            return code to code.uppercase(Locale.ROOT)
        }
        val sample = sampleLyricsText(lyrics)
        if (sample.isBlank()) return "und" to "Unknown"

        var latin = 0
        var devanagari = 0
        var bengali = 0
        var gurmukhi = 0
        var gujarati = 0
        var oriya = 0
        var tamil = 0
        var telugu = 0
        var kannada = 0
        var malayalam = 0
        var arabic = 0
        var urduMarks = 0
        var persianMarks = 0
        var hebrew = 0
        var greek = 0
        var cyrillic = 0
        var ukrainianMarks = 0
        var han = 0
        var kana = 0
        var hangul = 0
        var thai = 0
        var armenian = 0
        var georgian = 0
        var ethiopic = 0
        var sinhala = 0
        var myanmar = 0
        var khmer = 0
        var lao = 0
        var mongolian = 0
        var total = 0

        for (ch in sample) {
            if (!ch.isLetter()) continue
            total++
            val code = ch.code
            when {
                code in 0x0900..0x097F -> devanagari++
                code in 0x0980..0x09FF -> bengali++
                code in 0x0A01..0x0A75 -> gurmukhi++
                code in 0x0A80..0x0AFF -> gujarati++
                code in 0x0B01..0x0B77 -> oriya++
                code in 0x0B80..0x0BFF -> tamil++
                code in 0x0C00..0x0C7F -> telugu++
                code in 0x0C80..0x0CFF -> kannada++
                code in 0x0D00..0x0D7F -> malayalam++
                code in 0x0D80..0x0DFF -> sinhala++
                code in 0x0E00..0x0E7F -> thai++
                code in 0x0E80..0x0EFF -> lao++
                code in 0x1000..0x109F -> myanmar++
                code in 0x1780..0x17FF -> khmer++
                code in 0x1800..0x18AF -> mongolian++
                code in 0x3040..0x30FF -> kana++
                code in 0xAC00..0xD7AF || code in 0x1100..0x11FF || code in 0x3130..0x318F -> hangul++
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> han++
                code in 0x0590..0x05FF -> hebrew++
                code in 0x0370..0x03FF -> greek++
                code in 0x0400..0x04FF -> {
                    cyrillic++
                    if (code == 0x0456 || code == 0x0457 || code == 0x0454 || code == 0x0491) ukrainianMarks++
                }
                code in 0x0530..0x058F -> armenian++
                code in 0x10A0..0x10FF -> georgian++
                code in 0x1200..0x137F -> ethiopic++
                code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF -> {
                    arabic++
                    when (code) {
                        0x0679, 0x0688, 0x0691, 0x06D2, 0x06BE -> urduMarks++
                        0x06AF, 0x0686, 0x067E, 0x0698 -> persianMarks++
                    }
                }
                code in 0x0041..0x024F || code in 0x1E00..0x1EFF -> latin++
                else -> Unit
            }
        }
        if (total < 10) return "und" to "Unknown"

        fun scriptResult(code: String, count: Int): Pair<String, String>? =
            if (count * 100 >= total * 35) code to (LANGUAGE_LABELS[code] ?: code.uppercase(Locale.ROOT)) else null

        if (kana >= 10) return "ja" to "Japanese"
        if (hangul * 100 >= total * 35) return "ko" to "Korean"
        scriptResult("hi", devanagari)?.let { return it }
        scriptResult("bn", bengali)?.let { return it }
        scriptResult("ta", tamil)?.let { return it }
        scriptResult("te", telugu)?.let { return it }
        scriptResult("kn", kannada)?.let { return it }
        scriptResult("ml", malayalam)?.let { return it }
        scriptResult("gu", gujarati)?.let { return it }
        scriptResult("pa", gurmukhi)?.let { return it }
        scriptResult("or", oriya)?.let { return it }
        scriptResult("th", thai)?.let { return it }
        scriptResult("lo", lao)?.let { return it }
        scriptResult("my", myanmar)?.let { return it }
        scriptResult("km", khmer)?.let { return it }
        scriptResult("mn", mongolian)?.let { return it }
        scriptResult("he", hebrew)?.let { return it }
        scriptResult("el", greek)?.let { return it }
        scriptResult("hy", armenian)?.let { return it }
        scriptResult("ka", georgian)?.let { return it }
        scriptResult("am", ethiopic)?.let { return it }
        scriptResult("si", sinhala)?.let { return it }
        if (arabic * 100 >= total * 35) {
            return when {
                urduMarks >= 2 && urduMarks >= persianMarks -> "ur" to "Urdu"
                persianMarks >= 2 -> "fa" to "Persian"
                else -> "ar" to "Arabic"
            }
        }
        if (cyrillic * 100 >= total * 35) {
            return if (ukrainianMarks >= 2) "uk" to "Ukrainian" else "ru" to "Russian"
        }
        if (han * 100 >= total * 35) return "zh" to "Chinese"

        if (latin * 100 >= total * 35) {
            val tokens = sample.lowercase(Locale.ROOT)
                .split(LATIN_TOKEN_SPLIT_REGEX)
                .filter { it.length >= 2 }
                .take(400)
            var bestCode = ""
            var bestScore = 0
            for ((code, words) in LATIN_STOPWORDS) {
                var score = 0
                for (token in tokens) {
                    if (token in words) score++
                }
                if (score > bestScore) {
                    bestScore = score
                    bestCode = code
                }
            }
            if (bestCode.isNotEmpty() && bestScore >= 2) {
                return bestCode to (LANGUAGE_LABELS[bestCode] ?: bestCode.uppercase(Locale.ROOT))
            }
            return "und" to "Latin"
        }
        return "und" to "Unknown"
    }

    private fun sampleLyricsText(lyrics: String): String {
        val sb = StringBuilder(3072)
        for (rawLine in lyrics.lineSequence()) {
            var line = rawLine.trim()
            while (true) {
                val match = LRC_BRACKET_PREFIX_REGEX.find(line) ?: break
                line = line.substring(match.range.last + 1).trimStart()
            }
            if (line.isBlank()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
            if (sb.length >= 3000) break
        }
        return sb.toString()
    }

    fun buildCanonicalCacheKey(
        title: String,
        primaryArtist: String,
        versionQualifiers: Set<String> = emptySet(),
        isrc: String = "",
        durationSeconds: Int = 0
    ): String {
        val normArtist = normalizeForComparison(primaryArtist).replace(NON_ALNUM_CACHE_REGEX, "")
        val normTitle = normalizeForComparison(title).replace(NON_ALNUM_CACHE_REGEX, "")
        val qualTag = if (versionQualifiers.isEmpty()) "" else "_" + versionQualifiers.sorted().joinToString("+")
        val isrcTag = if (isrc.isNotBlank()) "_${isrc.lowercase(Locale.ROOT)}" else ""
        // Duration bucket (10s): same title+artist can be different recordings (live vs
        // studio, sped-up, movie version); without it the cache crosses them.
        val durTag = if (durationSeconds > 0) "_d${durationSeconds / 10}" else ""
        return "norm_${normArtist}_${normTitle}${qualTag}${isrcTag}${durTag}"
    }
}
