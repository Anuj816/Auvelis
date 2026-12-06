package com.anuj.obsidian.data.repository

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import org.json.JSONArray
import org.json.JSONObject

enum class RuleField(val label: String) {
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    GENRE("Genre"),
    FORMAT("Audio Format"),
    YEAR("Release Year"),
    FAVORITE("Favorite"),
    BPM("BPM Tempo"),
    MUSICAL_KEY("Musical Key"),
    LUFS("Loudness (LUFS)"),
    SAMPLE_RATE("Sample Rate (kHz)")
}

enum class RuleOp(val label: String) {
    CONTAINS("contains"),
    NOT_CONTAINS("does not contain"),
    EQUALS("equals"),
    GREATER_THAN("greater than"),
    LESS_THAN("less than"),
    IS_TRUE("is enabled"),
    IS_FALSE("is disabled")
}

data class SmartPlaylistRule(
    val field: RuleField,
    val op: RuleOp,
    val value: String = ""
)

/**
 * Evaluates declarative smart playlist filter rules dynamically against any library snapshot.
 */
object SmartPlaylistEngine {

    private val YEAR_REGEX = Regex("\\d{4}")
    private val RATE_NUMBER_REGEX = Regex("[0-9]+(\\.[0-9]+)?")

    private val SORT_TITLE_ASC = Comparator<DownloadedTrack> { a, b ->
        a.title.compareTo(b.title, ignoreCase = true)
    }
    private val SORT_ARTIST_ASC = Comparator<DownloadedTrack> { a, b ->
        a.artist.compareTo(b.artist, ignoreCase = true)
    }
    private val SORT_BPM_ASC = Comparator<DownloadedTrack> { a, b ->
        (a.bpm ?: Float.MAX_VALUE).compareTo(b.bpm ?: Float.MAX_VALUE)
    }
    private val SORT_BPM_DESC = Comparator<DownloadedTrack> { a, b ->
        (b.bpm ?: 0f).compareTo(a.bpm ?: 0f)
    }
    private val SORT_DATE_DESC = Comparator<DownloadedTrack> { a, b ->
        b.dateAddedTimestamp.compareTo(a.dateAddedTimestamp)
    }

    fun parseRules(rulesJson: String): List<SmartPlaylistRule> {
        if (rulesJson.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rulesJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val field = RuleField.entries.firstOrNull { it.name == obj.optString("field") } ?: continue
                    val op = RuleOp.entries.firstOrNull { it.name == obj.optString("op") } ?: RuleOp.CONTAINS
                    add(SmartPlaylistRule(field = field, op = op, value = obj.optString("value", "")))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun serializeRules(rules: List<SmartPlaylistRule>): String {
        val arr = JSONArray()
        for (rule in rules) {
            arr.put(
                JSONObject().apply {
                    put("field", rule.field.name)
                    put("op", rule.op.name)
                    put("value", rule.value)
                }
            )
        }
        return arr.toString()
    }

    fun evaluate(entity: SmartPlaylistEntity, tracks: List<DownloadedTrack>): List<DownloadedTrack> {
        val rules = parseRules(entity.rulesJson)
        val filtered = if (rules.isEmpty()) {
            tracks
        } else {
            tracks.filter { track ->
                if (entity.matchAll) {
                    rules.all { matchesRule(track, it) }
                } else {
                    rules.any { matchesRule(track, it) }
                }
            }
        }

        val limit = entity.maxTracks.coerceIn(1, 5000)
        val sorted = when (entity.sortBy) {
            "TITLE" -> filtered.sortedWith(SORT_TITLE_ASC)
            "ARTIST" -> filtered.sortedWith(SORT_ARTIST_ASC)
            "BPM_ASC" -> filtered.sortedWith(SORT_BPM_ASC)
            "BPM_DESC" -> filtered.sortedWith(SORT_BPM_DESC)
            "HIGHEST_RESOLUTION" -> if (filtered.size <= 1) {
                filtered
            } else {
                val rates = FloatArray(filtered.size) { idx -> parseNumericRateKHz(filtered[idx].sampleRate) }
                val indices = Array(filtered.size) { it }
                indices.sortWith { a, b -> rates[b].compareTo(rates[a]) }
                val takeCount = minOf(limit, indices.size)
                return List(takeCount) { pos -> filtered[indices[pos]] }
            }
            else -> filtered.sortedWith(SORT_DATE_DESC)
        }

        return if (sorted.size > limit) sorted.take(limit) else sorted
    }

    fun matchesRule(track: DownloadedTrack, rule: SmartPlaylistRule): Boolean {
        val target = rule.value.trim()
        return when (rule.field) {
            RuleField.TITLE -> matchString(track.title, rule.op, target)
            RuleField.ARTIST -> matchString(track.artist, rule.op, target)
            RuleField.ALBUM -> matchString(track.album, rule.op, target)
            RuleField.GENRE -> matchString(track.genre, rule.op, target)
            RuleField.FORMAT -> matchString(track.format, rule.op, target)
            RuleField.MUSICAL_KEY -> matchString(track.musicalKey, rule.op, target)
            RuleField.FAVORITE -> when (rule.op) {
                RuleOp.IS_TRUE -> track.isFavorite
                RuleOp.IS_FALSE -> !track.isFavorite
                RuleOp.EQUALS -> track.isFavorite.toString().equals(target, ignoreCase = true)
                else -> track.isFavorite
            }
            RuleField.YEAR -> {
                val yr = YEAR_REGEX.find(track.releaseDate)?.value?.toFloatOrNull() ?: return false
                matchNumber(yr, rule.op, target.toFloatOrNull() ?: return false)
            }
            RuleField.BPM -> {
                val bpm = track.bpm ?: return false
                matchNumber(bpm, rule.op, target.toFloatOrNull() ?: return false)
            }
            RuleField.LUFS -> {
                val lufs = track.loudnessLufs ?: return false
                matchNumber(lufs, rule.op, target.toFloatOrNull() ?: return false)
            }
            RuleField.SAMPLE_RATE -> {
                val khz = parseNumericRateKHz(track.sampleRate)
                matchNumber(khz, rule.op, target.toFloatOrNull() ?: return false)
            }
        }
    }

    private fun matchString(actual: String, op: RuleOp, target: String): Boolean {
        return when (op) {
            RuleOp.CONTAINS -> actual.contains(target, ignoreCase = true)
            RuleOp.NOT_CONTAINS -> !actual.contains(target, ignoreCase = true)
            RuleOp.EQUALS -> actual.equals(target, ignoreCase = true)
            RuleOp.IS_TRUE -> actual.isNotBlank()
            RuleOp.IS_FALSE -> actual.isBlank()
            else -> actual.contains(target, ignoreCase = true)
        }
    }

    private fun matchNumber(actual: Float, op: RuleOp, target: Float): Boolean {
        return when (op) {
            RuleOp.GREATER_THAN -> actual > target
            RuleOp.LESS_THAN -> actual < target
            RuleOp.EQUALS -> kotlin.math.abs(actual - target) < 0.05f
            else -> actual >= target
        }
    }

    private fun parseNumericRateKHz(rate: String): Float {
        val num = RATE_NUMBER_REGEX.find(rate)?.value?.toFloatOrNull() ?: 44.1f
        return if (num > 1000f) num / 1000f else num
    }

    fun starterPresets(): List<SmartPlaylistEntity> = listOf(
        SmartPlaylistEntity(
            name = "Hi-Res Studio Masters",
            description = "24-bit+ or 48kHz+ studio lossless recordings",
            matchAll = true,
            rulesJson = serializeRules(
                listOf(SmartPlaylistRule(RuleField.SAMPLE_RATE, RuleOp.GREATER_THAN, "47.9"))
            ),
            sortBy = "HIGHEST_RESOLUTION"
        ),
        SmartPlaylistEntity(
            name = "High-Energy 125+ BPM",
            description = "Upbeat & workout tracks detected by BPM analyzer",
            matchAll = true,
            rulesJson = serializeRules(
                listOf(SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, "124.9"))
            ),
            sortBy = "BPM_DESC"
        ),
        SmartPlaylistEntity(
            name = "Favorite Gems",
            description = "All starred tracks across your library",
            matchAll = true,
            rulesJson = serializeRules(
                listOf(SmartPlaylistRule(RuleField.FAVORITE, RuleOp.IS_TRUE, ""))
            ),
            sortBy = "RECENT"
        )
    )
}
