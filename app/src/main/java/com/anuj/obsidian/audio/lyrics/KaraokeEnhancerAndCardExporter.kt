package com.anuj.obsidian.audio.lyrics

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Supports:
 * 1. TTML (Timed Text Markup Language / Apple Music word-synced XML) -> Enhanced LRC conversion
 * 2. Per-track Lyric Timestamp Offset (`±50ms` nudge) persistence & `[offset:...]` LRC tag injection
 * 3. High-resolution Blurred Album-Art Lyric Card generator & native share intent
 */
object KaraokeEnhancerAndCardExporter {
    private const val PREFS_NAME = "obsidian_lyric_offsets_v1"

    private val TTML_P_REGEX = Regex(
        """<p\b[^>]*\bbegin=["']([^"']+)["'][^>]*>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TTML_SPAN_REGEX = Regex(
        """<span\b[^>]*\bbegin=["']([^"']+)["'][^>]*>(.*?)</span>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val XML_TAG_STRIP = Regex("""<[^>]+>""")
    private val OFFSET_HEADER_REGEX = Regex("""(?m)^\[offset:\s*([+-]?\d+)\]\s*$""", RegexOption.IGNORE_CASE)

    /**
     * Normalizes raw lyric text: if it is TTML (`<tt` or `<p begin=`), converts it into Enhanced LRC
     * with `<mm:ss.xx>` word timestamps so [SyncedLyricsParser] renders word-by-word karaoke sweep.
     */
    fun normalizeLyricsFormat(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.contains("<tt", ignoreCase = true) || trimmed.contains("<p begin=", ignoreCase = true)) {
            val converted = convertTtmlToEnhancedLrc(trimmed)
            if (converted.isNotBlank()) return converted
        }
        return trimmed
    }

    fun convertTtmlToEnhancedLrc(ttmlXml: String): String {
        val lines = mutableListOf<String>()
        TTML_P_REGEX.findAll(ttmlXml).forEach { pMatch ->
            val pBeginMs = parseTtmlTimeMs(pMatch.groupValues[1])
            val innerHtml = pMatch.groupValues[2]
            val lineTag = formatLrcTimestamp(pBeginMs, isWord = false)

            val spans = TTML_SPAN_REGEX.findAll(innerHtml).toList()
            if (spans.isNotEmpty()) {
                val sb = StringBuilder(lineTag).append(' ')
                for (span in spans) {
                    val wordBeginMs = parseTtmlTimeMs(span.groupValues[1])
                    val cleanWord = decodeXmlEntities(XML_TAG_STRIP.replace(span.groupValues[2], "")).trim()
                    if (cleanWord.isNotEmpty()) {
                        sb.append(formatLrcTimestamp(wordBeginMs, isWord = true))
                            .append(' ')
                            .append(cleanWord)
                            .append(' ')
                    }
                }
                lines.add(sb.toString().trim())
            } else {
                val plainLine = decodeXmlEntities(XML_TAG_STRIP.replace(innerHtml, "")).trim()
                if (plainLine.isNotEmpty()) {
                    lines.add("$lineTag $plainLine")
                }
            }
        }
        return lines.joinToString("\n")
    }

    fun parseTtmlTimeMs(rawTime: String): Long {
        val clean = rawTime.trim().removeSuffix("s")
        val parts = clean.split(':')
        return try {
            when (parts.size) {
                3 -> {
                    val h = parts[0].toLongOrNull() ?: 0L
                    val m = parts[1].toLongOrNull() ?: 0L
                    val s = parts[2].toDoubleOrNull() ?: 0.0
                    (h * 3600_000L) + (m * 60_000L) + (s * 1000.0).toLong()
                }
                2 -> {
                    val m = parts[0].toLongOrNull() ?: 0L
                    val s = parts[1].toDoubleOrNull() ?: 0.0
                    (m * 60_000L) + (s * 1000.0).toLong()
                }
                else -> {
                    val s = clean.toDoubleOrNull() ?: 0.0
                    (s * 1000.0).toLong()
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("KaraokeEnhancer", "Failed parsing TTML timestamp '$rawTime': ${t.message}")
            0L
        }
    }

    private fun formatLrcTimestamp(ms: Long, isWord: Boolean): String {
        val safe = ms.coerceAtLeast(0L)
        val minutes = safe / 60_000L
        val seconds = (safe % 60_000L) / 1000L
        val centis = (safe % 1000L) / 10L
        return buildString(11) {
            append(if (isWord) '<' else '[')
            if (minutes < 10L) append('0')
            append(minutes).append(':')
            if (seconds < 10L) append('0')
            append(seconds).append('.')
            if (centis < 10L) append('0')
            append(centis)
            append(if (isWord) '>' else ']')
        }
    }

    private fun decodeXmlEntities(input: String): String =
        input.replace("&amp;", "&")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private val offsetMemoryCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    fun getTrackOffsetMs(context: Context, trackId: Long): Long {
        if (trackId == 0L) return 0L
        offsetMemoryCache[trackId]?.let { return it }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = prefs.getLong("offset_$trackId", 0L).coerceIn(-15_000L, 15_000L)
        offsetMemoryCache[trackId] = loaded
        return loaded
    }

    fun setTrackOffsetMs(context: Context, trackId: Long, offsetMs: Long): Long {
        val clamped = offsetMs.coerceIn(-15_000L, 15_000L)
        if (trackId != 0L) {
            offsetMemoryCache[trackId] = clamped
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong("offset_$trackId", clamped)
                .apply()
            com.anuj.obsidian.ui.player.ObsidianPlaybackService.onLyricsStateChanged()
        }
        return clamped
    }

    /**
     * Embeds or updates `[offset:±N]` inside an LRC string so saving to the track persists the timing nudge.
     */
    fun injectOffsetHeaderIntoLrc(rawLrc: String, offsetMs: Long): String {
        if (rawLrc.isBlank()) return rawLrc
        val header = "[offset:$offsetMs]"
        return if (OFFSET_HEADER_REGEX.containsMatchIn(rawLrc)) {
            OFFSET_HEADER_REGEX.replaceFirst(rawLrc, header)
        } else {
            "$header\n$rawLrc"
        }
    }

    /**
     * Generates a 1080x1350 studio lyric card PNG with blurred gradient backdrop, lyric quote,
     * romanization/translation subtitle, and track metadata, then opens the Android Share Sheet.
     */
    suspend fun shareLyricQuoteCard(
        context: Context,
        track: DownloadedTrack,
        primaryLyric: String,
        secondaryLyric: String = "",
        primaryAccentArgb: Int = Color.rgb(0, 230, 195),
        secondaryAccentArgb: Int = Color.rgb(124, 77, 255)
    ): Boolean = withContext(Dispatchers.IO) {
        var bitmap: Bitmap? = null
        try {
            val width = 1080
            val height = 1350
            val cardBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap = cardBitmap
            val canvas = Canvas(cardBitmap)

            // 1. Deep Obsidian radial/linear studio backdrop
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Color.rgb(10, 12, 18),
                        blendArgb(Color.rgb(14, 17, 26), primaryAccentArgb, 0.24f),
                        blendArgb(Color.rgb(10, 12, 20), secondaryAccentArgb, 0.20f),
                        Color.rgb(7, 8, 12)
                    ),
                    floatArrayOf(0f, 0.35f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // 2. Frosted glass inner card
            val cardRect = RectF(76f, 110f, width - 76f, height - 110f)
            val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 18, 22, 32)
                style = Paint.Style.FILL
            }
            val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = blendArgb(Color.argb(110, 255, 255, 255), primaryAccentArgb, 0.45f)
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawRoundRect(cardRect, 54f, 54f, cardFillPaint)
            canvas.drawRoundRect(cardRect, 54f, 54f, cardStrokePaint)

            // 3. Top header pill ("AUVELIS HI-RES LYRICS")
            val overlinePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryAccentArgb
                textSize = 26f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = 0.16f
            }
            canvas.drawText("AUVELIS HI-RES LYRICS", 140f, 206f, overlinePaint)

            // 4. Decorative quote mark
            val quoteMarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(70, Color.red(primaryAccentArgb), Color.green(primaryAccentArgb), Color.blue(primaryAccentArgb))
                textSize = 150f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            canvas.drawText("“", 128f, 345f, quoteMarkPaint)

            // 5. Main Lyric Text (multi-line wrapped StaticLayout)
            val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = if (primaryLyric.length > 90) 52f else 64f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val textWidth = width - 280
            val mainLayout = StaticLayout.Builder
                .obtain(primaryLyric, 0, primaryLyric.length, lyricPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(10f, 1.12f)
                .setIncludePad(false)
                .build()

            canvas.save()
            canvas.translate(140f, 360f)
            mainLayout.draw(canvas)
            canvas.restore()

            var nextY = 360f + mainLayout.height + 40f

            // 6. Optional Romanized / Translated Secondary Lyric
            if (secondaryLyric.isNotBlank() && nextY < height - 360f) {
                val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(215, 200, 210, 230)
                    textSize = 38f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
                }
                val subLayout = StaticLayout.Builder
                    .obtain(secondaryLyric, 0, secondaryLyric.length, subPaint, textWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(6f, 1.1f)
                    .setIncludePad(false)
                    .build()
                canvas.save()
                canvas.translate(140f, nextY)
                subLayout.draw(canvas)
                canvas.restore()
            }

            // 7. Divider line above track metadata footer
            val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(55, 255, 255, 255)
                strokeWidth = 2f
            }
            canvas.drawLine(140f, height - 290f, width - 140f, height - 290f, dividerPaint)

            // 8. Track Title, Artist, Album & Audio Resolution Badge
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 42f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(210, 185, 195, 215)
                textSize = 31f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryAccentArgb
                textSize = 23f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                letterSpacing = 0.1f
            }

            val cleanTitle = track.title.take(36)
            val cleanArtist = "${track.artist} • ${track.album}".take(48)
            val techLine = "${track.format.uppercase()} ${track.bitDepth} • ${track.sampleRate}   |   MADE BY ANUJ"

            canvas.drawText(cleanTitle, 140f, height - 225f, titlePaint)
            canvas.drawText(cleanArtist, 140f, height - 178f, artistPaint)
            canvas.drawText(techLine, 140f, height - 138f, badgePaint)

            // 9. Write PNG to cache and trigger ACTION_SEND
            val shareDir = File(context.cacheDir, "shared_lyric_cards").apply { mkdirs() }
            val safeTrackId = track.id.toString().replace('-', '_')
            val outFile = File(shareDir, "auvelis_lyric_$safeTrackId.png")
            FileOutputStream(outFile).use { out ->
                cardBitmap.compress(Bitmap.CompressFormat.PNG, 96, out)
                out.flush()
            }
            if (!cardBitmap.isRecycled) {
                cardBitmap.recycle()
            }
            bitmap = null

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            withContext(Dispatchers.Main) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "“$primaryLyric” — ${track.title} by ${track.artist}")
                    clipData = android.content.ClipData.newUri(
                        context.contentResolver,
                        "Auvelis Lyric Card",
                        uri
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(shareIntent, "Share Lyric Card").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                )
            }
            true
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "KaraokeEnhancerAndCardExporter.shareLyricQuoteCard")
            false
        } finally {
            runCatching {
                val bmp = bitmap
                if (bmp != null && !bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun blendArgb(c1: Int, c2: Int, ratio: Float): Int {
        val r = if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else 0f
        val inv = 1f - r
        val a = (Color.alpha(c1) * inv + Color.alpha(c2) * r).toInt().coerceIn(0, 255)
        val red = (Color.red(c1) * inv + Color.red(c2) * r).toInt().coerceIn(0, 255)
        val green = (Color.green(c1) * inv + Color.green(c2) * r).toInt().coerceIn(0, 255)
        val blue = (Color.blue(c1) * inv + Color.blue(c2) * r).toInt().coerceIn(0, 255)
        return Color.argb(a, red, green, blue)
    }
}
