package com.anuj.obsidian.data.repository.discovery

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.RecommendationEngine
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class RecordingVariant {
    ORIGINAL,
    LIVE,
    REMIX,
    ACOUSTIC,
    INSTRUMENTAL,
    SLOWED,
    SPED_UP,
    EXTENDED,
    REMASTERED,
    KARAOKE
}

data class TrackSimilarityResult(
    val score: Float,
    val confidence: Float,
    val matchedDimensions: List<String>
)

/**
 * Pre-normalized feature snapshot for a track so scoring a seed against N candidates or running
 * multiple discovery generators (Discover, Daily Mixes, Because You Listen To, Hidden Gems, Radio)
 * parses artist lists, genres, albums, recording variants, keys, years, and language hints ONCE.
 */
data class PreparedTrackFeatures(
    val track: DownloadedTrack,
    val songKey: String,
    val canonicalIdentity: String,
    val rawArtists: List<String>,
    // Normalized form per rawArtists entry (same order/duplicates),
    // computed once in prepareFeatures so scoring loops never re-normalize.
    val normalizedArtists: List<String> = emptyList(),
    val artistNorms: Set<String>,
    val primaryArtistNorm: String,
    val genreNorm: String,
    val meaningfulGenre: Boolean,
    val albumNorm: String,
    val meaningfulAlbum: Boolean,
    val variant: RecordingVariant,
    val validBpm: Float?,
    val camelotKey: Pair<Int, Char>?,
    val validLufs: Float?,
    val languageHint: String?,
    val releaseYear: Int?,
    val metadataRichnessConfidence: Float
)

/**
 * Weighted-confidence multi-dimensional music similarity scorer and version-aware identity helper.
 *
 * Uses only genuinely available metadata (artist, featured artists, genre, album, BPM, musical key,
 * measured LUFS loudness when available, recording variant/instrumental hints, script/language hints,
 * duration, release year). Missing metadata never disqualifies a track and is never fabricated.
 */
object MusicSimilarityScorer {

    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")
    private val PROMO_PARENS_REGEX = Regex(
        "\\s*[\\(\\[](?:official\\s*(?:music\\s*)?(?:video|audio|lyric(?:s)?\\s*video|visualizer)|hd|4k|hq|full\\s*(?:song|audio|video)|audio|video|lyrics?)[\\)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val CAMELOT_REGEX = Regex("^(\\d{1,2})([AB])$", RegexOption.IGNORE_CASE)
    private val KEY_TO_CAMELOT: Map<String, Pair<Int, Char>> = mapOf(
        "c" to (8 to 'B'), "c major" to (8 to 'B'), "cmaj" to (8 to 'B'),
        "a minor" to (8 to 'A'), "am" to (8 to 'A'), "amin" to (8 to 'A'),
        "g" to (9 to 'B'), "g major" to (9 to 'B'), "gmaj" to (9 to 'B'),
        "e minor" to (9 to 'A'), "em" to (9 to 'A'), "emin" to (9 to 'A'),
        "d" to (10 to 'B'), "d major" to (10 to 'B'), "dmaj" to (10 to 'B'),
        "b minor" to (10 to 'A'), "bm" to (10 to 'A'), "bmin" to (10 to 'A'),
        "a" to (11 to 'B'), "a major" to (11 to 'B'), "amaj" to (11 to 'B'),
        "f# minor" to (11 to 'A'), "f#m" to (11 to 'A'), "gb minor" to (11 to 'A'), "gbm" to (11 to 'A'),
        "e" to (12 to 'B'), "e major" to (12 to 'B'), "emaj" to (12 to 'B'),
        "c# minor" to (12 to 'A'), "c#m" to (12 to 'A'), "db minor" to (12 to 'A'), "dbm" to (12 to 'A'),
        "b" to (1 to 'B'), "b major" to (1 to 'B'), "bmaj" to (1 to 'B'),
        "g# minor" to (1 to 'A'), "g#m" to (1 to 'A'), "ab minor" to (1 to 'A'), "abm" to (1 to 'A'),
        "f#" to (2 to 'B'), "f# major" to (2 to 'B'), "gb" to (2 to 'B'), "gb major" to (2 to 'B'),
        "d# minor" to (2 to 'A'), "d#m" to (2 to 'A'), "eb minor" to (2 to 'A'), "ebm" to (2 to 'A'),
        "c#" to (3 to 'B'), "c# major" to (3 to 'B'), "db" to (3 to 'B'), "db major" to (3 to 'B'),
        "a# minor" to (3 to 'A'), "a#m" to (3 to 'A'), "bb minor" to (3 to 'A'), "bbm" to (3 to 'A'),
        "ab" to (4 to 'B'), "ab major" to (4 to 'B'), "g#" to (4 to 'B'), "g# major" to (4 to 'B'),
        "f minor" to (4 to 'A'), "fm" to (4 to 'A'), "fmin" to (4 to 'A'),
        "eb" to (5 to 'B'), "eb major" to (5 to 'B'), "d#" to (5 to 'B'), "d# major" to (5 to 'B'),
        "c minor" to (5 to 'A'), "cm" to (5 to 'A'), "cmin" to (5 to 'A'),
        "bb" to (6 to 'B'), "bb major" to (6 to 'B'), "a#" to (6 to 'B'), "a# major" to (6 to 'B'),
        "g minor" to (6 to 'A'), "gm" to (6 to 'A'), "gmin" to (6 to 'A'),
        "f" to (7 to 'B'), "f major" to (7 to 'B'), "fmaj" to (7 to 'B'),
        "d minor" to (7 to 'A'), "dm" to (7 to 'A'), "dmin" to (7 to 'A')
    )

    private const val MAX_POSSIBLE_SIMILARITY_WEIGHT = 10.0f

    // Bounded cross-call memos. Stage-2 bundle regens re-prepare the whole library on
    // every current-track change, and normalized artist/genre/album tokens repeat
    // across thousands of tracks. Entries are validated (features) or pure (tokens),
    // so hits are exact; caps keep memory bounded on very large libraries.
    private val preparedFeaturesMemo = ConcurrentHashMap<String, PreparedTrackFeatures>(256)
    private const val PREPARED_FEATURES_MEMO_CAP = 8_192

    fun prepareFeatures(track: DownloadedTrack): PreparedTrackFeatures {
        val memoKey = if (track.id > 0L) "i:${track.id}" else "p:${track.localFilePath}"
        preparedFeaturesMemo[memoKey]?.let { cached ->
            if (hasSameFeatureInputs(cached.track, track)) {
                return if (cached.track === track) cached else cached.copy(track = track)
            }
        }
        val computed = computePreparedFeatures(track)
        if (preparedFeaturesMemo.size < PREPARED_FEATURES_MEMO_CAP) {
            preparedFeaturesMemo[memoKey] = computed
        }
        return computed
    }

    private fun hasSameFeatureInputs(a: DownloadedTrack, b: DownloadedTrack): Boolean =
        a.title == b.title && a.artist == b.artist && a.album == b.album &&
            a.genre == b.genre && a.durationSeconds == b.durationSeconds &&
            a.releaseDate == b.releaseDate && a.bpm == b.bpm &&
            a.musicalKey == b.musicalKey && a.loudnessLufs == b.loudnessLufs

    private fun computePreparedFeatures(track: DownloadedTrack): PreparedTrackFeatures {
        val rawArtists = RecommendationEngine.splitArtists(track.artist)
        val normalizedArtists = rawArtists.map { normalizeToken(it) }
        val artistNorms: Set<String>
        val primaryArtistNorm: String
        if (rawArtists.isEmpty()) {
            artistNorms = emptySet()
            primaryArtistNorm = ""
        } else if (rawArtists.size == 1) {
            val norm = normalizedArtists[0]
            if (isMeaningfulArtist(norm)) {
                primaryArtistNorm = norm
                artistNorms = setOf(norm)
            } else {
                primaryArtistNorm = ""
                artistNorms = emptySet()
            }
        } else {
            val set = LinkedHashSet<String>(rawArtists.size)
            var primary = ""
            for (i in rawArtists.indices) {
                val norm = normalizedArtists[i]
                if (isMeaningfulArtist(norm)) {
                    if (i == 0) primary = norm
                    set.add(norm)
                }
            }
            primaryArtistNorm = primary
            artistNorms = set
        }

        val genreNorm = normalizeToken(track.genre)
        val meaningfulGenre = isMeaningfulGenre(genreNorm)
        val albumNorm = normalizeToken(track.album)
        val meaningfulAlbum = isMeaningfulAlbum(albumNorm)
        val variant = detectRecordingVariant(track.title, track.album)
        val canonical = buildCanonicalTrackIdentity(track.title, primaryArtistNorm, variant)
        val validBpm = track.bpm?.takeIf { it.isFinite() && it in 40f..220f }
        val camelotKey = track.musicalKey?.takeIf { it.isNotBlank() }?.let { parseCamelotKey(it) }
        val validLufs = track.loudnessLufs?.takeIf { it.isFinite() && it in -40f..0f }
        val languageHint = inferLanguageHint(track.title, track.artist, track.album, track.genre)
        val releaseYear = extractReleaseYear(track.releaseDate)

        var richness = 0.30f
        if (primaryArtistNorm.isNotBlank()) richness += 0.20f
        if (meaningfulGenre) richness += 0.14f
        if (meaningfulAlbum) richness += 0.08f
        if (track.durationSeconds in 45..900) richness += 0.08f
        if (releaseYear != null) richness += 0.06f
        if (validBpm != null) richness += 0.07f
        if (camelotKey != null) richness += 0.04f
        if (track.loudnessLufs != null && track.loudnessLufs.isFinite()) richness += 0.03f

        return PreparedTrackFeatures(
            track = track,
            songKey = com.anuj.obsidian.data.model.PlayedSongHistory.buildSongKey(track.title, track.artist),
            canonicalIdentity = canonical,
            rawArtists = rawArtists,
            normalizedArtists = normalizedArtists,
            artistNorms = artistNorms,
            primaryArtistNorm = primaryArtistNorm,
            genreNorm = genreNorm,
            meaningfulGenre = meaningfulGenre,
            albumNorm = albumNorm,
            meaningfulAlbum = meaningfulAlbum,
            variant = variant,
            validBpm = validBpm,
            camelotKey = camelotKey,
            validLufs = validLufs,
            languageHint = languageHint,
            releaseYear = releaseYear,
            metadataRichnessConfidence = richness.coerceIn(0.30f, 1.0f)
        )
    }

    fun extractPrimaryArtistNorm(rawArtist: String): String {
        val first = RecommendationEngine.splitArtists(rawArtist).firstOrNull().orEmpty()
        val norm = normalizeToken(first)
        return if (isMeaningfulArtist(norm)) norm else ""
    }

    fun extractAllArtistNorms(rawArtist: String): Set<String> {
        val parts = RecommendationEngine.splitArtists(rawArtist)
        if (parts.isEmpty()) return emptySet()
        if (parts.size == 1) {
            val norm = normalizeToken(parts[0])
            return if (isMeaningfulArtist(norm)) setOf(norm) else emptySet()
        }
        val result = LinkedHashSet<String>(parts.size)
        for (i in parts.indices) {
            val norm = normalizeToken(parts[i])
            if (isMeaningfulArtist(norm)) result.add(norm)
        }
        return result
    }

    private fun containsInEitherIgnoreCase(a: String, b: String, needle: String): Boolean {
        return a.contains(needle, ignoreCase = true) || (b.isNotEmpty() && b.contains(needle, ignoreCase = true))
    }

    fun detectRecordingVariant(title: String, album: String = ""): RecordingVariant {
        if (title.isEmpty() && album.isEmpty()) return RecordingVariant.ORIGINAL
        return when {
            containsInEitherIgnoreCase(title, album, "karaoke") -> RecordingVariant.KARAOKE
            containsInEitherIgnoreCase(title, album, "slowed") ||
                containsInEitherIgnoreCase(title, album, "reverb") -> RecordingVariant.SLOWED
            containsInEitherIgnoreCase(title, album, "sped up") ||
                containsInEitherIgnoreCase(title, album, "speed up") ||
                containsInEitherIgnoreCase(title, album, "nightcore") -> RecordingVariant.SPED_UP
            containsInEitherIgnoreCase(title, album, "instrumental") -> RecordingVariant.INSTRUMENTAL
            containsInEitherIgnoreCase(title, album, "acoustic") ||
                containsInEitherIgnoreCase(title, album, "unplugged") -> RecordingVariant.ACOUSTIC
            containsInEitherIgnoreCase(title, album, "remix") ||
                containsInEitherIgnoreCase(title, album, "mashup") ||
                containsInEitherIgnoreCase(title, album, "club mix") ||
                containsInEitherIgnoreCase(title, album, "dj mix") -> RecordingVariant.REMIX
            containsInEitherIgnoreCase(title, album, "live") ||
                containsInEitherIgnoreCase(title, album, "concert") -> RecordingVariant.LIVE
            containsInEitherIgnoreCase(title, album, "extended") -> RecordingVariant.EXTENDED
            containsInEitherIgnoreCase(title, album, "remaster") -> RecordingVariant.REMASTERED
            else -> RecordingVariant.ORIGINAL
        }
    }

    /**
     * Canonical cross-provider track identity that deduplicates identical songs across
     * YouTube/JioSaavn/Deezer/local files while keeping distinct recording variants
     * (e.g., Live, Remix, Slowed, Acoustic, Instrumental) separate.
     */
    fun canonicalTrackIdentity(title: String, artist: String, album: String = ""): String {
        val variant = detectRecordingVariant(title, album)
        val primaryArtist = extractPrimaryArtistNorm(artist)
        return buildCanonicalTrackIdentity(title, primaryArtist, variant)
    }

    private fun buildCanonicalTrackIdentity(
        title: String,
        primaryArtistNorm: String,
        variant: RecordingVariant
    ): String {
        val stripped = if (title.indexOf('(') >= 0 || title.indexOf('[') >= 0) {
            PROMO_PARENS_REGEX.replace(title, " ")
        } else {
            title
        }
        val cleanedTitle = cleanAlnumLowerCollapsed(stripped)
        val variantTag = if (variant == RecordingVariant.ORIGINAL || variant == RecordingVariant.REMASTERED) {
            "orig"
        } else {
            variant.name.lowercase(Locale.ROOT)
        }
        return "$cleanedTitle::$primaryArtistNorm::$variantTag"
    }

    private fun cleanAlnumLowerCollapsed(input: String): String {
        val len = input.length
        if (len == 0) return ""
        val sb = StringBuilder(len)
        var lastWasSpace = true
        for (i in 0 until len) {
            val c = input[i]
            if (c in 'a'..'z' || c in '0'..'9') {
                sb.append(c)
                lastWasSpace = false
            } else if (c in 'A'..'Z') {
                sb.append((c.code + 32).toChar())
                lastWasSpace = false
            } else if (c.code >= 128 && Character.isLetterOrDigit(c)) {
                sb.append(c.lowercaseChar())
                lastWasSpace = false
            } else {
                if (!lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            }
        }
        val outLen = sb.length
        if (outLen > 0 && sb[outLen - 1] == ' ') {
            sb.setLength(outLen - 1)
        }
        return sb.toString()
    }

    fun extractReleaseYear(releaseDate: String): Int? {
        val len = releaseDate.length
        if (len < 4) return null
        // Fast path for standard "YYYY" and ISO "YYYY-MM-DD" metadata tags without invoking regex
        var start = 0
        while (start < len && releaseDate[start].isWhitespace()) start++
        if (len - start >= 4) {
            val c0 = releaseDate[start]
            val c1 = releaseDate[start + 1]
            val c2 = releaseDate[start + 2]
            val c3 = releaseDate[start + 3]
            if ((c0 == '1' && c1 == '9' || c0 == '2' && c1 == '0') &&
                c2 in '0'..'9' && c3 in '0'..'9' &&
                (start + 4 == len || !releaseDate[start + 4].isDigit())
            ) {
                val y = (c0 - '0') * 1000 + (c1 - '0') * 100 + (c2 - '0') * 10 + (c3 - '0')
                if (y in 1920..2035) return y
            }
        }
        val match = YEAR_REGEX.find(releaseDate) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        return if (year in 1920..2035) year else null
    }

    fun parseCamelotKey(rawKey: String): Pair<Int, Char>? {
        if (rawKey.isBlank()) return null
        val normalized = normalizeToken(rawKey)
        if (normalized.isEmpty()) return null
        val cleaned = if (normalized.indexOf('♭') >= 0 || normalized.indexOf('♯') >= 0) {
            normalized.replace('♭', 'b').replace('♯', '#')
        } else {
            normalized
        }
        KEY_TO_CAMELOT[cleaned]?.let { return it }
        if (cleaned.length in 2..3) {
            val direct = CAMELOT_REGEX.matchEntire(cleaned)
            if (direct != null) {
                val num = direct.groupValues[1].toIntOrNull() ?: return null
                if (num in 1..12) return num to direct.groupValues[2][0].uppercaseChar()
            }
        }
        return null
    }

    private fun detectScriptLanguage(text: String): String? {
        for (i in 0 until text.length) {
            val code = text[i].code
            if (code < 0x0400) continue
            when {
                code in 0x0900..0x097F -> return "hindi"
                code in 0x0A00..0x0A7F -> return "punjabi"
                code in 0x0B80..0x0BFF -> return "tamil"
                code in 0x0C00..0x0C7F -> return "telugu"
                code in 0x0600..0x06FF -> return "arabic"
                code in 0xAC00..0xD7AF -> return "korean"
                code in 0x3040..0x30FF -> return "japanese"
                code in 0x4E00..0x9FFF -> return "cjk"
                code in 0x0400..0x04FF -> return "cyrillic"
            }
        }
        return null
    }

    fun inferLanguageHint(title: String, artist: String, album: String, genre: String): String? {
        detectScriptLanguage(title)?.let { return it }
        detectScriptLanguage(artist)?.let { return it }
        detectScriptLanguage(album)?.let { return it }
        if (genre.isEmpty()) return null
        return when {
            genre.contains("bollywood", ignoreCase = true) || genre.contains("hindi", ignoreCase = true) -> "hindi"
            genre.contains("punjabi", ignoreCase = true) || genre.contains("bhangra", ignoreCase = true) -> "punjabi"
            genre.contains("tamil", ignoreCase = true) || genre.contains("kollywood", ignoreCase = true) -> "tamil"
            genre.contains("telugu", ignoreCase = true) || genre.contains("tollywood", ignoreCase = true) -> "telugu"
            genre.contains("k-pop", ignoreCase = true) || genre.contains("kpop", ignoreCase = true) -> "korean"
            genre.contains("j-pop", ignoreCase = true) || genre.contains("anime", ignoreCase = true) -> "japanese"
            genre.contains("latin", ignoreCase = true) || genre.contains("reggaeton", ignoreCase = true) -> "spanish"
            else -> null
        }
    }

    fun inferLanguageHint(track: DownloadedTrack): String? =
        inferLanguageHint(track.title, track.artist, track.album, track.genre)

    fun computeMetadataRichnessConfidence(track: DownloadedTrack): Float {
        var points = 0.30f // Baseline so minimal metadata tracks are still eligible
        if (extractPrimaryArtistNorm(track.artist).isNotBlank()) points += 0.20f
        if (isMeaningfulGenre(normalizeToken(track.genre))) points += 0.14f
        if (isMeaningfulAlbum(normalizeToken(track.album))) points += 0.08f
        if (track.durationSeconds in 45..900) points += 0.08f
        if (extractReleaseYear(track.releaseDate) != null) points += 0.06f
        if ((track.bpm ?: 0f) in 40f..220f) points += 0.07f
        if (!track.musicalKey.isNullOrBlank() && parseCamelotKey(track.musicalKey) != null) points += 0.04f
        if (track.loudnessLufs != null && track.loudnessLufs.isFinite()) points += 0.03f
        return points.coerceIn(0.30f, 1.0f)
    }

    fun computeSimilarity(seed: DownloadedTrack, candidate: DownloadedTrack): TrackSimilarityResult =
        computeSimilarity(prepareFeatures(seed), prepareFeatures(candidate))

    fun computeSimilarity(
        seed: PreparedTrackFeatures,
        candidate: PreparedTrackFeatures
    ): TrackSimilarityResult {
        var weightedSum = 0f
        var availableWeight = 0f
        val matched = ArrayList<String>(6)

        // 1. Artist & Featured Artist overlap (weight up to 3.4)
        val seedArtists = seed.artistNorms
        val candArtists = candidate.artistNorms
        if (seedArtists.isNotEmpty() && candArtists.isNotEmpty()) {
            availableWeight += 3.4f
            var intersectionCount = 0
            for (artist in seedArtists) {
                if (artist in candArtists) intersectionCount++
            }
            if (intersectionCount > 0) {
                val seedPrimary = seed.primaryArtistNorm.ifEmpty { seedArtists.first() }
                val candPrimary = candidate.primaryArtistNorm.ifEmpty { candArtists.first() }
                val artistSim = when {
                    seedPrimary == candPrimary -> 1.0f
                    seedPrimary in candArtists || candPrimary in seedArtists -> 0.82f
                    else -> (intersectionCount.toFloat() / maxOf(seedArtists.size, candArtists.size)).coerceAtLeast(0.55f)
                }
                weightedSum += artistSim * 3.4f
                matched.add(if (seedPrimary == candPrimary) "artist" else "featured_artist")
            }
        }

        // 2. Genre similarity (weight up to 2.1)
        if (seed.meaningfulGenre && candidate.meaningfulGenre) {
            availableWeight += 2.1f
            val genreSim = computeGenreSimilarity(seed.genreNorm, candidate.genreNorm)
            if (genreSim > 0f) {
                weightedSum += genreSim * 2.1f
                matched.add("genre")
            }
        }

        // 3. Album similarity (weight up to 1.0)
        if (seed.meaningfulAlbum && candidate.meaningfulAlbum) {
            availableWeight += 1.0f
            if (seed.albumNorm == candidate.albumNorm) {
                weightedSum += 1.0f
                matched.add("album")
            }
        }

        // 4. BPM proximity including half-time/double-time compatibility (weight up to 1.0, ONLY when real)
        val seedBpm = seed.validBpm
        val candBpm = candidate.validBpm
        if (seedBpm != null && candBpm != null) {
            availableWeight += 1.0f
            val directDelta = abs(seedBpm - candBpm)
            val halfDelta = abs(seedBpm - candBpm * 2f)
            val doubleDelta = abs(seedBpm * 2f - candBpm)
            val effectiveDelta = minOf(directDelta, halfDelta, doubleDelta)
            val bpmSim = (1f - (effectiveDelta / 30f)).coerceIn(0f, 1f)
            weightedSum += bpmSim * 1.0f
            if (bpmSim >= 0.6f) matched.add("bpm")
        }

        // 5. Musical Key (Camelot harmonic wheel, weight up to 0.7, ONLY when real)
        val seedKey = seed.camelotKey
        val candKey = candidate.camelotKey
        if (seedKey != null && candKey != null) {
            availableWeight += 0.7f
            val keySim = camelotCompatibility(seedKey, candKey)
            weightedSum += keySim * 0.7f
            if (keySim >= 0.75f) matched.add("musical_key")
        }

        // 6. Measured Loudness / Energy proxy (weight up to 0.6, ONLY when real LUFS exists)
        val seedLufs = seed.validLufs
        val candLufs = candidate.validLufs
        if (seedLufs != null && candLufs != null) {
            availableWeight += 0.6f
            val lufsSim = (1f - (abs(seedLufs - candLufs) / 10f)).coerceIn(0f, 1f)
            weightedSum += lufsSim * 0.6f
            if (lufsSim >= 0.65f) matched.add("energy")
        }

        // 7. Recording Variant & Instrumental coherence (weight up to 0.5)
        val seedVariant = seed.variant
        val candVariant = candidate.variant
        availableWeight += 0.5f
        val variantSim = when {
            seedVariant == candVariant -> 1.0f
            seedVariant == RecordingVariant.ORIGINAL && candVariant == RecordingVariant.REMASTERED -> 0.95f
            seedVariant == RecordingVariant.REMASTERED && candVariant == RecordingVariant.ORIGINAL -> 0.95f
            seedVariant == RecordingVariant.INSTRUMENTAL || candVariant == RecordingVariant.INSTRUMENTAL -> 0.15f
            candVariant == RecordingVariant.KARAOKE && seedVariant != RecordingVariant.KARAOKE -> 0.0f
            candVariant == RecordingVariant.SLOWED || candVariant == RecordingVariant.SPED_UP -> 0.25f
            else -> 0.55f
        }
        weightedSum += variantSim * 0.5f

        // 8. Language / script alignment (weight up to 0.35 when both inferred)
        val seedLang = seed.languageHint
        val candLang = candidate.languageHint
        if (seedLang != null && candLang != null) {
            availableWeight += 0.35f
            if (seedLang == candLang) {
                weightedSum += 0.35f
                matched.add("language")
            }
        }

        // 9. Duration proximity (weight up to 0.2)
        if (seed.track.durationSeconds >= 45 && candidate.track.durationSeconds >= 45) {
            availableWeight += 0.2f
            val delta = abs(seed.track.durationSeconds - candidate.track.durationSeconds)
            val durSim = (1f - (delta / 120f)).coerceIn(0f, 1f)
            weightedSum += durSim * 0.2f
        }

        // 10. Release year proximity (weight up to 0.15 when both valid)
        val seedYear = seed.releaseYear
        val candYear = candidate.releaseYear
        if (seedYear != null && candYear != null) {
            availableWeight += 0.15f
            val yearSim = (1f - (abs(seedYear - candYear) / 15f)).coerceIn(0f, 1f)
            weightedSum += yearSim * 0.15f
            if (yearSim >= 0.7f) matched.add("era")
        }

        if (availableWeight <= 0f) {
            return TrackSimilarityResult(score = 0f, confidence = 0.25f, matchedDimensions = emptyList())
        }
        val rawScore = (weightedSum / availableWeight).coerceIn(0f, 1f)
        val confidence = (availableWeight / MAX_POSSIBLE_SIMILARITY_WEIGHT).coerceIn(0.25f, 1.0f)
        return TrackSimilarityResult(
            score = rawScore,
            confidence = confidence,
            matchedDimensions = matched
        )
    }

    private fun isGenreDelimiter(c: Char): Boolean = c == ' ' || c == '-' || c == '/' || c == '&'

    private fun extractGenreTokens(genre: String): Set<String> {
        val len = genre.length
        var tokens: HashSet<String>? = null
        var start = 0
        for (i in 0..len) {
            if (i == len || isGenreDelimiter(genre[i])) {
                if (i - start >= 3) {
                    val set = tokens ?: HashSet<String>(4).also { tokens = it }
                    set.add(genre.substring(start, i))
                }
                start = i + 1
            }
        }
        return tokens ?: emptySet()
    }

    private fun computeGenreSimilarity(a: String, b: String): Float {
        if (a == b) return 1.0f
        if (a.contains(b) || b.contains(a)) return 0.75f
        val tokensA = extractGenreTokens(a)
        if (tokensA.isEmpty()) return 0f
        val tokensB = extractGenreTokens(b)
        if (tokensB.isEmpty()) return 0f
        var overlap = 0
        for (t in tokensA) {
            if (t in tokensB) overlap++
        }
        if (overlap == 0) return 0f
        return (overlap.toFloat() / maxOf(tokensA.size, tokensB.size)).coerceIn(0.35f, 0.85f)
    }

    private fun camelotCompatibility(a: Pair<Int, Char>, b: Pair<Int, Char>): Float {
        if (a == b) return 1.0f
        val circularDiff = minOf(abs(a.first - b.first), 12 - abs(a.first - b.first))
        return when {
            circularDiff == 0 && a.second != b.second -> 0.88f // Relative major/minor
            circularDiff == 1 && a.second == b.second -> 0.85f // Adjacent fifth
            circularDiff == 1 && a.second != b.second -> 0.55f
            circularDiff == 2 && a.second == b.second -> 0.45f
            else -> 0.10f
        }
    }

    // Delegates to RecommendationEngine.normalizeText, which memoizes at the choke point.
    fun normalizeToken(input: String): String = RecommendationEngine.normalizeText(input)

    fun isMeaningfulArtist(normArtist: String): Boolean {
        return normArtist.isNotBlank() &&
            normArtist != "unknown artist" &&
            normArtist != "unknown" &&
            normArtist != "various artists"
    }

    fun isMeaningfulGenre(normGenre: String): Boolean {
        return normGenre.isNotBlank() &&
            normGenre != "unknown" &&
            normGenre != "lossless" &&
            normGenre != "lossless master" &&
            normGenre != "lossless studio" &&
            normGenre != "single"
    }

    fun isMeaningfulAlbum(normAlbum: String): Boolean {
        return normAlbum.isNotBlank() &&
            normAlbum != "unknown" &&
            normAlbum != "unknown album" &&
            normAlbum != "single"
    }
}
