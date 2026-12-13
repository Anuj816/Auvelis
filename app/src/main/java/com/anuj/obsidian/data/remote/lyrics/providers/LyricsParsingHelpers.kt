package com.anuj.obsidian.data.remote.lyrics.providers

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Shared zero-dependency helpers for LRC formatting, TTML-to-LRC conversion, XML extraction,
 * HTML entity unescaping, and URL encoding across all free lyrics providers.
 */
internal object LyricsParsingHelpers {

    private val TTML_P_REGEX = Regex(
        """<p\b([^>]*)>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TTML_BEGIN_ATTR_REGEX = Regex(
        """\bbegin\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val XML_TAG_STRIP_REGEX = Regex("""<[^>]+>""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")

    fun urlEncode(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.toString())

    fun urlEncodePathSegment(value: String): String =
        urlEncode(value).replace("+", "%20")

    fun upgradeUrlToHttps(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }

    fun formatLrcTimestamp(timeMs: Long): String {
        val safeMs = timeMs.coerceAtLeast(0L)
        val totalCentis = safeMs / 10L
        val centis = (totalCentis % 100L).toInt()
        val totalSec = totalCentis / 100L
        val secs = (totalSec % 60L).toInt()
        val mins = (totalSec / 60L).coerceAtMost(99L).toInt()
        return String.format(Locale.ROOT, "[%02d:%02d.%02d]", mins, secs, centis)
    }

    fun convertTimedLinesToLrc(lines: List<Pair<Long, String>>): String {
        if (lines.isEmpty()) return ""
        val sb = StringBuilder(lines.size * 36)
        var validCount = 0
        for ((tsMs, rawText) in lines.sortedBy { it.first }) {
            val clean = decodeBasicHtmlEntities(rawText)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (clean.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(formatLrcTimestamp(tsMs)).append(' ').append(clean)
            validCount++
        }
        return if (validCount >= 3) sb.toString() else ""
    }

    /**
     * Parses Timed Text Markup Language (TTML) `<p begin="...">...</p>` paragraphs into
     * standard `[mm:ss.xx]` LRC lines (when valid timestamps exist) plus a clean plain fallback.
     */
    fun parseTtmlToLrcAndPlain(ttmlXml: String): Pair<String, String> {
        if (ttmlXml.isBlank()) return "" to ""
        val timed = ArrayList<Pair<Long, String>>(48)
        val plainLines = ArrayList<String>(48)

        for (match in TTML_P_REGEX.findAll(ttmlXml)) {
            val attrs = match.groupValues[1]
            val innerHtml = match.groupValues[2]
            val text = decodeBasicHtmlEntities(
                XML_TAG_STRIP_REGEX.replace(
                    innerHtml.replace("<br/>", " ", ignoreCase = true)
                        .replace("<br />", " ", ignoreCase = true)
                        .replace("<br>", " ", ignoreCase = true),
                    " "
                )
            ).replace(MULTI_SPACE_REGEX, " ").trim()
            if (text.isBlank()) continue
            plainLines.add(text)

            val beginRaw = TTML_BEGIN_ATTR_REGEX.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            val beginMs = parseTtmlTimestampMs(beginRaw)
            if (beginMs != null && beginMs >= 0L) {
                timed.add(beginMs to text)
            }
        }

        val syncedLrc = convertTimedLinesToLrc(timed)
        val plainText = if (plainLines.size >= 3) plainLines.joinToString("\n") else ""
        return syncedLrc to plainText
    }

    /**
     * Parses TTML time expressions such as `01:23.456`, `00:01:23.45`, `83.45s`, `83450ms`, or `45.2`.
     */
    fun parseTtmlTimestampMs(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.endsWith("ms", ignoreCase = true)) {
            return s.dropLast(2).toDoubleOrNull()?.toLong()
        }
        if (s.endsWith("s", ignoreCase = true)) {
            return s.dropLast(1).toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        val colonParts = s.split(':')
        return when (colonParts.size) {
            1 -> s.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            2 -> {
                val mins = colonParts[0].toLongOrNull() ?: return null
                val secs = colonParts[1].toDoubleOrNull() ?: return null
                mins * 60_000L + (secs * 1000.0).toLong()
            }
            3 -> {
                val hrs = colonParts[0].toLongOrNull() ?: return null
                val mins = colonParts[1].toLongOrNull() ?: return null
                val secs = colonParts[2].toDoubleOrNull() ?: return null
                (hrs * 3600L + mins * 60L) * 1000L + (secs * 1000.0).toLong()
            }
            else -> null
        }
    }

    fun decodeBasicHtmlEntities(s: String): String {
        if (!s.contains('&')) return s.trim()
        return s
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .trim()
    }

    fun extractXmlTag(xml: String, tag: String): String {
        val open = "<$tag>"
        val close = "</$tag>"
        val start = xml.indexOf(open)
        if (start < 0) return ""
        val end = xml.indexOf(close, start + open.length)
        if (end <= start + open.length) return ""
        var inner = xml.substring(start + open.length, end).trim()
        if (inner.startsWith("<![CDATA[") && inner.endsWith("]]>")) {
            inner = inner.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        }
        return decodeBasicHtmlEntities(inner)
    }

    fun extractJsonObjectSubstring(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return ""
        return raw.substring(start, end + 1)
    }

    fun extractJsonArraySubstring(raw: String): String {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) return ""
        return raw.substring(start, end + 1)
    }
}
