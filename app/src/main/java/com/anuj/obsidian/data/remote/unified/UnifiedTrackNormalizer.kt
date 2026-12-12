package com.anuj.obsidian.data.remote.unified

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiMatchScoring
import java.util.Locale
import kotlin.math.abs

object UnifiedTrackNormalizer {

    private val YT_VIDEO_ID_WATCH_REGEX = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})""")
    private val YT_RAW_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val NOISE_TAG_REGEX = Regex(
        """[\(\[]\s*(?:official(?:\s+music)?\s+video|official\s+audio|official\s+lyric(?:s)?\s+video|lyric(?:s)?\s+video|lyrics?|audio(?:\s+only)?|visualizer|music\s+video|hd|hq|4k(?:\s+remaster)?|mv|m/v|full\s+song|full\s+audio|video\s+song)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_UPLOAD_NOISE_REGEX = Regex(
        """(?:\s*[-|]\s*(?:official(?:\s+music)?\s+video|official\s+audio|lyric(?:s)?\s+video|lyrics?|full\s+song|audio))$""",
        RegexOption.IGNORE_CASE
    )
    private val CHANNEL_SUFFIX_REGEX = Regex("""\s*(?:-\s*topic|official|vevo)$""", RegexOption.IGNORE_CASE)
    private val FEAT_SPLIT_REGEX = Regex("""\b(?:feat\.?|ft\.?|featuring|with)\b.*$""", RegexOption.IGNORE_CASE)
    private val MULTI_ARTIST_DELIM_REGEX = Regex("""\s*(?:,|&|\bx\b|\band\b|/)\s*""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val BRACKETED_SEGMENT_REGEX = Regex("""[\(\[].*?[\)\]]""")
    private val SYNTHETIC_ISRC_REGEX = Regex("""^(?:USFLAC|JAM)\d+$""", RegexOption.IGNORE_CASE)

    private val EDITION_QUALIFIER_PATTERNS: List<Pair<String, Regex>> = listOf(
        "remix" to Regex("""\bremix\b|\brework\b|\bbootleg\b|\bflip\b|\bedm\s+mix\b""", RegexOption.IGNORE_CASE),
        "live" to Regex("""\blive\b|\bconcert\b|\btour\s+version\b""", RegexOption.IGNORE_CASE),
        "acoustic" to Regex("""\bacoustic\b""", RegexOption.IGNORE_CASE),
        "unplugged" to Regex("""\bunplugged\b""", RegexOption.IGNORE_CASE),
        "instrumental" to Regex("""\binstrumental\b""", RegexOption.IGNORE_CASE),
        "karaoke" to Regex("""\bkaraoke\b""", RegexOption.IGNORE_CASE),
        "cover" to Regex("""\bcover\b|\btribute\b""", RegexOption.IGNORE_CASE),
        "slowed" to Regex("""\bslowed\b|\bslowed\s*\+?\s*reverb\b|\bchopped\b""", RegexOption.IGNORE_CASE),
        "reverb" to Regex("""\breverb\b""", RegexOption.IGNORE_CASE),
        "nightcore" to Regex("""\bnightcore\b""", RegexOption.IGNORE_CASE),
        "sped_up" to Regex("""\bsped\s*up\b|\bspeed\s*up\b|\bfast\s+version\b""", RegexOption.IGNORE_CASE),
        "acapella" to Regex("""\bacapella\b|\ba\s+cappella\b""", RegexOption.IGNORE_CASE),
        "radio_edit" to Regex("""\bradio\s+edit\b""", RegexOption.IGNORE_CASE),
        "extended" to Regex("""\bextended(?:\s+mix|\s+version)?\b|\bclub\s+mix\b""", RegexOption.IGNORE_CASE),
        "remaster" to Regex("""\bremaster(?:ed)?\b""", RegexOption.IGNORE_CASE),
        "orchestral" to Regex("""\borchestral\b|\bsymphonic\b""", RegexOption.IGNORE_CASE),
        "demo" to Regex("""\bdemo\b""", RegexOption.IGNORE_CASE),
        "lo_fi" to Regex("""\blo[\s-]?fi\b""", RegexOption.IGNORE_CASE),
        "8d" to Regex("""\b8d\b|\b16d\b""", RegexOption.IGNORE_CASE)
    )
    private val EDITION_QUALIFIER_ANY_REGEX = Regex(
        """\b(?:remix|rework|bootleg|flip|edm\s+mix|live|concert|tour\s+version|acoustic|unplugged|instrumental|karaoke|cover|tribute|slowed|chopped|reverb|nightcore|sped\s*up|speed\s*up|fast\s+version|acapella|a\s+cappella|radio\s+edit|extended|club\s+mix|remaster(?:ed)?|orchestral|symphonic|demo|lo[\s-]?fi|8d|16d)\b""",
        RegexOption.IGNORE_CASE
    )

    data class NormalizedTrackMeta(
        val displayTitle: String,
        val displayArtist: String,
        val coreTitle: String,
        val primaryArtist: String,
        val editionQualifiers: Set<String>,
        val realIsrc: String,
        val youtubeVideoId: String,
        val canonicalBucketKey: String
    )

    fun extractYouTubeVideoId(urlOrId: String): String {
        val raw = urlOrId.trim()
        if (raw.isBlank()) return ""
        val withoutPrefix = raw.removePrefix("yt_").removePrefix("ytm_")
        if (YT_RAW_ID_REGEX.matches(withoutPrefix) && !raw.startsWith("saavn_", true) && !raw.startsWith("deezer_", true)) {
            if (raw.startsWith("yt_") || raw.startsWith("ytm_") || !raw.contains("://")) {
                return withoutPrefix
            }
        }
        val match = YT_VIDEO_ID_WATCH_REGEX.find(raw)
        if (match != null) return match.groupValues[1]
        return ""
    }

    fun isYouTubeUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.contains("youtube.com/") ||
            lower.contains("music.youtube.com/") ||
            lower.contains("youtu.be/")
    }

    fun isAuthenticIsrc(isrc: String): Boolean {
        val clean = isrc.trim()
        if (clean.length < 10) return false
        return !SYNTHETIC_ISRC_REGEX.matches(clean)
    }

    fun cleanYouTubeTitleAndArtist(rawTitle: String, rawChannelOrArtist: String): Pair<String, String> {
        var artist = rawChannelOrArtist.trim()
            .replace(CHANNEL_SUFFIX_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        var title = MusicApiMatchScoring.cleanHtmlEntities(rawTitle)
            .replace(NOISE_TAG_REGEX, " ")
            .replace(TRAILING_UPLOAD_NOISE_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        // Split "Artist - Song Title" common on YouTube when title includes dash separator
        val dashIdx = title.indexOf(" - ")
        if (dashIdx in 2..45) {
            val leftPart = title.substring(0, dashIdx).trim()
            val rightPart = title.substring(dashIdx + 3).trim()
            if (leftPart.isNotBlank() && rightPart.isNotBlank()) {
                val artistLooksGeneric = artist.isBlank() ||
                    artist.equals("YouTube", true) ||
                    artist.equals("YouTube Music", true) ||
                    artist.contains("records", true) ||
                    artist.contains("music", true) ||
                    artist.contains(leftPart, true) ||
                    leftPart.contains(artist, true) ||
                    !rightPart.contains(" - ")
                if (artistLooksGeneric && !leftPart.contains("episode", true)) {
                    artist = leftPart.replace(CHANNEL_SUFFIX_REGEX, "").trim()
                    title = rightPart
                }
            }
        }

        if (artist.isBlank()) artist = "Unknown Artist"
        if (title.isBlank()) title = rawTitle.trim().ifBlank { "Unknown Track" }
        return title to artist
    }

    fun extractVersionQualifiers(title: String, isExplicit: Boolean = false): Set<String> {
        var result: LinkedHashSet<String>? = null
        fun addQualifier(key: String) {
            val set = result ?: LinkedHashSet<String>(4).also { result = it }
            set.add(key)
        }
        if (EDITION_QUALIFIER_ANY_REGEX.containsMatchIn(title)) {
            for ((key, regex) in EDITION_QUALIFIER_PATTERNS) {
                if (regex.containsMatchIn(title)) {
                    addQualifier(key)
                }
            }
        }
        val lower = title.lowercase(Locale.ROOT)
        if (lower.contains("(clean") || lower.contains("[clean") || lower.endsWith(" clean")) {
            addQualifier("clean")
        }
        if (isExplicit || lower.contains("(explicit") || lower.contains("[explicit")) {
            // Do NOT force explicit into edition set unless another explicit/clean tag distinguishes
            // Catalog APIs mark explicit via boolean while YouTube rarely marks explicit boolean on search.
            if (lower.contains("(explicit") || lower.contains("[explicit")) {
                addQualifier("explicit")
            }
        }
        return result ?: emptySet()
    }

    fun normalizeCoreTitle(rawTitle: String): String {
        val cleaned = MusicApiMatchScoring.cleanHtmlEntities(rawTitle)
            .lowercase(Locale.ROOT)
            .replace(NOISE_TAG_REGEX, " ")
            .replace(TRAILING_UPLOAD_NOISE_REGEX, "")
            .replace(FEAT_SPLIT_REGEX, " ")
            .replace(BRACKETED_SEGMENT_REGEX, " ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return cleaned
    }

    fun normalizePrimaryArtist(rawArtist: String): String {
        val cleaned = MusicApiMatchScoring.cleanHtmlEntities(rawArtist)
            .replace(CHANNEL_SUFFIX_REGEX, "")
            .replace(FEAT_SPLIT_REGEX, "")
            .split(MULTI_ARTIST_DELIM_REGEX)
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return cleaned
    }

    fun normalizeItem(item: SearchResultItem, candidateUrl: String = ""): NormalizedTrackMeta {
        val looksYouTube = item.provider.contains("YouTube", true) ||
            item.id.startsWith("yt_", true) ||
            item.id.startsWith("ytm_", true) ||
            isYouTubeUrl(candidateUrl)
        val (displayTitle, displayArtist) = if (looksYouTube) {
            cleanYouTubeTitleAndArtist(item.title, item.artist)
        } else {
            MusicApiMatchScoring.cleanHtmlEntities(item.title).trim() to
                MusicApiMatchScoring.cleanHtmlEntities(item.artist).trim()
        }
        val coreTitle = normalizeCoreTitle(displayTitle).ifBlank {
            displayTitle.lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, " ").replace(MULTI_SPACE_REGEX, " ").trim()
        }
        val primaryArtist = normalizePrimaryArtist(displayArtist)
        val qualifierSource = if (displayTitle == item.title) displayTitle else "$displayTitle ${item.title}"
        val qualifiers = extractVersionQualifiers(qualifierSource, item.isExplicit)
        val realIsrc = item.isrc.trim().takeIf { isAuthenticIsrc(it) }.orEmpty()
        val videoId = extractYouTubeVideoId(candidateUrl).ifBlank { extractYouTubeVideoId(item.id) }
        val editionKey = when (qualifiers.size) {
            0 -> ""
            1 -> qualifiers.first()
            else -> qualifiers.sorted().joinToString("+")
        }
        val bucketKey = "${coreTitle}__${primaryArtist}__$editionKey"
        return NormalizedTrackMeta(
            displayTitle = displayTitle,
            displayArtist = displayArtist,
            coreTitle = coreTitle,
            primaryArtist = primaryArtist,
            editionQualifiers = qualifiers,
            realIsrc = realIsrc,
            youtubeVideoId = videoId,
            canonicalBucketKey = bucketKey
        )
    }

    fun areSameRecording(
        itemA: SearchResultItem,
        metaA: NormalizedTrackMeta,
        itemB: SearchResultItem,
        metaB: NormalizedTrackMeta
    ): Boolean {
        // 1. Exact YouTube video ID match -> same source recording
        if (metaA.youtubeVideoId.isNotBlank() && metaA.youtubeVideoId == metaB.youtubeVideoId) {
            return true
        }
        // 2. Authentic ISRC match -> same exact recording (preserving distinct edits if explicit qualifier differs)
        if (metaA.realIsrc.isNotBlank() && metaA.realIsrc.equals(metaB.realIsrc, ignoreCase = true) &&
            metaA.editionQualifiers == metaB.editionQualifiers
        ) {
            return true
        }
        // 3. Preserve distinct recordings/versions (Remix vs Original vs Live vs Acoustic vs Cover vs Slowed)
        if (metaA.editionQualifiers != metaB.editionQualifiers) {
            return false
        }
        // 4. Clean/Explicit tag explicit conflict check
        if ((("clean" in metaA.editionQualifiers) != ("clean" in metaB.editionQualifiers))) {
            return false
        }
        // 5. Duration compatibility: if both tracks report genuine durations (> 15s), avoid merging
        //    radically different edits (e.g., 3m radio cut vs 8m extended club version).
        val durA = itemA.durationSeconds
        val durB = itemB.durationSeconds
        if (durA > 15 && durB > 15 && abs(durA - durB) > 14) {
            return false
        }
        // 6. Core title + artist fuzzy comparison
        if (metaA.coreTitle.isBlank() || metaB.coreTitle.isBlank()) return false
        val titleScore = if (metaA.coreTitle == metaB.coreTitle) {
            1.0
        } else {
            MusicApiMatchScoring.calculateTrackTitleMatchScore(metaA.coreTitle, metaB.coreTitle)
        }
        if (titleScore < 0.86) return false

        val artistUnknownA = MusicApiMatchScoring.isPlaceholderArtist(metaA.displayArtist) || metaA.primaryArtist.isBlank()
        val artistUnknownB = MusicApiMatchScoring.isPlaceholderArtist(metaB.displayArtist) || metaB.primaryArtist.isBlank()
        if (artistUnknownA || artistUnknownB) {
            // Only merge when core titles are virtually identical and both share durations closely
            return titleScore >= 0.94 && durA > 15 && durB > 15 && abs(durA - durB) <= 6
        }

        val artistScore = if (metaA.primaryArtist == metaB.primaryArtist) {
            1.0
        } else {
            MusicApiMatchScoring.matchArtistsWithSingerId(
                metaA.displayArtist,
                itemA.artistId,
                metaB.displayArtist,
                itemB.artistId
            )
        }
        return artistScore >= 0.72
    }

    fun isDerivativeArtistOrChannel(artistOrChannel: String): Boolean {
        val lower = artistOrChannel.trim().lowercase(Locale.ROOT)
        if (lower.isBlank()) return false
        return lower.contains("karaoke") ||
            lower.contains("tribute") ||
            lower.contains("cover band") ||
            lower.contains("8d audio") ||
            lower.contains("ringtone") ||
            lower.contains("nightcore") ||
            lower.contains("slowed") ||
            lower.contains("sped up") ||
            lower.contains("speed up") ||
            lower.contains("lullaby")
    }

    private val EXPLICIT_EDITION_TAG_IN_ALBUM_REGEX = Regex(
        """[\(\[]\s*(?:remix|live|cover|acoustic|unplugged|slowed|sped\s*up|speed\s*up|reverb|nightcore|karaoke|instrumental)\s*[\)\]]|\b(?:karaoke|tribute|slowed\s*\+?\s*reverb|sped\s*up|cover\s+version)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Enforces recording-level equivalence across providers before substituting an alternate
     * stream or candidate: compares version indicators (remix, cover, live, acoustic, slowed,
     * sped-up, etc.), authentic ISRC codes, duration, core title, and artist.
     */
    fun isRecordingCompatible(
        reqTitle: String,
        reqArtist: String,
        reqAlbum: String = "",
        reqDurationSec: Int = 0,
        reqIsrc: String = "",
        reqArtistId: String = "",
        candTitle: String,
        candArtist: String,
        candAlbum: String = "",
        candDurationSec: Int = 0,
        candIsrc: String = "",
        candArtistId: String = ""
    ): Boolean {
        val reqQualifiers = extractVersionQualifiers(reqTitle)
        val candQualifiers = extractVersionQualifiers(candTitle)
        if (reqQualifiers != candQualifiers) return false

        // Reject derivative channels/artists or explicit edition-tagged albums when original recording is requested.
        if (reqQualifiers.isEmpty()) {
            if (isDerivativeArtistOrChannel(candArtist)) return false
            if (candAlbum.isNotBlank() &&
                !EXPLICIT_EDITION_TAG_IN_ALBUM_REGEX.containsMatchIn(reqAlbum) &&
                EXPLICIT_EDITION_TAG_IN_ALBUM_REGEX.containsMatchIn(candAlbum)
            ) {
                return false
            }
        }

        val cleanReqIsrc = reqIsrc.trim().takeIf { isAuthenticIsrc(it) }.orEmpty()
        val cleanCandIsrc = candIsrc.trim().takeIf { isAuthenticIsrc(it) }.orEmpty()
        if (cleanReqIsrc.isNotBlank() && cleanCandIsrc.isNotBlank()) {
            if (!cleanReqIsrc.equals(cleanCandIsrc, ignoreCase = true)) {
                return false
            }
            return true
        }

        if (reqDurationSec > 15 && candDurationSec > 15) {
            val allowedDiff = (reqDurationSec * 0.18).toInt().coerceIn(14, 24)
            if (abs(reqDurationSec - candDurationSec) > allowedDiff) {
                return false
            }
        }

        val cleanReqTitle = normalizeCoreTitle(reqTitle).ifBlank { MusicApiMatchScoring.cleanSearchTitleForMatch(reqTitle) }
        val cleanCandTitle = normalizeCoreTitle(candTitle).ifBlank { MusicApiMatchScoring.cleanSearchTitleForMatch(candTitle) }
        if (cleanReqTitle.isBlank() || cleanCandTitle.isBlank()) return false

        val titleScore = MusicApiMatchScoring.calculateTrackTitleMatchScore(cleanReqTitle, cleanCandTitle)
        if (titleScore < 0.72) return false

        val reqArtistKnown = !MusicApiMatchScoring.isPlaceholderArtist(reqArtist)
        if (!reqArtistKnown) {
            return titleScore >= 0.85
        }
        val artistScore = MusicApiMatchScoring.matchArtistsWithSingerId(reqArtist, reqArtistId, candArtist, candArtistId)
        return artistScore >= 0.62
    }
}
