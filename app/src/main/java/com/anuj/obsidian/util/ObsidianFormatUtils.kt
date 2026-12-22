package com.anuj.obsidian.util

import kotlin.math.abs
import kotlin.math.round

private val POW10 = doubleArrayOf(
    1.0,
    10.0,
    100.0,
    1_000.0,
    10_000.0,
    100_000.0,
    1_000_000.0,
    10_000_000.0,
    100_000_000.0
)

private val HEX_LOWER = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
)

private val HEX_UPPER = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F'
)

fun StringBuilder.appendFixed(value: Float, decimals: Int): StringBuilder =
    appendFixed(value.toDouble(), decimals)

fun StringBuilder.appendFixed(value: Double, decimals: Int): StringBuilder {
    val d = decimals.coerceIn(0, POW10.lastIndex)
    if (!value.isFinite()) {
        append('0')
        if (d > 0) {
            append('.')
            repeat(d) { append('0') }
        }
        return this
    }
    if (d == 0) {
        val rounded = round(value)
        if (rounded == 0.0) {
            append('0')
        } else {
            append(rounded.toLong())
        }
        return this
    }

    val scale = POW10[d]
    val scaleLong = scale.toLong()
    val negative = value < 0.0
    val absScaled = round(abs(value) * scale)
    if (absScaled == 0.0) {
        append("0.")
        repeat(d) { append('0') }
        return this
    }
    val scaledLong = absScaled.toLong()
    val intPart = scaledLong / scaleLong
    val fracPart = scaledLong % scaleLong

    if (negative) append('-')
    append(intPart)
    append('.')

    var divisor = scaleLong / 10L
    while (divisor > 0L) {
        append(('0'.code + ((fracPart / divisor) % 10L).toInt()).toChar())
        divisor /= 10L
    }
    return this
}

fun formatFixed(value: Double, decimals: Int): String =
    StringBuilder(16).appendFixed(value, decimals).toString()

fun formatFixed(value: Float, decimals: Int): String =
    StringBuilder(16).appendFixed(value.toDouble(), decimals).toString()

fun formatSignedFixed(
    value: Double,
    decimals: Int,
    includePlusOnZero: Boolean = false
): String {
    val d = decimals.coerceIn(0, POW10.lastIndex)
    if (!value.isFinite()) {
        return buildString(16) {
            if (includePlusOnZero) append('+')
            appendFixed(0.0, d)
        }
    }
    val scale = POW10[d]
    val negative = value < 0.0
    val absScaled = round(abs(value) * scale)
    if (absScaled == 0.0) {
        return buildString(16) {
            if (includePlusOnZero) append('+')
            appendFixed(0.0, d)
        }
    }
    return buildString(16) {
        if (negative) {
            append('-')
        } else {
            append('+')
        }
        appendFixed(abs(value), d)
    }
}

fun formatSignedFixed(
    value: Float,
    decimals: Int,
    includePlusOnZero: Boolean = false
): String = formatSignedFixed(value.toDouble(), decimals, includePlusOnZero)

fun formatHexBytes(
    bytes: ByteArray,
    lowerCase: Boolean = true,
    maxChars: Int = Int.MAX_VALUE
): String {
    if (bytes.isEmpty() || maxChars <= 0) return ""
    val hex = if (lowerCase) HEX_LOWER else HEX_UPPER
    val targetChars = minOf(bytes.size * 2, maxChars)
    val chars = CharArray(targetChars)
    var ci = 0
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        if (ci < targetChars) chars[ci++] = hex[v ushr 4]
        if (ci < targetChars) chars[ci++] = hex[v and 0x0F]
        if (ci >= targetChars) break
    }
    return String(chars)
}

fun formatHexRgb(r: Int, g: Int, b: Int): String {
    val rc = r.coerceIn(0, 255)
    val gc = g.coerceIn(0, 255)
    val bc = b.coerceIn(0, 255)
    val chars = CharArray(7)
    chars[0] = '#'
    chars[1] = HEX_UPPER[rc ushr 4]
    chars[2] = HEX_UPPER[rc and 0x0F]
    chars[3] = HEX_UPPER[gc ushr 4]
    chars[4] = HEX_UPPER[gc and 0x0F]
    chars[5] = HEX_UPPER[bc ushr 4]
    chars[6] = HEX_UPPER[bc and 0x0F]
    return String(chars)
}

fun formatIsoDateYmd(year: Int, month1Based: Int, day: Int): String {
    val y = year.coerceIn(0, 9999)
    val m = month1Based.coerceIn(0, 99)
    val d = day.coerceIn(0, 99)
    val chars = CharArray(10)
    chars[0] = ('0'.code + (y / 1000) % 10).toChar()
    chars[1] = ('0'.code + (y / 100) % 10).toChar()
    chars[2] = ('0'.code + (y / 10) % 10).toChar()
    chars[3] = ('0'.code + y % 10).toChar()
    chars[4] = '-'
    chars[5] = ('0'.code + m / 10).toChar()
    chars[6] = ('0'.code + m % 10).toChar()
    chars[7] = '-'
    chars[8] = ('0'.code + d / 10).toChar()
    chars[9] = ('0'.code + d % 10).toChar()
    return String(chars)
}

fun formatMmSs(totalSeconds: Int): String {
    val safeSec = totalSeconds.coerceAtLeast(0)
    val mins = safeSec / 60
    val secs = safeSec % 60
    return buildString(8) {
        append(mins)
        append(':')
        append(('0'.code + secs / 10).toChar())
        append(('0'.code + secs % 10).toChar())
    }
}

/** Subtle freshness label for chart headers: "Updated 12 minutes ago". */
fun formatUpdatedAgo(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val elapsedMs = (nowMs - lastUpdatedMs).coerceAtLeast(0L)
    val minutes = elapsedMs / 60_000L
    return when {
        minutes < 1L -> "Updated just now"
        minutes == 1L -> "Updated 1 minute ago"
        minutes < 60L -> "Updated $minutes minutes ago"
        else -> {
            val hours = minutes / 60L
            if (hours == 1L) "Updated 1 hour ago" else "Updated $hours hours ago"
        }
    }
}
