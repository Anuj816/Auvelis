@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.anuj.obsidian.audio.dj.CrossfaderCurve
import com.anuj.obsidian.audio.dj.DjThreeBandEqProcessor
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.SpotiFlacModule
import com.anuj.obsidian.ui.theme.PRESET_THEMES
import com.anuj.obsidian.ui.theme.PitchBlack
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.getActiveThemePalette
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DjEngineThemeAndSpotifyUnitTest {

    // -------------------------------------------------------------------------
    // 1. Spotify Track Metadata Extraction & Strict Stream Matching
    // -------------------------------------------------------------------------

    @Test
    fun `extractSpotifyArtistsFromJson extracts collaborator credits and rejects placeholders`() {
        val multiArtistJson = JSONObject().apply {
            put("title", "Get Lucky")
            put(
                "artists",
                JSONArray().apply {
                    put(JSONObject().put("name", "Daft Punk"))
                    put(JSONObject().put("name", "Pharrell Williams"))
                    put(JSONObject().put("name", "Nile Rodgers"))
                }
            )
        }
        assertEquals(
            "Daft Punk, Pharrell Williams, Nile Rodgers",
            MusicApiService.extractSpotifyArtistsFromJson(multiArtistJson)
        )

        val subtitleTrackJson = JSONObject().apply {
            put("title", "Starboy")
            put("subtitle", "The Weeknd, Daft Punk")
        }
        assertEquals(
            "The Weeknd, Daft Punk",
            MusicApiService.extractSpotifyArtistsFromJson(subtitleTrackJson)
        )

        val placeholderPlaylistJson = JSONObject().apply {
            put("title", "Track")
            put("subtitle", "Playlist by Alex")
        }
        assertEquals("", MusicApiService.extractSpotifyArtistsFromJson(placeholderPlaylistJson))
        assertTrue(MusicApiService.isPlaceholderArtist("Spotify Playlist"))
        assertTrue(MusicApiService.isPlaceholderArtist("Various Artists"))
        assertFalse(MusicApiService.isPlaceholderArtist("Taylor Swift"))
    }

    @Test
    fun `extractBestSpotifyImageUrl selects highest resolution artwork`() {
        val trackJson = JSONObject().apply {
            put(
                "visualIdentity",
                JSONObject().put(
                    "image",
                    JSONArray().apply {
                        put(JSONObject().put("url", "https://i.scdn.co/image/small").put("maxWidth", 64))
                        put(JSONObject().put("url", "https://i.scdn.co/image/large").put("maxWidth", 640))
                        put(JSONObject().put("url", "https://i.scdn.co/image/medium").put("maxWidth", 300))
                    }
                )
            )
        }
        assertEquals(
            "https://i.scdn.co/image/large",
            MusicApiService.extractBestSpotifyImageUrl(trackJson)
        )
    }

    @Test
    fun `strict title and multi-artist matching rejects closest-name wrong songs`() {
        // Exact & versioned matches score high
        val exactScore = MusicApiService.calculateTrackTitleMatchScore("Blinding Lights", "Blinding Lights")
        assertTrue("Exact title score should be >= 0.99, was $exactScore", exactScore >= 0.99)

        val remasterScore = MusicApiService.calculateTrackTitleMatchScore(
            "Bohemian Rhapsody",
            "Bohemian Rhapsody (2011 Remaster)"
        )
        assertTrue("Remaster title score should be >= 0.85, was $remasterScore", remasterScore >= 0.85)

        // Wrong song with similar words must score strictly below resolution cutoff (0.60/0.72)
        val starboyVsStarlight = MusicApiService.calculateTrackTitleMatchScore("Starboy", "Starlight")
        assertTrue(
            "Unrelated 'Starlight' must not falsely match 'Starboy' (score=$starboyVsStarlight)",
            starboyVsStarlight < 0.60
        )

        val shapeDiff = MusicApiService.calculateTrackTitleMatchScore("Shape of You", "Shape of My Heart")
        assertTrue(
            "'Shape of My Heart' must score low vs 'Shape of You' (score=$shapeDiff)",
            shapeDiff < 0.60
        )

        // Multi-artist contributor matching (comma-separated Spotify playlist artists vs single-credit store result)
        val collabScore = MusicApiService.matchArtistsWithSingerId(
            reqArtist = "Travis Scott, Kendrick Lamar",
            reqArtistId = "",
            candArtist = "Kendrick Lamar",
            candArtistId = ""
        )
        assertTrue("Overlapping collaborator should match >= 0.90, was $collabScore", collabScore >= 0.90)

        val wrongArtistScore = MusicApiService.matchArtistsWithSingerId(
            reqArtist = "The Weeknd",
            reqArtistId = "",
            candArtist = "Coldplay",
            candArtistId = ""
        )
        assertTrue("Wrong artist must score < 0.30, was $wrongArtistScore", wrongArtistScore < 0.30)
    }

    @Test
    fun `SpotiFlacModule parseLink recognizes Spotify shortlinks and localized playlist URLs`() {
        val shortLink = SpotiFlacModule.parseLink("https://spotify.link/abc123XYZ")
        assertEquals(SpotiFlacModule.Provider.SPOTIFY, shortLink?.first)
        assertEquals(SpotiFlacModule.LinkType.UNKNOWN, shortLink?.second)

        val spotiFiLink = SpotiFlacModule.parseLink("https://spoti.fi/3xYzAbC")
        assertEquals(SpotiFlacModule.Provider.SPOTIFY, spotiFiLink?.first)
        assertEquals(SpotiFlacModule.LinkType.UNKNOWN, spotiFiLink?.second)

        val localizedPlaylist = SpotiFlacModule.parseLink(
            "https://open.spotify.com/intl-en/playlist/37i9dQZF1DXcBWIGoYBM5M?si=12345"
        )
        assertEquals(SpotiFlacModule.Provider.SPOTIFY, localizedPlaylist?.first)
        assertEquals(SpotiFlacModule.LinkType.PLAYLIST, localizedPlaylist?.second)
    }

    // -------------------------------------------------------------------------
    // 2. DJ DSP (24-bit, 32-bit, Float NaN Guard) & Deck Mixer State
    // -------------------------------------------------------------------------

    @Test
    fun `DjThreeBandEqProcessor handles 24-bit, 32-bit, and non-finite float samples cleanly`() {
        val processor = DjThreeBandEqProcessor()

        // 24-bit 3-byte Little Endian PCM path
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))
        processor.flush()
        processor.setBandGains(low = 1.2f, mid = 0.8f, high = 1.4f)
        val frames24 = 256
        val buf24 = ByteBuffer.allocateDirect(frames24 * 2 * 3).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames24 * 2) {
            val sample24 = (sin(2.0 * PI * 440.0 * i / 48000.0) * 4_000_000.0).toInt()
            buf24.put((sample24 and 0xFF).toByte())
            buf24.put(((sample24 ushr 8) and 0xFF).toByte())
            buf24.put(((sample24 ushr 16) and 0xFF).toByte())
        }
        buf24.flip()
        processor.queueInput(buf24)
        assertEquals(frames24 * 2 * 3, processor.output.remaining())
        assertTrue("24-bit audio processing should update VU level", processor.currentVuLevel > 0f)

        // 32-bit PCM path
        processor.configure(AudioProcessor.AudioFormat(96000, 2, C.ENCODING_PCM_32BIT))
        processor.flush()
        val frames32 = 128
        val buf32 = ByteBuffer.allocateDirect(frames32 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames32 * 2) { buf32.putInt(500_000_000) }
        buf32.flip()
        processor.queueInput(buf32)
        assertEquals(frames32 * 2 * 4, processor.output.remaining())

        // Non-finite Float PCM protection (NaN / Inf must never poison filter state)
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        val fBuf = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.LITTLE_ENDIAN)
        fBuf.putFloat(Float.NaN)
        fBuf.putFloat(Float.POSITIVE_INFINITY)
        fBuf.putFloat(Float.NEGATIVE_INFINITY)
        fBuf.putFloat(0.25f)
        repeat(4) { fBuf.putFloat(0.25f) }
        fBuf.flip()
        processor.queueInput(fBuf)
        val fOut = processor.output
        assertEquals(8 * 4, fOut.remaining())
        while (fOut.hasRemaining()) {
            val s = fOut.getFloat()
            assertTrue("Output sample must remain finite after NaN/Inf input: $s", s.isFinite())
        }
        processor.reset()
    }

    @Test
    fun `ObsidianDjDeckEngine pitch range, key lock, EQ, loops, hot cues, and crossfader curves update cleanly`() {
        ObsidianDjDeckEngine.release()
        try {
            ObsidianDjDeckEngine.setCrossfader(0.25f)
            ObsidianDjDeckEngine.setCrossfaderCurve(CrossfaderCurve.FAST_CUT)
            ObsidianDjDeckEngine.setMasterVolume(0.85f)

            ObsidianDjDeckEngine.setPitchPercent("DECK_A", 14.0f)
            // Initially clamped to +/-8%
            assertEquals(8.0f, ObsidianDjDeckEngine.mixerState.value.deckA.pitchPercent, 0.01f)

            ObsidianDjDeckEngine.togglePitchRange("DECK_A")
            assertEquals(16.0f, ObsidianDjDeckEngine.mixerState.value.deckA.pitchRangePercent, 0.01f)
            ObsidianDjDeckEngine.setPitchPercent("DECK_A", 14.0f)
            assertEquals(14.0f, ObsidianDjDeckEngine.mixerState.value.deckA.pitchPercent, 0.01f)
            assertEquals(1.14f, ObsidianDjDeckEngine.mixerState.value.deckA.effectiveSpeed, 0.01f)

            ObsidianDjDeckEngine.toggleKeyLock("DECK_A")
            assertTrue(ObsidianDjDeckEngine.mixerState.value.deckA.keyLockEnabled)

            ObsidianDjDeckEngine.setBandGain("DECK_A", "low", 1.5f)
            ObsidianDjDeckEngine.toggleEqKill("DECK_A", "mid")
            assertEquals(1.5f, ObsidianDjDeckEngine.mixerState.value.deckA.lowGain, 0.01f)
            assertTrue(ObsidianDjDeckEngine.mixerState.value.deckA.midKill)

            ObsidianDjDeckEngine.resetDeckEq("DECK_A")
            assertEquals(1.0f, ObsidianDjDeckEngine.mixerState.value.deckA.lowGain, 0.01f)
            assertFalse(ObsidianDjDeckEngine.mixerState.value.deckA.midKill)

            // Hot cues & beat loop
            ObsidianDjDeckEngine.triggerHotCue("DECK_A", 2)
            assertTrue(ObsidianDjDeckEngine.mixerState.value.deckA.hotCues.first { it.id == 2 }.isActive)
            ObsidianDjDeckEngine.clearHotCue("DECK_A", 2)
            assertFalse(ObsidianDjDeckEngine.mixerState.value.deckA.hotCues.first { it.id == 2 }.isActive)

            ObsidianDjDeckEngine.toggleLoop("DECK_A", 4.0f)
            val loopState = ObsidianDjDeckEngine.mixerState.value.deckA
            assertTrue(loopState.isLoopActive)
            assertEquals(4.0f, loopState.loopBeats, 0.01f)
            assertTrue(loopState.loopEndMs > loopState.loopStartMs)

            ObsidianDjDeckEngine.syncBpm()
            assertTrue(ObsidianDjDeckEngine.mixerState.value.isSyncActive)
            ObsidianDjDeckEngine.resetPitch("DECK_A")
            assertEquals(0.0f, ObsidianDjDeckEngine.mixerState.value.deckA.pitchPercent, 0.01f)
            assertFalse(ObsidianDjDeckEngine.mixerState.value.isSyncActive)

            val mixer = ObsidianDjDeckEngine.mixerState.value
            assertEquals(0.25f, mixer.crossfaderPosition, 0.01f)
            assertEquals(CrossfaderCurve.FAST_CUT, mixer.crossfaderCurve)
            assertEquals(0.85f, mixer.masterVolume, 0.01f)
        } finally {
            ObsidianDjDeckEngine.release()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Full-App Dynamic Theme System (All Surfaces & Modes)
    // -------------------------------------------------------------------------

    @Test
    fun `getActiveThemePalette drives distinct app-wide surfaces for presets, pitch black, and custom RGB`() {
        assertEquals(4, PRESET_THEMES.size)

        val velvet = getActiveThemePalette(AppSettings(themePreset = "velvet", themeMode = "tinted"))
        val auvelis = getActiveThemePalette(AppSettings(themePreset = "auvelis", themeMode = "tinted"))
        val monochrome = getActiveThemePalette(AppSettings(themePreset = "monochrome", themeMode = "tinted"))
        val daylight = getActiveThemePalette(AppSettings(themePreset = "daylight", themeMode = "tinted"))

        // Curated catalog: one shared dark surface system, distinct accent identity per preset
        assertEquals(velvet.background, auvelis.background)
        assertEquals(velvet.surfaceCard, monochrome.surfaceCard)
        assertEquals(velvet.border, auvelis.border)
        assertNotEquals(velvet.primary, auvelis.primary)
        assertNotEquals(auvelis.primary, monochrome.primary)
        assertNotEquals(velvet.background, daylight.background)

        // Elevation hierarchy must stay progressively brighter from background -> surface -> card -> elevated
        for (preset in PRESET_THEMES) {
            val pal = getActiveThemePalette(AppSettings(themePreset = preset.id, themeMode = "tinted"))
            assertTrue(
                "${preset.id} surface must be lighter than background",
                pal.surface.luminance() > pal.background.luminance()
            )
            assertTrue(
                "${preset.id} surfaceCard must be lighter than surface",
                pal.surfaceCard.luminance() > pal.surface.luminance()
            )
            assertTrue(
                "${preset.id} surfaceElevated must be lighter than surfaceCard",
                pal.surfaceElevated.luminance() > pal.surfaceCard.luminance()
            )
        }

        // Pitch black mode enforces true OLED black background while retaining accent-tinted surface cards
        val oledVelvet = getActiveThemePalette(AppSettings(themePreset = "velvet", themeMode = "pitch_black"))
        assertEquals(PitchBlack, oledVelvet.background)
        assertNotEquals(PitchBlack, oledVelvet.surfaceCard)

        // Custom RGB palette dynamically tints surfaces & computes legible contrast onPrimary
        val customBrightYellow = getActiveThemePalette(
            AppSettings(
                themePreset = "custom",
                themeMode = "tinted",
                customPrimaryColor = 0xFFFFEA00L,
                customSecondaryColor = 0xFF1A237EL,
                customBackgroundColor = 0xFF101218L
            )
        )
        assertEquals(Color(0xFFFFEA00L), customBrightYellow.primary)
        assertEquals(Color(0xFF060709), customBrightYellow.onPrimary) // Dark text on bright yellow
        assertEquals(Color(0xFFF8FAFC), customBrightYellow.onSecondary) // Light text on dark indigo
        assertTrue(customBrightYellow.surface.luminance() > customBrightYellow.background.luminance())
        assertEquals(Color(0xFF060709), computeContrastOnColor(Color.White))
        assertEquals(Color(0xFFF8FAFC), computeContrastOnColor(Color.Black))
    }
}
