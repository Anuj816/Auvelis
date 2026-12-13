package com.anuj.obsidian

import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.remote.providers.AmazonMusicProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmazonMusicExtensionTest {

    @Test
    fun testExtractASINFromVariousAmazonUrls() {
        // Raw ASIN
        assertEquals("B00CRMWMZ0", AmazonMusicProvider.extractASIN("B00CRMWMZ0"))
        assertEquals("B00CRMX53S", AmazonMusicProvider.extractASIN("b00crmx53s"))

        // Track URL
        assertEquals("B00CRMX53S", AmazonMusicProvider.extractASIN("https://music.amazon.com/tracks/B00CRMX53S"))

        // Album URL with trackAsin parameter
        assertEquals("B00CRMX53S", AmazonMusicProvider.extractASIN("https://music.amazon.com/albums/B00CRMWMZ0?trackAsin=B00CRMX53S"))

        // Album URL without trackAsin parameter
        assertEquals("B00CRMWMZ0", AmazonMusicProvider.extractASIN("https://music.amazon.com/albums/B00CRMWMZ0"))

        // International domain
        assertEquals("B08HMWZ6QG", AmazonMusicProvider.extractASIN("https://music.amazon.co.uk/tracks/B08HMWZ6QG"))
        assertEquals("B08HMWZ6QG", AmazonMusicProvider.extractASIN("https://music.amazon.de/albums/B08HMWZ6QG"))
        assertEquals("B08HMWZ6QG", AmazonMusicProvider.extractASIN("https://music.amazon.in/tracks/B08HMWZ6QG"))
    }

    @Test
    fun testAmazonArtworkUpscaling() {
        val rawTemplate = "https://m.media-amazon.com/images/I/61vD3yfA0-L._{size}x{size}bb.jpg"
        val upscaled = AmazonMusicProvider.enhanceAmazonCoverUrl(rawTemplate)
        assertTrue(upscaled.contains("3000"))

        val rawThumbnail = "https://m.media-amazon.com/images/I/61vD3yfA0-L._AA256._SX472_SY472_BL0_QL100_.jpg"
        val enhanced = AmazonMusicProvider.enhanceAmazonCoverUrl(rawThumbnail)
        assertTrue(enhanced.contains("._SX3000_"))
    }

    @Test
    fun testDefaultExtensionsIncludeAllLatestRegistryItems() {
        val extensions = AppDatabase.DEFAULT_EXTENSIONS
        val ids = extensions.map { it.id }

        // Core official extensions
        assertTrue(ids.contains("spotify-web"))
        assertTrue(ids.contains("amazon"))
        assertTrue(ids.contains("apple-music"))
        assertTrue(ids.contains("soundcloud"))
        assertTrue(ids.contains("ytmusic-spotiflac"))
        assertTrue(ids.contains("deezer"))
        assertTrue(ids.contains("qobuz-web"))
        assertTrue(ids.contains("tidal-web"))

        // Newly added registry extensions
        assertTrue(ids.contains("bugs-music"))
        assertTrue(ids.contains("melon-music"))
        assertTrue(ids.contains("genie-music"))
        assertTrue(ids.contains("jiosaavn"))

        // Verify versions
        val amazonExt = extensions.find { it.id == "amazon" }
        assertNotNull(amazonExt)
        assertEquals("2.3.14", amazonExt?.version)
        assertEquals("Amazon Music", amazonExt?.name)
        assertTrue(amazonExt?.capabilities?.contains("lossless") == true)

        val spotifyExt = extensions.find { it.id == "spotify-web" }
        assertEquals("1.10.4", spotifyExt?.version)

        val appleExt = extensions.find { it.id == "apple-music" }
        assertEquals("1.4.14", appleExt?.version)
    }
}
