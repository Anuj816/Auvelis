package com.anuj.obsidian

import com.anuj.obsidian.util.DiscordPresencePayload
import com.anuj.obsidian.util.buildDiscordActivityJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiscordPresenceUnitTest {

    private fun payload(
        state: String = "Playing Get Lucky",
        details: String = "Daft Punk • Random Access Memories",
        start: Long = 1_700_000_000_000L,
        end: Long = 1_700_000_180_000L,
        art: String? = "https://img.example/art.jpg",
        playing: Boolean = true
    ) = DiscordPresencePayload(
        state = state,
        details = details,
        trackId = 42L,
        startTimestampMs = start,
        endTimestampMs = end,
        albumArtUrl = art,
        deepLink = "auvelis://track/42",
        isPlaying = playing
    )

    @Test
    fun `playing activity mirrors listening presence with timestamps and artwork`() {
        val json = buildDiscordActivityJson(payload())
        assertEquals("Auvelis", json.getString("name"))
        assertEquals(2, json.getInt("type"))
        assertEquals("Playing Get Lucky", json.getString("details"))
        assertEquals("Daft Punk • Random Access Memories", json.getString("state"))
        val timestamps = json.getJSONObject("timestamps")
        assertEquals(1_700_000_000_000L, timestamps.getLong("start"))
        assertEquals(1_700_000_180_000L, timestamps.getLong("end"))
        val assets = json.getJSONObject("assets")
        assertEquals("https://img.example/art.jpg", assets.getString("large_image"))
        assertEquals("Daft Punk • Random Access Memories", assets.getString("large_text"))
        assertFalse(json.has("buttons"))
    }

    @Test
    fun `paused activity omits timestamps and unknown duration omits end`() {
        assertFalse(buildDiscordActivityJson(payload(playing = false)).has("timestamps"))

        val openEnded = buildDiscordActivityJson(payload(end = 0L))
        val timestamps = openEnded.getJSONObject("timestamps")
        assertTrue(timestamps.has("start"))
        assertFalse(timestamps.has("end"))
    }

    @Test
    fun `missing artwork omits assets and long lines truncate to 128 chars`() {
        assertFalse(buildDiscordActivityJson(payload(art = null)).has("assets"))

        val longTitle = "T".repeat(200)
        val longMeta = "A".repeat(200)
        val json = buildDiscordActivityJson(payload(state = longTitle, details = longMeta))
        assertEquals(128, json.getString("details").length)
        assertEquals(128, json.getString("state").length)
    }
}
