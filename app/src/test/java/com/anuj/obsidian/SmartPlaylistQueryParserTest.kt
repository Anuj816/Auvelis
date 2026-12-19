package com.anuj.obsidian

import com.anuj.obsidian.data.repository.RuleField
import com.anuj.obsidian.data.repository.RuleOp
import com.anuj.obsidian.data.repository.SmartPlaylistQueryParser
import com.anuj.obsidian.data.repository.SmartPlaylistRule
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartPlaylistQueryParserTest {

    @Test
    fun `parses format bpm and year from a sentence`() {
        assertEquals(
            listOf(
                SmartPlaylistRule(RuleField.BPM, RuleOp.LESS_THAN, "100"),
                SmartPlaylistRule(RuleField.YEAR, RuleOp.EQUALS, "2024"),
                SmartPlaylistRule(RuleField.FORMAT, RuleOp.CONTAINS, "FLAC")
            ),
            SmartPlaylistQueryParser.parse("chill flac under 100 bpm from 2024")
        )
    }

    @Test
    fun `parses explicit field value pairs and keeps their casing`() {
        assertEquals(
            listOf(
                SmartPlaylistRule(RuleField.ARTIST, RuleOp.CONTAINS, "Pink Floyd"),
                SmartPlaylistRule(RuleField.GENRE, RuleOp.CONTAINS, "rock"),
                SmartPlaylistRule(RuleField.FAVORITE, RuleOp.IS_TRUE)
            ),
            SmartPlaylistQueryParser.parse("artist:Pink Floyd, genre:rock favorite")
        )
    }

    @Test
    fun `bare bpm becomes a five bpm range and hi-res maps to sample rate`() {
        assertEquals(
            listOf(
                SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, "115.0"),
                SmartPlaylistRule(RuleField.BPM, RuleOp.LESS_THAN, "125.0"),
                SmartPlaylistRule(RuleField.SAMPLE_RATE, RuleOp.GREATER_THAN, "47.9")
            ),
            SmartPlaylistQueryParser.parse("hi-res 120 bpm")
        )
    }

    @Test
    fun `quoted text becomes a title filter and unknown words are ignored`() {
        assertEquals(
            listOf(SmartPlaylistRule(RuleField.TITLE, RuleOp.CONTAINS, "Echoes")),
            SmartPlaylistQueryParser.parse("play \"Echoes\" loud")
        )
        assertEquals(emptyList<SmartPlaylistRule>(), SmartPlaylistQueryParser.parse("chill vibes"))
        assertEquals(emptyList<SmartPlaylistRule>(), SmartPlaylistQueryParser.parse("   "))
    }

    @Test
    fun `respects the rule limit`() {
        assertEquals(
            listOf(
                SmartPlaylistRule(RuleField.FORMAT, RuleOp.CONTAINS, "FLAC"),
                SmartPlaylistRule(RuleField.FORMAT, RuleOp.CONTAINS, "MP3")
            ),
            SmartPlaylistQueryParser.parse("flac mp3 wav", limit = 2)
        )
        assertEquals(emptyList<SmartPlaylistRule>(), SmartPlaylistQueryParser.parse("flac", limit = 0))
    }
}
