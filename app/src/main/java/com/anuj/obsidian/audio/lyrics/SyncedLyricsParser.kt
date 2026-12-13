package com.anuj.obsidian.audio.lyrics

import android.os.Build
import androidx.compose.runtime.Immutable
import java.util.regex.Pattern
import kotlin.math.abs

@Immutable
data class SyncedWordToken(
    val word: String,
    val startMs: Long,
    val endMs: Long,
    val romanized: String = ""
)

@Immutable
data class SyncedLyricLine(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val rawText: String,
    val romanizedText: String = "",
    val translationText: String = "",
    val words: List<SyncedWordToken> = emptyList(),
    val hasExplicitWordTimings: Boolean = false
) {
    val timeSeconds: Float
        get() = if (startMs >= 0L) startMs / 1000f else -1f
}

@Immutable
data class SyncedLyricsPlaybackSnapshot(
    val currentLineIndex: Int = -1,
    val activeWordIndex: Int = -1,
    val activeWordProgressRatio: Float = 0.0f,
    val activeLineProgressRatio: Float = 0.0f
)

/**
 * Syllable/Word-Timed Karaoke Lyrics Parser (LRC + Enhanced LRC `<mm:ss.xx>`).
 * Supports bilingual inline & secondary LRC translation merging, phonetic romanization
 * (Hindi/Devanagari, Japanese Romaji with digraphs/sokuon/n-lookahead, Korean Hangul liaison,
 * and Chinese Pinyin), and proportional word timing synthesis when word tags are absent.
 */
object SyncedLyricsParser {
    private val LINE_TIME_TAG_PATTERN = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val WORD_TIME_TAG_PATTERN = Pattern.compile("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>")
    private val OFFSET_TAG_PATTERN = Pattern.compile("^\\[offset:\\s*([+-]?\\d+)\\]$", Pattern.CASE_INSENSITIVE)
    private val METADATA_HEADER_PATTERN = Pattern.compile("^\\[[a-zA-Z]+:.*\\]$")
    private val VOCAL_PREFIX_REGEX = Regex("^(?:\\[?v\\d+:?\\s*\\]?|\\bv\\d+:\\s*)")
    private const val PARSED_LYRICS_CACHE_MAX = 32
    private val parsedLyricsCache = object : java.util.LinkedHashMap<String, List<SyncedLyricLine>>(
        PARSED_LYRICS_CACHE_MAX + 1,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SyncedLyricLine>>?): Boolean {
            return size > PARSED_LYRICS_CACHE_MAX
        }
    }
    private val icuLatinTransliterator: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
            }.onFailure { e ->
                android.util.Log.w("SyncedLyricsParser", "ICU Latin transliterator unavailable: ${e.message}")
            }.getOrNull()
        } else {
            null
        }
    }

    fun parseWithTranslation(mainLrc: String, translationLrc: String): List<SyncedLyricLine> =
        parse(mainLrc, translationLrc)

    fun trimMemoryCache(evictAll: Boolean = false) {
        synchronized(parsedLyricsCache) {
            if (evictAll) {
                parsedLyricsCache.clear()
            } else {
                val targetSize = (PARSED_LYRICS_CACHE_MAX / 2).coerceAtLeast(4)
                val iter = parsedLyricsCache.entries.iterator()
                while (parsedLyricsCache.size > targetSize && iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
        }
    }

    fun getCached(rawLrc: String, translationLrc: String = ""): List<SyncedLyricLine>? {
        if (rawLrc.isBlank()) return emptyList()
        val cacheKey = "${rawLrc.hashCode()}_${rawLrc.length}_${translationLrc.hashCode()}_${translationLrc.length}"
        return synchronized(parsedLyricsCache) {
            parsedLyricsCache[cacheKey]
        }
    }

    @JvmOverloads
    fun parse(rawLrc: String, translationLrc: String = ""): List<SyncedLyricLine> {
        if (rawLrc.isBlank()) return emptyList()
        val cacheKey = "${rawLrc.hashCode()}_${rawLrc.length}_${translationLrc.hashCode()}_${translationLrc.length}"
        synchronized(parsedLyricsCache) {
            parsedLyricsCache[cacheKey]?.let { return it }
        }

        val normalizedLrc = KaraokeEnhancerAndCardExporter.normalizeLyricsFormat(rawLrc)
        if (normalizedLrc.isBlank()) return emptyList()

        val result = parseInternal(normalizedLrc, translationLrc)
        if (result.isNotEmpty()) {
            synchronized(parsedLyricsCache) {
                parsedLyricsCache[cacheKey] = result
            }
        }
        return result
    }

    private fun parseInternal(normalizedLrc: String, translationLrc: String): List<SyncedLyricLine> {

        val parsedTranslation = if (translationLrc.isNotBlank()) parseRawEntries(translationLrc) else null
        val mainParsed = parseRawEntries(normalizedLrc)
        val rawEntries = mainParsed.entries
        val anyTimeTagFound = mainParsed.anyTimeTagFound

        if (!anyTimeTagFound) {
            val plainTranslations = parsedTranslation?.entries ?: emptyList()
            return rawEntries.mapIndexed { idx, entry ->
                val secondaryTrans = plainTranslations.getOrNull(idx)?.rawText?.takeIf { it != entry.rawText }.orEmpty()
                SyncedLyricLine(
                    index = idx,
                    startMs = -1L,
                    endMs = -1L,
                    rawText = entry.rawText,
                    romanizedText = romanize(entry.rawText),
                    translationText = secondaryTrans,
                    words = emptyList(),
                    hasExplicitWordTimings = false
                )
            }
        }

        val sorted = rawEntries
            .filter { it.startMs >= 0L && it.rawText.isNotBlank() }
            .sortedBy { it.startMs }

        // Merge consecutive lines with near-identical timestamps (<=350ms) as inline translations
        val merged = mutableListOf<MergedLyricEntry>()
        var i = 0
        while (i < sorted.size) {
            val current = sorted[i]
            if (i + 1 < sorted.size) {
                val next = sorted[i + 1]
                if (abs(current.startMs - next.startMs) <= 350L && current.rawText != next.rawText) {
                    merged.add(
                        MergedLyricEntry(
                            startMs = current.startMs,
                            rawText = current.rawText,
                            translationText = next.rawText,
                            words = current.words,
                            hasExplicitWords = current.words.isNotEmpty()
                        )
                    )
                    i += 2
                    continue
                }
            }
            merged.add(
                MergedLyricEntry(
                    startMs = current.startMs,
                    rawText = current.rawText,
                    translationText = "",
                    words = current.words,
                    hasExplicitWords = current.words.isNotEmpty()
                )
            )
            i++
        }

        // Align secondary translation LRC lines when provided
        val syncedTranslations = parsedTranslation?.entries
            ?.filter { it.startMs >= 0L && it.rawText.isNotBlank() }
            ?.sortedBy { it.startMs }
            .orEmpty()
        val plainTranslationLines = parsedTranslation?.entries
            ?.filter { it.rawText.isNotBlank() }
            .orEmpty()

        return merged.mapIndexed { idx, item ->
            val nextStart = if (idx < merged.size - 1) merged[idx + 1].startMs else (item.startMs + 5000L)
            val lineEndMs = if (nextStart > item.startMs) {
                minOf(item.startMs + 8000L, nextStart)
            } else {
                item.startMs + 4000L
            }

            val finalizedWords = if (item.words.isNotEmpty()) {
                item.words.mapIndexed { wIdx, w ->
                    val resolvedEnd = when {
                        w.endMs > w.startMs -> w.endMs
                        wIdx < item.words.size - 1 && item.words[wIdx + 1].startMs > w.startMs ->
                            item.words[wIdx + 1].startMs
                        lineEndMs > w.startMs -> lineEndMs
                        else -> w.startMs + 400L
                    }
                    w.copy(endMs = resolvedEnd)
                }
            } else {
                synthesizeWordTimings(item.rawText, item.startMs, lineEndMs)
            }

            val resolvedTranslation = when {
                item.translationText.isNotBlank() -> item.translationText
                syncedTranslations.isNotEmpty() -> {
                    // syncedTranslations is sorted by startMs; binary search nearest timestamp in O(log M)
                    val rawIdx = syncedTranslations.binarySearch { it.startMs.compareTo(item.startMs) }
                    val candidate = if (rawIdx >= 0) {
                        syncedTranslations[rawIdx]
                    } else {
                        val ins = -(rawIdx + 1)
                        val prev = syncedTranslations.getOrNull(ins - 1)
                        val next = syncedTranslations.getOrNull(ins)
                        when {
                            prev == null -> next
                            next == null -> prev
                            abs(prev.startMs - item.startMs) <= abs(next.startMs - item.startMs) -> prev
                            else -> next
                        }
                    }
                    candidate
                        ?.takeIf { abs(it.startMs - item.startMs) <= 600L && it.rawText != item.rawText }
                        ?.rawText
                        .orEmpty()
                }
                plainTranslationLines.size == merged.size -> {
                    plainTranslationLines.getOrNull(idx)?.rawText
                        ?.takeIf { it != item.rawText }
                        .orEmpty()
                }
                else -> ""
            }

            SyncedLyricLine(
                index = idx,
                startMs = item.startMs,
                endMs = lineEndMs,
                rawText = item.rawText,
                romanizedText = romanize(item.rawText),
                translationText = resolvedTranslation,
                words = finalizedWords,
                hasExplicitWordTimings = item.hasExplicitWords
            )
        }
    }

    private fun parseRawEntries(rawLrc: String): ParsedRawResult {
        val rawEntries = ArrayList<TempLyricEntry>(48)
        var offsetMs = 0L
        var anyTimeTagFound = false
        val offsetMatcher = OFFSET_TAG_PATTERN.matcher("")
        val metaHeaderMatcher = METADATA_HEADER_PATTERN.matcher("")
        val lineMatcher = LINE_TIME_TAG_PATTERN.matcher("")
        val wordStripMatcher = WORD_TIME_TAG_PATTERN.matcher("")
        var extraStartTimes: ArrayList<Long>? = null

        var lineStart = 0
        val totalLen = rawLrc.length
        while (lineStart <= totalLen) {
            var lineEnd = rawLrc.indexOf('\n', lineStart)
            if (lineEnd < 0) lineEnd = totalLen
            val trimmed = rawLrc.substring(lineStart, lineEnd).trim()
            lineStart = lineEnd + 1
            if (trimmed.isEmpty()) continue

            if (trimmed[0] == '[') {
                offsetMatcher.reset(trimmed)
                if (offsetMatcher.matches()) {
                    offsetMs = offsetMatcher.group(1)?.toLongOrNull() ?: 0L
                    continue
                }
                if (trimmed[trimmed.length - 1] == ']') {
                    metaHeaderMatcher.reset(trimmed)
                    if (metaHeaderMatcher.matches()) {
                        continue
                    }
                }
            }

            lineMatcher.reset(trimmed)
            var firstStartMs = -1L
            var hasMultiTimestamps = false
            var lastTagEnd = 0

            while (lineMatcher.find()) {
                anyTimeTagFound = true
                val ts = (parseTimestampMs(
                    minStr = lineMatcher.group(1),
                    secStr = lineMatcher.group(2),
                    fracStr = lineMatcher.group(3)
                ) + offsetMs).coerceAtLeast(0L)
                if (firstStartMs < 0L) {
                    firstStartMs = ts
                } else {
                    val extras = extraStartTimes ?: ArrayList<Long>(4).also { extraStartTimes = it }
                    if (!hasMultiTimestamps) {
                        extras.clear()
                        extras.add(firstStartMs)
                        hasMultiTimestamps = true
                    }
                    extras.add(ts)
                }
                lastTagEnd = lineMatcher.end()
            }

            if (firstStartMs >= 0L) {
                val rawAfterTags = trimmed.substring(lastTagEnd).trim()
                val contentAfterLineTags = if (rawAfterTags.isNotEmpty() &&
                    (rawAfterTags[0] == '[' || rawAfterTags[0] == 'v' || rawAfterTags[0] == 'V')
                ) {
                    rawAfterTags.replace(VOCAL_PREFIX_REGEX, "").trim()
                } else {
                    rawAfterTags
                }
                val hasAngleBracket = contentAfterLineTags.indexOf('<') >= 0

                if (!hasMultiTimestamps) {
                    val words = if (hasAngleBracket) parseSyllableWords(contentAfterLineTags, firstStartMs, offsetMs) else emptyList()
                    val cleanText = if (words.isNotEmpty()) {
                        words.joinToString(" ") { it.word }.trim()
                    } else if (hasAngleBracket) {
                        wordStripMatcher.reset(contentAfterLineTags).replaceAll("").trim()
                    } else {
                        contentAfterLineTags
                    }
                    rawEntries.add(TempLyricEntry(startMs = firstStartMs, rawText = cleanText, words = words))
                } else {
                    val timestamps = extraStartTimes!!
                    for (tIdx in timestamps.indices) {
                        val startMs = timestamps[tIdx]
                        val words = if (hasAngleBracket) parseSyllableWords(contentAfterLineTags, startMs, offsetMs) else emptyList()
                        val cleanText = if (words.isNotEmpty()) {
                            words.joinToString(" ") { it.word }.trim()
                        } else if (hasAngleBracket) {
                            wordStripMatcher.reset(contentAfterLineTags).replaceAll("").trim()
                        } else {
                            contentAfterLineTags
                        }
                        rawEntries.add(TempLyricEntry(startMs = startMs, rawText = cleanText, words = words))
                    }
                }
            } else {
                val stripped = if (trimmed.indexOf('<') >= 0) {
                    wordStripMatcher.reset(trimmed).replaceAll("")
                } else {
                    trimmed
                }
                val cleanPlain = stripped.replace(VOCAL_PREFIX_REGEX, "").trim()
                if (cleanPlain.isNotBlank()) {
                    rawEntries.add(
                        TempLyricEntry(
                            startMs = -1L,
                            rawText = cleanPlain,
                            words = emptyList()
                        )
                    )
                }
            }
        }
        return ParsedRawResult(rawEntries, anyTimeTagFound)
    }

    /**
     * Parses inline syllable/word timestamps such as:
     * `<00:12.10> Hello <00:12.50> world <00:13.00>`
     */
    private fun parseSyllableWords(
        content: String,
        lineStartMs: Long,
        offsetMs: Long
    ): List<SyncedWordToken> {
        val matcher = WORD_TIME_TAG_PATTERN.matcher(content)
        val tagPositions = mutableListOf<WordTagMatch>()
        while (matcher.find()) {
            val ts = (parseTimestampMs(matcher.group(1), matcher.group(2), matcher.group(3)) + offsetMs)
                .coerceAtLeast(0L)
            tagPositions.add(
                WordTagMatch(
                    timestampMs = ts,
                    tagStartIndex = matcher.start(),
                    tagEndIndex = matcher.end()
                )
            )
        }

        val firstTag = tagPositions.firstOrNull() ?: return emptyList()

        val tokens = mutableListOf<SyncedWordToken>()

        if (firstTag.tagStartIndex > 0) {
            val leadingText = content.substring(0, firstTag.tagStartIndex).trim()
            if (leadingText.isNotBlank()) {
                val firstTagTime = firstTag.timestampMs
                tokens.add(
                    SyncedWordToken(
                        word = leadingText,
                        startMs = lineStartMs,
                        endMs = firstTagTime.coerceAtLeast(lineStartMs + 100L)
                    )
                )
            }
        }

        for (i in tagPositions.indices) {
            val currentTag = tagPositions[i]
            val textStart = currentTag.tagEndIndex
            val textEnd = if (i + 1 < tagPositions.size) tagPositions[i + 1].tagStartIndex else content.length
            if (textEnd <= textStart) continue

            val segmentText = content.substring(textStart, textEnd).trim()
            if (segmentText.isBlank()) continue

            val nextTimestamp = if (i + 1 < tagPositions.size) {
                tagPositions[i + 1].timestampMs
            } else {
                -1L
            }

            tokens.add(
                SyncedWordToken(
                    word = segmentText,
                    startMs = currentTag.timestampMs,
                    endMs = if (nextTimestamp > currentTag.timestampMs) nextTimestamp else -1L
                )
            )
        }

        return tokens
    }

    /**
     * When a line only has a line-level `[mm:ss.xx]` tag without explicit `<mm:ss.xx>` tags,
     * proportionally distributes word timings across the line duration.
     */
    private fun synthesizeWordTimings(
        rawText: String,
        lineStartMs: Long,
        lineEndMs: Long
    ): List<SyncedWordToken> {
        val len = rawText.length
        if (len == 0) return emptyList()
        var wordCount = 0
        var totalChars = 0
        var i = 0
        while (i < len) {
            while (i < len && rawText[i].isWhitespace()) i++
            val start = i
            while (i < len && !rawText[i].isWhitespace()) i++
            val wLen = i - start
            if (wLen > 0) {
                wordCount++
                totalChars += wLen
            }
        }
        if (wordCount == 0) return emptyList()

        val totalDuration = (lineEndMs - lineStartMs).coerceAtLeast(400L)
        val totalWeight = totalChars.coerceAtLeast(1).toFloat()
        val tokens = ArrayList<SyncedWordToken>(wordCount)
        var cursorMs = lineStartMs
        var emitted = 0
        i = 0
        while (i < len) {
            while (i < len && rawText[i].isWhitespace()) i++
            val start = i
            while (i < len && !rawText[i].isWhitespace()) i++
            val wLen = i - start
            if (wLen > 0) {
                val word = rawText.substring(start, i)
                val weight = wLen / totalWeight
                val wordDur = (totalDuration * weight).toLong().coerceAtLeast(80L)
                val end = if (emitted == wordCount - 1) lineEndMs else (cursorMs + wordDur).coerceAtMost(lineEndMs)
                val finalEnd = end.coerceAtLeast(cursorMs + 50L)
                tokens.add(SyncedWordToken(word = word, startMs = cursorMs, endMs = finalEnd))
                cursorMs = finalEnd
                emitted++
            }
        }
        return tokens
    }

    /**
     * Zero-allocation O(log N) binary search returning the active synced line index for [positionMs],
     * or -1 if [lines] is empty or unsynced.
     */
    fun findActiveLineIndex(
        lines: List<SyncedLyricLine>,
        positionMs: Long
    ): Int {
        if (lines.isEmpty() || lines[0].startMs < 0L) {
            return -1
        }
        var low = 0
        var high = lines.size - 1
        var currentLineIdx = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midStart = lines[mid].startMs
            if (midStart in 0L..positionMs) {
                currentLineIdx = mid
                low = mid + 1
            } else if (midStart > positionMs) {
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        return currentLineIdx
    }

    fun evaluatePlaybackSnapshot(
        lines: List<SyncedLyricLine>,
        positionMs: Long
    ): SyncedLyricsPlaybackSnapshot {
        val currentLineIdx = findActiveLineIndex(lines, positionMs)
        if (currentLineIdx < 0) {
            return SyncedLyricsPlaybackSnapshot()
        }

        val line = lines.getOrNull(currentLineIdx) ?: return SyncedLyricsPlaybackSnapshot()
        val lineDur = (line.endMs - line.startMs).coerceAtLeast(1L).toFloat()
        val lineRatio = ((positionMs - line.startMs).toFloat() / lineDur).coerceIn(0.0f, 1.0f)

        val words = line.words
        if (words.isEmpty()) {
            return SyncedLyricsPlaybackSnapshot(
                currentLineIndex = currentLineIdx,
                activeWordIndex = -1,
                activeWordProgressRatio = lineRatio,
                activeLineProgressRatio = lineRatio
            )
        }

        // O(log W) binary search for active word token where startMs <= positionMs
        var wLow = 0
        var wHigh = words.size - 1
        var wordIdx = 0
        while (wLow <= wHigh) {
            val wMid = (wLow + wHigh) ushr 1
            if (words[wMid].startMs <= positionMs) {
                wordIdx = wMid
                wLow = wMid + 1
            } else {
                wHigh = wMid - 1
            }
        }

        val activeWord = words[wordIdx]
        val wordDur = (activeWord.endMs - activeWord.startMs).coerceAtLeast(1L).toFloat()
        val wordRatio = ((positionMs - activeWord.startMs).toFloat() / wordDur).coerceIn(0.0f, 1.0f)

        return SyncedLyricsPlaybackSnapshot(
            currentLineIndex = currentLineIdx,
            activeWordIndex = wordIdx,
            activeWordProgressRatio = wordRatio,
            activeLineProgressRatio = lineRatio
        )
    }

    fun onLineTapToSeek(
        lines: List<SyncedLyricLine>,
        lineIndex: Int,
        onSeekTimestampMs: (Long) -> Unit
    ) {
        val line = lines.getOrNull(lineIndex) ?: return
        if (line.startMs >= 0L) {
            onSeekTimestampMs(line.startMs)
        }
    }

    fun onWordTapToSeek(
        line: SyncedLyricLine,
        wordIndex: Int,
        onSeekTimestampMs: (Long) -> Unit
    ) {
        val word = line.words.getOrNull(wordIndex)
        val targetMs = word?.startMs ?: line.startMs
        if (targetMs >= 0L) {
            onSeekTimestampMs(targetMs)
        }
    }

    /**
     * Multi-script Romanization engine supporting:
     * - Hindi / Devanagari (0x0900..0x097F) with schwa rules & nukta consonants
     * - Japanese Hiragana/Katakana with digraphs (きゃ/シャ/ふぁ), sokuon gemination (っ/ッ),
     *   chōonpu elongation (ー), and `ん`/`ン` labial assimilation lookahead
     * - Korean Hangul (0xAC00..0xD7A3) with jongseong-to-choseong liaison across syllables
     * - Chinese Hanzi / Japanese Kanji (0x4E00..0x9FFF) via ICU Any-Latin on Q+ with Pinyin fallback
     */
    fun romanize(text: String): String {
        if (text.isBlank()) return ""

        var hasNonLatinScript = false
        var hasCjkIdeograph = false
        for (ch in text) {
            val code = ch.code
            if (code in 0x3040..0x30FF || code in 0xAC00..0xD7A3 || code in 0x0900..0x097F) {
                hasNonLatinScript = true
            } else if (code in 0x4E00..0x9FFF) {
                hasNonLatinScript = true
                hasCjkIdeograph = true
            }
        }
        if (!hasNonLatinScript) return ""

        // Pure or mixed Hanzi/Kanji on API 29+ benefits from full ICU dictionary transliteration
        if (hasCjkIdeograph && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val transliterator = icuLatinTransliterator as? android.icu.text.Transliterator
                if (transliterator != null) {
                    val result = transliterator.transliterate(text).trim()
                    if (result.isNotBlank() && result != text) {
                        return result
                    }
                }
            } catch (t: Throwable) {
                // Fall back cleanly to deterministic transliteration
                android.util.Log.w("SyncedLyricsParser", "ICU CJK transliteration fallback: ${t.message}")
            }
        }

        val sb = StringBuilder(text.length * 2)
        var i = 0
        var lastJapaneseVowel: Char? = null

        while (i < text.length) {
            val ch = text[i]
            val code = ch.code
            val next = text.getOrNull(i + 1)

            when {
                // Devanagari / Hindi
                code in 0x0900..0x097F -> {
                    lastJapaneseVowel = null
                    val (consumed, out) = romanizeDevanagariToken(text, i)
                    sb.append(out)
                    i += consumed
                    continue
                }

                // Sokuon (っ / ッ) doubles the initial consonant of the following kana
                ch == 'っ' || ch == 'ッ' -> {
                    val nextMapped = next?.let { mapSingleOrDigraphKana(text, i + 1).first }
                    if (!nextMapped.isNullOrEmpty()) {
                        val c = nextMapped[0]
                        if (nextMapped.startsWith("ch")) {
                            sb.append('t')
                        } else if (c.isLetter() && c != 'a' && c != 'e' && c != 'i' && c != 'o' && c != 'u' && c != 'n') {
                            sb.append(c)
                        }
                    }
                    lastJapaneseVowel = null
                }

                // Chōonpu elongation mark (ー)
                ch == 'ー' -> {
                    lastJapaneseVowel?.let { sb.append(it) }
                }

                // Japanese syllabic 'ん' / 'ン' lookahead
                ch == 'ん' || ch == 'ン' -> {
                    val nextKana = next?.let { mapSingleOrDigraphKana(text, i + 1).first }.orEmpty()
                    when (nextKana.firstOrNull()) {
                        'b', 'p', 'm' -> sb.append('m')
                        'a', 'e', 'i', 'o', 'u', 'y' -> sb.append("n'")
                        else -> sb.append('n')
                    }
                    lastJapaneseVowel = null
                }

                // Hiragana / Katakana (check digraph first)
                code in 0x3041..0x3096 || code in 0x30A1..0x30FA -> {
                    val (mapped, consumed) = mapSingleOrDigraphKana(text, i)
                    sb.append(mapped)
                    lastJapaneseVowel = when (val lastChar = mapped.lastOrNull()) {
                        'a', 'e', 'i', 'o', 'u' -> lastChar
                        else -> null
                    }
                    i += consumed
                    continue
                }

                // Korean Hangul Syllables with liaison across consecutive Hangul characters
                code in 0xAC00..0xD7A3 -> {
                    lastJapaneseVowel = null
                    val runEnd = findHangulRunEnd(text, i)
                    sb.append(romanizeHangulRun(text, i, runEnd))
                    i = runEnd
                    continue
                }

                // CJK Ideographs Pinyin lookup fallback
                code in 0x4E00..0x9FFF -> {
                    lastJapaneseVowel = null
                    val pinyin = PINYIN_COMMON_MAP[ch]
                    if (pinyin != null) {
                        if (sb.isNotEmpty() && sb.last() != ' ' && sb.last().isLetterOrDigit()) sb.append(' ')
                        sb.append(pinyin)
                        if (next != null && next != ' ') sb.append(' ')
                    } else {
                        sb.append(ch)
                    }
                }

                else -> {
                    lastJapaneseVowel = null
                    sb.append(ch)
                }
            }
            i++
        }

        return collapseWhitespaceFast(sb)
    }

    private fun collapseWhitespaceFast(src: CharSequence): String {
        val len = src.length
        if (len == 0) return ""
        val out = StringBuilder(len)
        var pendingSpace = false
        for (idx in 0 until len) {
            val c = src[idx]
            if (c.isWhitespace()) {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(c)
            }
        }
        return out.toString()
    }

    private fun mapSingleOrDigraphKana(text: String, index: Int): Pair<String, Int> {
        if (index + 1 < text.length) {
            val pair = text.substring(index, index + 2)
            KANA_DIGRAPHS[pair]?.let { return it to 2 }
        }
        val ch = text[index]
        val mapped = HIRAGANA_MAP[ch] ?: KATAKANA_MAP[ch] ?: ch.toString()
        return mapped to 1
    }

    private fun findHangulRunEnd(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length && text[idx].code in 0xAC00..0xD7A3) {
            idx++
        }
        return idx
    }

    private fun romanizeHangulRun(text: String, start: Int, end: Int): String {
        val sb = StringBuilder()
        var carryOnset: String? = null
        for (i in start until end) {
            val code = text[i].code - 0xAC00
            val initialIdx = code / (21 * 28)
            val medialIdx = (code % (21 * 28)) / 28
            val finalIdx = code % 28

            val initial = carryOnset ?: HANGUL_INITIALS.getOrElse(initialIdx) { "" }
            carryOnset = null
            val medial = HANGUL_MEDIALS.getOrElse(medialIdx) { "" }

            val nextCode = if (i + 1 < end) text[i + 1].code - 0xAC00 else -1
            val nextInitialIdx = if (nextCode >= 0) nextCode / (21 * 28) else -1

            // Liaison: when a syllable ends in a releasable consonant and the next begins with silent ㅇ (11)
            val liaisonConsonant = if (nextInitialIdx == 11) HANGUL_LIAISON_ONSET[finalIdx] else null
            val finalStr = if (liaisonConsonant != null) {
                carryOnset = liaisonConsonant
                ""
            } else {
                HANGUL_FINALS.getOrElse(finalIdx) { "" }
            }
            sb.append(initial).append(medial).append(finalStr)
        }
        return sb.toString()
    }

    private fun romanizeDevanagariToken(text: String, index: Int): Pair<Int, String> {
        val ch = text[index]
        val next = text.getOrNull(index + 1)

        // Independent vowels, digits, and signs
        DEVANAGARI_INDEPENDENT_VOWELS[ch]?.let { return 1 to it }
        DEVANAGARI_SIGNS[ch]?.let { return 1 to it }
        if (ch == '।') return 1 to "."
        if (ch == '॥') return 1 to "."
        if (ch in '०'..'९') return 1 to (ch - '०').toString()

        // Consonant base (may have nukta U+093C immediately after)
        var consumed = 1
        var baseConsonant = DEVANAGARI_CONSONANTS[ch] ?: return 1 to ch.toString()
        var cursor = index + 1
        if (text.getOrNull(cursor) == '\u093C') {
            baseConsonant = DEVANAGARI_NUKTA_CONSONANTS[ch] ?: baseConsonant
            consumed++
            cursor++
        }

        val afterConsonant = text.getOrNull(cursor)
        return when {
            // Virama / Halant suppresses inherent 'a'
            afterConsonant == '\u094D' -> {
                (consumed + 1) to baseConsonant
            }
            // Dependent vowel matra replaces inherent 'a'
            afterConsonant != null && DEVANAGARI_MATRAS.containsKey(afterConsonant) -> {
                val matra = DEVANAGARI_MATRAS.getValue(afterConsonant)
                (consumed + 1) to (baseConsonant + matra)
            }
            else -> {
                // Suppress trailing inherent schwa at word end when preceded by a Devanagari letter
                val isWordEnd = afterConsonant == null ||
                    afterConsonant.isWhitespace() ||
                    afterConsonant.code !in 0x0900..0x097F
                val hasPrecedingDevanagari = index > 0 && text[index - 1].code in 0x0900..0x097F
                val appendSchwa = !(isWordEnd && hasPrecedingDevanagari)
                consumed to if (appendSchwa) "${baseConsonant}a" else baseConsonant
            }
        }
    }

    private fun parseTimestampMs(minStr: String?, secStr: String?, fracStr: String?): Long {
        val min = minStr?.toLongOrNull() ?: 0L
        val sec = secStr?.toLongOrNull() ?: 0L
        val frac = fracStr.orEmpty()
        val millis = when (frac.length) {
            0 -> 0L
            1 -> (frac.toLongOrNull() ?: 0L) * 100L
            2 -> (frac.toLongOrNull() ?: 0L) * 10L
            else -> frac.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1_000L + millis
    }

    private data class ParsedRawResult(
        val entries: List<TempLyricEntry>,
        val anyTimeTagFound: Boolean
    )

    private data class TempLyricEntry(
        val startMs: Long,
        val rawText: String,
        val words: List<SyncedWordToken>
    )

    private data class MergedLyricEntry(
        val startMs: Long,
        val rawText: String,
        val translationText: String,
        val words: List<SyncedWordToken>,
        val hasExplicitWords: Boolean
    )

    private data class WordTagMatch(
        val timestampMs: Long,
        val tagStartIndex: Int,
        val tagEndIndex: Int
    )

    private val HANGUL_INITIALS = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h"
    )
    private val HANGUL_MEDIALS = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"
    )
    private val HANGUL_FINALS = arrayOf(
        "", "k", "k", "ks", "n", "nj", "nh", "t", "l", "lg", "lm", "lb", "ls", "lt", "lp", "lh", "m", "p", "ps", "s", "ss", "ng", "j", "ch", "k", "t", "p", "h"
    )
    private val HANGUL_LIAISON_ONSET: Map<Int, String> = mapOf(
        1 to "g", 4 to "n", 7 to "d", 8 to "r", 16 to "m", 17 to "b",
        19 to "s", 20 to "ss", 22 to "j", 23 to "ch", 24 to "k", 25 to "t", 26 to "p"
    )

    private val DEVANAGARI_INDEPENDENT_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
        'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e"
    )
    private val DEVANAGARI_MATRAS = mapOf(
        '\u093E' to "aa", '\u093F' to "i", '\u0940' to "ee", '\u0941' to "u", '\u0942' to "oo",
        '\u0943' to "ri", '\u0947' to "e", '\u0948' to "ai", '\u094B' to "o", '\u094C' to "au",
        '\u0949' to "o", '\u0945' to "e"
    )
    private val DEVANAGARI_SIGNS = mapOf(
        '\u0902' to "n", '\u0901' to "n", '\u0903' to "h", 'ॐ' to "om"
    )
    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh",
        'ष' to "sh", 'स' to "s", 'ह' to "h", 'ळ' to "l"
    )
    private val DEVANAGARI_NUKTA_CONSONANTS = mapOf(
        'क' to "q", 'ख' to "kh", 'ग' to "gh", 'ज' to "z", 'ड' to "r", 'ढ' to "rh", 'फ' to "f", 'य' to "y"
    )

    private val KANA_DIGRAPHS = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "しぇ" to "she",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo", "じぇ" to "je",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ちぇ" to "che",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho", "シェ" to "she",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo", "ジェ" to "je",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho", "チェ" to "che",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo",
        "ティ" to "ti", "ディ" to "di", "ウィ" to "wi", "ウェ" to "we", "ウォ" to "wo",
        "ヴァ" to "va", "ヴィ" to "vi", "ヴ" to "vu", "ヴェ" to "ve", "ヴォ" to "vo"
    )

    private val HIRAGANA_MAP = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'を' to "wo", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po"
    )

    private val KATAKANA_MAP = mapOf(
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'ァ' to "a", 'ィ' to "i", 'ゥ' to "u", 'ェ' to "e", 'ォ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヲ' to "wo", 'ン' to "n",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po"
    )

    private val PINYIN_COMMON_MAP = mapOf(
        '我' to "wo", '你' to "ni", '他' to "ta", '她' to "ta", '的' to "de",
        '是' to "shi", '不' to "bu", '在' to "zai", '有' to "you", '爱' to "ai",
        '心' to "xin", '人' to "ren", '天' to "tian", '夜' to "ye", '梦' to "meng",
        '风' to "feng", '雨' to "yu", '花' to "hua", '月' to "yue", '光' to "guang",
        '歌' to "ge", '声' to "sheng", '星' to "xing", '海' to "hai", '山' to "shan",
        '水' to "shui", '云' to "yun", '笑' to "xiao", '泪' to "lei", '想' to "xiang"
    )
}
