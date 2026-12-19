package com.anuj.obsidian.data.repository

import java.util.Locale

/**
 * Turns a short natural-language description into [SmartPlaylistRule]s.
 *
 * Only a small, predictable vocabulary is understood - explicit `field:value` pairs, audio
 * format words, BPM phrases, a release year, favorite and hi-res hints, and quoted titles.
 * Unknown words are ignored instead of guessed, so a query never silently filters on the
 * wrong field. A bare "120 bpm" becomes a +/-5 BPM range.
 */
object SmartPlaylistQueryParser {

    private val formatMatchers = listOf("flac", "alac", "mp3", "wav", "opus", "aac", "m4a", "ogg", "dsd")
        .map { it to Regex("""\b$it\b""") }
    private val bpmOver = Regex("""(?:over|above|more than|faster than|>)\s*(\d{2,3}(?:\.\d+)?)\s*bpm""")
    private val bpmUnder = Regex("""(?:under|below|less than|slower than|<)\s*(\d{2,3}(?:\.\d+)?)\s*bpm""")
    private val bpmAny = Regex("""(\d{2,3}(?:\.\d+)?)\s*bpm""")
    private val yearWord = Regex("""(?:from|in|year)\s*((?:19|20)\d{2})""")
    private val quotedTitle = Regex("\"([^\"]+)\"")
    private val fieldValue = Regex(
        """\b(title|artist|album|genre|key|format)\s*:\s*([^,;]+?)(?=\s+(?:from|in|year|over|under|between|favorite|favourite|loved|hi[\s-]?res)\b|,|;|$)""",
        RegexOption.IGNORE_CASE
    )
    private val favoriteWord = Regex("""\b(?:favorite|favourite|loved)\b""")
    private val hiResWord = Regex("""\bhi[\s-]?res\b""")

    fun parse(query: String, limit: Int = 8): List<SmartPlaylistRule> {
        val raw = query.trim()
        if (raw.isBlank() || limit <= 0) return emptyList()
        var working = raw.lowercase(Locale.ROOT)
        val rules = LinkedHashSet<SmartPlaylistRule>()

        for (match in fieldValue.findAll(raw)) {
            val value = match.groupValues[2].trim()
            if (value.isNotEmpty()) {
                when (match.groupValues[1].lowercase(Locale.ROOT)) {
                    "title" -> rules.add(SmartPlaylistRule(RuleField.TITLE, RuleOp.CONTAINS, value))
                    "artist" -> rules.add(SmartPlaylistRule(RuleField.ARTIST, RuleOp.CONTAINS, value))
                    "album" -> rules.add(SmartPlaylistRule(RuleField.ALBUM, RuleOp.CONTAINS, value))
                    "genre" -> rules.add(SmartPlaylistRule(RuleField.GENRE, RuleOp.CONTAINS, value))
                    "key" -> rules.add(SmartPlaylistRule(RuleField.MUSICAL_KEY, RuleOp.CONTAINS, value))
                    "format" -> rules.add(SmartPlaylistRule(RuleField.FORMAT, RuleOp.CONTAINS, value.uppercase(Locale.ROOT)))
                }
            }
            working = working.replace(match.value.lowercase(Locale.ROOT), " ")
        }

        bpmOver.find(working)?.let { match ->
            rules.add(SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, match.groupValues[1]))
            working = working.removeRange(match.range)
        }
        bpmUnder.find(working)?.let { match ->
            rules.add(SmartPlaylistRule(RuleField.BPM, RuleOp.LESS_THAN, match.groupValues[1]))
            working = working.removeRange(match.range)
        }
        bpmAny.find(working)?.let { match ->
            val center = match.groupValues[1].toFloatOrNull()
            if (center != null) {
                rules.add(SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, (center - 5f).toString()))
                rules.add(SmartPlaylistRule(RuleField.BPM, RuleOp.LESS_THAN, (center + 5f).toString()))
            }
        }

        yearWord.find(working)?.let { match ->
            rules.add(SmartPlaylistRule(RuleField.YEAR, RuleOp.EQUALS, match.groupValues[1]))
        }

        for ((format, matcher) in formatMatchers) {
            if (matcher.containsMatchIn(working)) {
                rules.add(SmartPlaylistRule(RuleField.FORMAT, RuleOp.CONTAINS, format.uppercase(Locale.ROOT)))
            }
        }

        if (favoriteWord.containsMatchIn(working)) {
            rules.add(SmartPlaylistRule(RuleField.FAVORITE, RuleOp.IS_TRUE))
        }
        if (hiResWord.containsMatchIn(working)) {
            rules.add(SmartPlaylistRule(RuleField.SAMPLE_RATE, RuleOp.GREATER_THAN, "47.9"))
        }

        quotedTitle.find(raw)?.let { match ->
            val title = match.groupValues[1].trim()
            if (title.isNotEmpty()) {
                rules.add(SmartPlaylistRule(RuleField.TITLE, RuleOp.CONTAINS, title))
            }
        }

        return rules.take(limit)
    }
}
