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

    private class CompiledRule(
        val field: RuleField,
        val op: RuleOp,
        val target: String,
        val numericTarget: Float,
        val hasNumericTarget: Boolean
    )

    fun evaluate(entity: SmartPlaylistEntity, tracks: List<DownloadedTrack>): List<DownloadedTrack> {
        val rules = parseRules(entity.rulesJson)
        val filtered = if (rules.isEmpty()) {
            tracks
        } else {
            val compiled = Array(rules.size) { idx ->
                val r = rules[idx]
                val trimmed = r.value.trim()
                val num = if (r.field == RuleField.YEAR || r.field == RuleField.BPM || r.field == RuleField.LUFS || r.field == RuleField.SAMPLE_RATE) {
                    trimmed.toFloatOrNull()
                } else {
                    null
                }
                CompiledRule(
                    field = r.field,
                    op = r.op,
                    target = trimmed,
                    numericTarget = num ?: 0f,
                    hasNumericTarget = num != null
                )
            }
            val matchAll = entity.matchAll
            val out = ArrayList<DownloadedTrack>()
            for (track in tracks) {
                var matched = matchAll
                for (cRule in compiled) {
                    val m = matchesCompiledRule(track, cRule)
                    if (matchAll) {
                        if (!m) {
                            matched = false
                            break
                        }
                    } else if (m) {
                        matched = true
                        break
                    }
                }
                if (matched) out.add(track)
            }
            out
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
        val numericTarget = if (rule.field == RuleField.YEAR || rule.field == RuleField.BPM || rule.field == RuleField.LUFS || rule.field == RuleField.SAMPLE_RATE) {
            target.toFloatOrNull()
        } else {
            null
        }
        return matchesRuleParts(
            track = track,
            field = rule.field,
            op = rule.op,
            target = target,
            numericTarget = numericTarget ?: 0f,
            hasNumericTarget = numericTarget != null
        )
    }

    private fun matchesCompiledRule(track: DownloadedTrack, rule: CompiledRule): Boolean {
        return matchesRuleParts(
            track = track,
            field = rule.field,
            op = rule.op,
            target = rule.target,
            numericTarget = rule.numericTarget,
            hasNumericTarget = rule.hasNumericTarget
        )
    }

    private fun matchesRuleParts(
        track: DownloadedTrack,
        field: RuleField,
        op: RuleOp,
        target: String,
        numericTarget: Float,
        hasNumericTarget: Boolean
    ): Boolean {
        return when (field) {
            RuleField.TITLE -> matchString(track.title, op, target)
            RuleField.ARTIST -> matchString(track.artist, op, target)
            RuleField.ALBUM -> matchString(track.album, op, target)
            RuleField.GENRE -> matchString(track.genre, op, target)
            RuleField.FORMAT -> matchString(track.format, op, target)
            RuleField.MUSICAL_KEY -> matchString(track.musicalKey, op, target)
            RuleField.FAVORITE -> when (op) {
                RuleOp.IS_TRUE -> track.isFavorite
                RuleOp.IS_FALSE -> !track.isFavorite
                RuleOp.EQUALS -> track.isFavorite.toString().equals(target, ignoreCase = true)
                else -> track.isFavorite
            }
            RuleField.YEAR -> {
                if (!hasNumericTarget) return false
                val yr = extractFourDigitYearFloat(track.releaseDate)
                if (yr < 0f) return false
                matchNumber(yr, op, numericTarget)
            }
            RuleField.BPM -> {
                if (!hasNumericTarget) return false
                val bpm = track.bpm ?: return false
                matchNumber(bpm, op, numericTarget)
            }
            RuleField.LUFS -> {
                if (!hasNumericTarget) return false
                val lufs = track.loudnessLufs ?: return false
                matchNumber(lufs, op, numericTarget)
            }
            RuleField.SAMPLE_RATE -> {
                if (!hasNumericTarget) return false
                val khz = parseNumericRateKHz(track.sampleRate)
                matchNumber(khz, op, numericTarget)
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

    private fun extractFourDigitYearFloat(rawDate: String): Float {
        if (rawDate.length < 4) return -1f
        var runLen = 0
        var acc = 0
        for (i in 0 until rawDate.length) {
            val c = rawDate[i]
            if (c in '0'..'9') {
                acc = acc * 10 + (c - '0')
                runLen++
                if (runLen == 4) {
                    return acc.toFloat()
                }
            } else {
                runLen = 0
                acc = 0
            }
        }
        return -1f
    }

    private fun parseNumericRateKHz(rate: String): Float {
        val len = rate.length
        var i = 0
        while (i < len && rate[i] !in '0'..'9') i++
        if (i >= len) return 44.1f

        var intPart = 0.0
        while (i < len && rate[i] in '0'..'9') {
            intPart = intPart * 10.0 + (rate[i] - '0')
            i++
        }
        var value = intPart
        if (i + 1 < len && rate[i] == '.' && rate[i + 1] in '0'..'9') {
            i++
            var fracDiv = 10.0
            while (i < len && rate[i] in '0'..'9') {
                value += (rate[i] - '0') / fracDiv
                fracDiv *= 10.0
                i++
            }
        }
        val num = value.toFloat()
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
