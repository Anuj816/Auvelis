package com.anuj.obsidian.data.repository

import androidx.compose.runtime.Immutable

@Immutable
data class PlayEventRecord(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val durationMs: Long,
    val isLossless: Boolean,
    val hour: Int,
    val timestamp: Long
)

/**
 * Pure (Android-free) codec and bounded append for the Wrapped play-event log.
 *
 * The log is a JSON array kept in SharedPreferences. Parsing is deliberately tolerant:
 * one malformed entry must never discard the rest of the history, and a truncated tail
 * (process killed mid-write) keeps every entry that was written completely.
 */
internal object ListeningEventStore {

    const val MAX_STORED_EVENTS = 3000

    private const val DEFAULT_DURATION_MS = 180_000L
    private const val DEFAULT_HOUR = 20

    /**
     * Appends [record], evicting the OLDEST entries when the log is at [max].
     * The new record is always kept.
     */
    fun append(
        existing: List<PlayEventRecord>,
        record: PlayEventRecord,
        max: Int = MAX_STORED_EVENTS
    ): List<PlayEventRecord> {
        if (max <= 0) return emptyList()
        val overflow = existing.size + 1 - max
        val start = if (overflow > 0) minOf(overflow, existing.size) else 0
        val out = ArrayList<PlayEventRecord>(minOf(existing.size - start + 1, max))
        for (i in start until existing.size) out.add(existing[i])
        out.add(record)
        return out
    }

    fun serialize(events: List<PlayEventRecord>): String {
        if (events.isEmpty()) return "[]"
        val sb = StringBuilder(events.size * 180 + 8)
        sb.append('[')
        for (i in events.indices) {
            if (i > 0) sb.append(',')
            val ev = events[i]
            sb.append("{\"trackId\":").append(ev.trackId)
            sb.append(",\"title\":")
            appendQuoted(sb, ev.title)
            sb.append(",\"artist\":")
            appendQuoted(sb, ev.artist)
            sb.append(",\"album\":")
            appendQuoted(sb, ev.album)
            sb.append(",\"genre\":")
            appendQuoted(sb, ev.genre)
            sb.append(",\"durationMs\":").append(ev.durationMs)
            sb.append(",\"isLossless\":").append(ev.isLossless)
            sb.append(",\"hour\":").append(ev.hour)
            sb.append(",\"timestamp\":").append(ev.timestamp)
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun parse(raw: String): List<PlayEventRecord> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<PlayEventRecord>()
        var i = 0
        val len = raw.length
        while (i < len) {
            when (raw[i]) {
                '"' -> {
                    val end = findStringEnd(raw, i)
                    if (end < 0) break
                    i = end + 1
                }
                '{' -> {
                    val end = findContainerEnd(raw, i)
                    if (end < 0) break // truncated tail: keep what was already parsed
                    parseObject(raw, i, end)?.let(out::add)
                    i = end + 1
                }
                else -> i++
            }
        }
        return out
    }

    private fun parseObject(raw: String, start: Int, end: Int): PlayEventRecord? {
        val fields = HashMap<String, String>(12)
        var i = start + 1
        while (i < end) {
            val c = raw[i]
            if (c == '"') {
                val keyEnd = findStringEnd(raw, i)
                if (keyEnd < 0 || keyEnd >= end) return null
                val key = unescape(raw, i + 1, keyEnd)
                i = keyEnd + 1
                while (i < end && raw[i].isWhitespace()) i++
                if (i >= end || raw[i] != ':') return null
                i++
                while (i < end && raw[i].isWhitespace()) i++
                if (i >= end) return null
                if (raw[i] == '"') {
                    val valueEnd = findStringEnd(raw, i)
                    if (valueEnd < 0 || valueEnd > end) return null
                    fields[key] = unescape(raw, i + 1, valueEnd)
                    i = valueEnd + 1
                } else if (raw[i] == '{' || raw[i] == '[') {
                    val valueEnd = findContainerEnd(raw, i)
                    if (valueEnd < 0 || valueEnd > end) return null
                    i = valueEnd + 1
                } else {
                    val valueStart = i
                    while (i < end && raw[i] != ',' && !raw[i].isWhitespace() && raw[i] != '}' && raw[i] != ']') i++
                    fields[key] = raw.substring(valueStart, i)
                }
            } else {
                i++
            }
        }
        return toRecord(fields)
    }

    private fun toRecord(fields: Map<String, String>): PlayEventRecord? {
        val title = (fields["title"] ?: fields["trackTitle"] ?: fields["name"])?.trim().orEmpty()
        if (title.isBlank()) return null
        val artist = (fields["artist"] ?: fields["artistName"])?.trim().orEmpty()
        val album = (fields["album"] ?: fields["albumName"])?.trim().orEmpty()
        val hour = (fields["hour"]?.toIntOrNull() ?: DEFAULT_HOUR).coerceIn(0, 23)
        return PlayEventRecord(
            trackId = (fields["trackId"] ?: fields["id"])?.toLongOrNull() ?: 0L,
            title = title,
            artist = artist.ifBlank { "Unknown Artist" },
            album = album.ifBlank { "Single" },
            genre = fields["genre"]?.trim().orEmpty(),
            durationMs = ((fields["durationMs"] ?: fields["duration"])?.toLongOrNull() ?: DEFAULT_DURATION_MS)
                .coerceAtLeast(1_000L),
            isLossless = (fields["isLossless"] ?: fields["lossless"])?.let {
                it.equals("true", ignoreCase = true) || it == "1"
            } ?: false,
            hour = hour,
            timestamp = (fields["timestamp"] ?: fields["playedAt"] ?: fields["ts"])?.toLongOrNull() ?: 0L
        )
    }

    /** Index of the closing quote, honouring backslash escapes, or -1 when unterminated. */
    private fun findStringEnd(raw: String, quoteStart: Int): Int {
        var i = quoteStart + 1
        while (i < raw.length) {
            when (raw[i]) {
                '\\' -> i += 2
                '"' -> return i
                else -> i++
            }
        }
        return -1
    }

    /** Index of the brace/bracket that closes the container starting at [start], or -1. */
    private fun findContainerEnd(raw: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < raw.length) {
            when (raw[i]) {
                '"' -> {
                    val end = findStringEnd(raw, i)
                    if (end < 0) return -1
                    i = end
                }
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun appendQuoted(sb: StringBuilder, value: String) {
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') {
                    sb.append("\\u")
                    val code = c.code
                    sb.append(HEX[code shr 12 and 0xF])
                    sb.append(HEX[code shr 8 and 0xF])
                    sb.append(HEX[code shr 4 and 0xF])
                    sb.append(HEX[code and 0xF])
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    private const val HEX = "0123456789abcdef"

    private fun unescape(raw: String, start: Int, end: Int): String {
        var slash = raw.indexOf('\\', start)
        if (slash < 0 || slash >= end) return raw.substring(start, end)
        val sb = StringBuilder(end - start)
        var i = start
        while (i < end) {
            val c = raw[i]
            if (c != '\\' || i + 1 >= end) {
                sb.append(c)
                i++
                continue
            }
            when (val esc = raw[i + 1]) {
                '"' -> { sb.append('"'); i += 2 }
                '\\' -> { sb.append('\\'); i += 2 }
                '/' -> { sb.append('/'); i += 2 }
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                'u' -> {
                    if (i + 5 < end) {
                        val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                        if (code != null) {
                            sb.append(code.toChar())
                            i += 6
                        } else {
                            sb.append(esc)
                            i += 2
                        }
                    } else {
                        sb.append(esc)
                        i += 2
                    }
                }
                else -> { sb.append(esc); i += 2 }
            }
        }
        return sb.toString()
    }
}
