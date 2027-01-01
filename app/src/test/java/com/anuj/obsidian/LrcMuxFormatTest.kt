package com.anuj.obsidian

import com.anuj.obsidian.data.remote.lyrics.providers.MuxLine
import com.anuj.obsidian.data.remote.lyrics.providers.MuxWord
import com.anuj.obsidian.data.remote.lyrics.providers.formatLrcMuxLines
import com.anuj.obsidian.data.remote.lyrics.providers.muxLooksCensored
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the LRCMux (Lyrics Hub extension) LRC formatter. */
class LrcMuxFormatTest {

    @Test
    fun wordTimedLinesBecomeWordSyncedLrc() {
        val (text, synced) = formatLrcMuxLines(
            listOf(
                MuxLine(
                    startMs = 1_000L,
                    text = "Hello world",
                    words = listOf(MuxWord("Hello", 1_000L), MuxWord("world", 1_500L))
                ),
                MuxLine(startMs = 3_000L, text = "Next line")
            )
        )
        assertTrue(synced)
        assertEquals("[00:01.00]<00:01.00>Hello <00:01.50>world\n[00:03.00]Next line", text)
    }

    @Test
    fun lineTimedOnlyStaysLineSynced() {
        val (text, synced) = formatLrcMuxLines(
            listOf(MuxLine(startMs = 2_000L, text = "Only line timing"))
        )
        assertFalse(synced)
        assertEquals("[00:02.00]Only line timing", text)
    }

    @Test
    fun untimedLinesBecomePlainText() {
        val (text, synced) = formatLrcMuxLines(
            listOf(MuxLine(0L, "first"), MuxLine(0L, "second"))
        )
        assertFalse(synced)
        assertEquals("first\nsecond", text)
    }

    @Test
    fun blankAndCreditLinesAreDropped() {
        val (text, _) = formatLrcMuxLines(
            listOf(
                MuxLine(0L, "  "),
                MuxLine(0L, "Lyrics provided by KuGou Music"),
                MuxLine(0L, "real")
            )
        )
        assertEquals("real", text)
    }

    @Test
    fun censoredDetectionFlagsAsteriskGluedWords() {
        assertTrue(muxLooksCensored(listOf(MuxLine(0L, "damn**** song"))))
        assertTrue(muxLooksCensored(listOf(MuxLine(0L, "ok", listOf(MuxWord("f***", 0L))))))
        assertFalse(muxLooksCensored(listOf(MuxLine(0L, "clean lyrics here"))))
    }
}
