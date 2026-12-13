package com.anuj.obsidian

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.local.FastAlbumArtOnlineAndFallbackHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ArtworkQualityAndNotificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DevicePerformanceManager.resetRuntimeThrottle()
        FastAlbumArtHelper.trimMemoryCache(evictAll = true)
    }

    @Test
    fun upgradeArtworkUrlToMaxQuality_upgradesYoutubeAndProviderUrlsToFullResolution() {
        // Blurry YouTube thumbnails with sqp/rs crop params must upgrade cleanly to maxresdefault
        val ytMq = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"
        val ytHqSqp = "https://i9.ytimg.com/vi_webp/dQw4w9WgXcQ/hqdefault.webp?sqp=-oaymwEcCPYBEIoBSFXyq4qpAw4IARUAAIhCGAFwAcABBg==&rs=AOn4CLAbc"
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(ytMq))
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(ytHqSqp))

        // Thumbnail mode selects sharp 640x480 sddefault instead of blurry 180p mqdefault
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(ytMq))

        // Live stream thumbs preserve _live suffix
        val ytLive = "https://i.ytimg.com/vi/AbCdEf12345/hqdefault_live.jpg"
        assertEquals("https://i.ytimg.com/vi/AbCdEf12345/maxresdefault_live.jpg", FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(ytLive))

        // YouTube Music / Googleusercontent thumbnails upgrade to 1200x1200 square cover
        val ytmLow = "https://lh3.googleusercontent.com/abcDEF123=w60-h60-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/abcDEF123=w1200-h1200-l90-rj", FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(ytmLow))

        // Apple / Tidal / Deezer upgrade to full resolution on normal budget
        assertTrue(FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality("https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg").contains("/1200x1200bb.jpg"))
        assertTrue(FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality("https://resources.tidal.com/images/320x320.jpg").contains("/1280x1280.jpg"))
        assertTrue(FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality("https://e-cdns-images.dzcdn.net/images/cover/250x250-000000-80-0-0.jpg").contains("/1000x1000-"))
    }

    @Test
    fun buildArtworkFallbackUrls_providesOrderedMaxresSdHqCascadeForYoutube() {
        val candidates = FastAlbumArtOnlineAndFallbackHelper.buildArtworkFallbackUrls(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwEc"
        )
        assertTrue(candidates.size >= 3)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", candidates[0])
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", candidates[1])
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", candidates[2])
    }

    @Test
    fun findWarmBitmapForNotification_reusesLargerUiCachedBitmapSynchronously() {
        val track = DownloadedTrack(
            id = 4242L,
            title = "Neon Skyline",
            artist = "Synthwave",
            album = "Night Drive",
            durationSeconds = 210,
            localFilePath = "/music/neon.flac",
            albumArtUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        )

        // Simulate hero/player having already warmed the 512px bitmap in FastAlbumArtHelper
        val largeBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        FastAlbumArtHelper.putMemoryCachedBitmap(FastAlbumArtHelper.buildTrackCacheKey(track, "512"), largeBmp)

        val warm = FastAlbumArtHelper.findWarmBitmapForNotification(context, track, targetSize = 384)
        assertNotNull("Notification should synchronously hit warm 512px UI bitmap without disk/network stall", warm)
        assertFalse(warm!!.isRecycled)
        assertTrue(warm.width <= 384 && warm.height <= 384)
        assertEquals(Bitmap.Config.ARGB_8888, warm.config)
    }
}
