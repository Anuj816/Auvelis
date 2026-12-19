package com.anuj.obsidian

import android.app.Notification
import android.content.Context
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.ui.player.MediaNotificationManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OriginOsNotificationAndScrollOptimizationTest {

    private fun getLiveMediaSession(service: ObsidianPlaybackService): MediaSession {
        val field = ObsidianPlaybackService::class.java.getDeclaredField("mediaSession").apply {
            isAccessible = true
        }
        return field.get(service) as MediaSession
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `OriginOS 6 MediaSession preserves core transport commands, extras, and custom slot buttons`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        try {
            val customButtons = service.getCustomLayoutButtons()
            assertEquals(2, customButtons.size)

            val shuffleBtn = customButtons[0]
            assertEquals(ObsidianPlaybackService.ACTION_SHUFFLE, shuffleBtn.sessionCommand?.customAction)
            assertTrue(
                "Shuffle button must bind to SLOT_BACK_SECONDARY",
                shuffleBtn.slots.contains(CommandButton.SLOT_BACK_SECONDARY)
            )
            assertTrue(
                "Shuffle button must use explicit ICON_SHUFFLE_OFF or ICON_SHUFFLE_ON",
                shuffleBtn.icon == CommandButton.ICON_SHUFFLE_OFF || shuffleBtn.icon == CommandButton.ICON_SHUFFLE_ON
            )

            val closeBtn = customButtons[1]
            assertEquals(ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION, closeBtn.sessionCommand?.customAction)
            assertEquals(CommandButton.ICON_UNDEFINED, closeBtn.icon)
            assertEquals(R.drawable.ic_notif_close, closeBtn.iconResId)
            assertEquals("Close", closeBtn.displayName.toString())
            assertTrue(
                "Close button must bind to SLOT_FORWARD_SECONDARY",
                closeBtn.slots.contains(CommandButton.SLOT_FORWARD_SECONDARY)
            )

            // Retrieve the live MediaLibrarySession bound to ForwardingPlayer
            val session = getLiveMediaSession(service)

            val sessionExtras = session.sessionExtras
            assertTrue(
                sessionExtras.getBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS")
            )
            assertTrue(
                sessionExtras.getBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT")
            )

            val commands = session.player.availableCommands
            assertTrue(commands.contains(Player.COMMAND_PLAY_PAUSE))
            assertTrue(commands.contains(Player.COMMAND_PREPARE))
            assertTrue(commands.contains(Player.COMMAND_STOP))
            assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT))
            assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
            assertTrue(commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
            assertTrue(commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
            assertTrue(commands.contains(Player.COMMAND_GET_TIMELINE))
            assertFalse(commands.contains(Player.COMMAND_SET_SHUFFLE_MODE))
            assertFalse(commands.contains(Player.COMMAND_SET_REPEAT_MODE))
            assertTrue(session.player.hasNextMediaItem())
            assertTrue(session.player.hasPreviousMediaItem())
        } finally {
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `OriginOS 6 ForwardingPlayer reports STATE_READY when active track is loaded during track transition`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val sampleTrack = DownloadedTrack(
            id = 505L,
            title = "Transition Stability",
            artist = "Obsidian Lab",
            album = "Hi-Res Session",
            durationSeconds = 215,
            localFilePath = ""
        )
        try {
            ObsidianApplication.playerManager.playPlaylist(listOf(sampleTrack), startIndex = 0, isShuffle = false)
            val liveSession = getLiveMediaSession(service)
            assertEquals(
                "ForwardingPlayer must never drop to STATE_IDLE/ENDED while a track is active",
                Player.STATE_READY,
                liveSession.player.playbackState
            )

            val provider = MediaNotificationManager(service)
            val built = provider.buildNotification(liveSession)
            assertEquals(NotificationCompat.CATEGORY_TRANSPORT, built.notification.category)
            val titles = built.notification.actions?.mapNotNull { it.title?.toString() }.orEmpty()
            assertTrue("Notification must include Previous", titles.contains("Previous"))
            assertTrue("Notification must include Play or Pause", titles.contains("Play") || titles.contains("Pause"))
            assertTrue("Notification must include Next", titles.contains("Next"))
            assertTrue("Notification must include Shuffle", titles.any { it.startsWith("Shuffle") })
            assertTrue("Notification must include Close", titles.contains("Close"))
            provider.release()
        } finally {
            ObsidianApplication.playerManager.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `FastAlbumArtHelper non-blocking scroll mode caches negative local sentinel without network lookup`() = runBlocking {
        FastAlbumArtHelper.clearNegativeCaches()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unmappedTrack = DownloadedTrack(
            id = 8842L,
            title = "",
            artist = "Unknown Artist",
            album = "Offline",
            durationSeconds = 180,
            albumArtUrl = "",
            localFilePath = ""
        )

        val mainThreadFastResult = FastAlbumArtHelper.resolveArtworkPathSync(
            context = context,
            track = unmappedTrack,
            allowNetworkLookup = false
        )
        assertEquals("", mainThreadFastResult)

        val ioResult = runBlocking(Dispatchers.IO) {
            FastAlbumArtHelper.resolveArtworkPathSync(
                context = context,
                track = unmappedTrack,
                allowNetworkLookup = false
            )
        }
        assertEquals("", ioResult)
        assertEquals("", FastAlbumArtHelper.peekCachedArtworkPath(unmappedTrack))
        FastAlbumArtHelper.clearNegativeCaches()
    }

    @Test
    fun `FastAlbumArtHelper upgradeArtworkUrlToMaxQuality scales provider artwork URLs and upgrades cleartext HTTP to HTTPS`() {
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/cover/600x600bb.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/cover/100x100bb.jpg"
            )
        )
        assertEquals(
            "https://c.saavncdn.com/123/art_500x500.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality("http://c.saavncdn.com/123/art_150x150.jpg")
        )
        assertEquals(
            "https://c.saavncdn.com/123/art_500x500.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlForThumbnail("http://c.saavncdn.com/123/art_150x150.jpg")
        )
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abc/500x500-000000-80-0-0.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                "http://e-cdns-images.dzcdn.net/images/cover/abc/250x250-000000-80-0-0.jpg"
            )
        )
    }

    @Test
    fun `TrackArtworkInterceptor clamps oversized hero and card requests via chain withSize without mutating request sizeResolver`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val interceptor = com.anuj.obsidian.data.local.TrackArtworkInterceptor(context)

        val heroTrack = DownloadedTrack(
            id = 5501L,
            title = "This Is It",
            artist = "Michael Jackson",
            album = "This Is It",
            durationSeconds = 295,
            albumArtUrl = "http://is1-ssl.mzstatic.com/image/thumb/Music/v4/cover/100x100bb.jpg",
            localFilePath = ""
        )

        val initialRequest = coil.request.ImageRequest.Builder(context)
            .data(heroTrack)
            .size(1024, 1024)
            .memoryCacheKey("hero_art_5501_0_0_1024")
            .build()

        var proceededRequest: coil.request.ImageRequest? = null
        var recordedChainSize: coil.size.Size? = null

        val terminalInterceptor = coil.intercept.Interceptor { chain ->
            proceededRequest = chain.request
            recordedChainSize = chain.size
            val drawable = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE)
            coil.request.SuccessResult(
                drawable = drawable,
                request = chain.request,
                dataSource = coil.decode.DataSource.MEMORY
            )
        }

        val imageLoader = coil.ImageLoader.Builder(context)
            .components {
                add(interceptor)
                add(terminalInterceptor)
            }
            .build()

        val result = imageLoader.execute(initialRequest)
        assertTrue(result is coil.request.SuccessResult)
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/cover/600x600bb.jpg",
            proceededRequest?.data
        )
        assertNotNull(recordedChainSize)
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `MediaNotificationManager upgrades pinned fallback artwork when real artwork arrives`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val track = DownloadedTrack(
            id = 9941L,
            title = "Upgrade Artwork Track",
            artist = "Obsidian Artist",
            album = "Obsidian Album",
            durationSeconds = 200,
            localFilePath = ""
        )
        val fallbackBmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.DKGRAY)
        }
        val realBmp = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
        }
        try {
            val playerManager = ObsidianApplication.playerManager
            playerManager.playPlaylist(listOf(track), startIndex = 0, isShuffle = false)
            // playPlaylist commits the active track asynchronously on the paused Robolectric
            // main looper, and artwork for a track that is not active yet is intentionally
            // dropped. Advance the looper clock (delayed continuations never run from
            // Thread.sleep) until the track is committed.
            val mainLooper = android.os.Looper.getMainLooper()
            var waitedMs = 0L
            while (playerManager.getCurrentTrack()?.id != track.id && waitedMs < 5_000L) {
                org.robolectric.Shadows.shadowOf(mainLooper).idleFor(java.time.Duration.ofMillis(25))
                waitedMs += 25L
            }
            service.onTrackArtworkLoaded(track, fallbackBmp, isFallback = true)
            ShadowLooper.idleMainLooper()
            assertTrue("Track must initially be marked as fallback", service.isTrackPinnedFallback(track))

            // Populate memory cache with real 384px bitmap and trigger notification rebuild
            val memKey = FastAlbumArtHelper.buildTrackCacheKey(track, "384")
            FastAlbumArtHelper.putMemoryCachedBitmap(memKey, realBmp)
            val liveSession = getLiveMediaSession(service)
            val provider = MediaNotificationManager(service)
            provider.buildNotification(liveSession)
            ShadowLooper.idleMainLooper()

            assertFalse("Track must upgrade from fallback to real artwork", service.isTrackPinnedFallback(track))
            assertEquals(realBmp.width, provider.getCurrentArtworkBitmap(track)?.width)
            provider.release()
        } finally {
            ObsidianApplication.playerManager.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `Immutable category models precompute aggregates cleanly`() {
        val tracks = listOf(
            DownloadedTrack(
                id = 1L,
                title = "Alpha",
                artist = "A",
                album = "LP",
                durationSeconds = 120,
                fileSizeMb = 25.5f,
                bitDepth = "24-bit",
                sampleRate = "96kHz"
            ),
            DownloadedTrack(
                id = 2L,
                title = "Beta",
                artist = "A",
                album = "LP",
                durationSeconds = 180,
                fileSizeMb = 14.5f,
                bitDepth = "16-bit",
                sampleRate = "44.1kHz"
            )
        )

        val album = AlbumInfo(
            title = "LP",
            artist = "A",
            coverArtUrl = "",
            year = "2026",
            tracks = tracks
        )
        assertEquals(300, album.totalDurationSeconds)
        assertEquals(40.0f, album.totalSizeMb, 0.01f)
        assertTrue(album.isLossless)

        val artist = ArtistInfo(name = "A", albumCount = 1, tracks = tracks)
        assertEquals(300, artist.totalDurationSeconds)
        assertTrue(artist.isLossless)

        val genre = GenreInfo(name = "Electronic", tracks = tracks)
        assertEquals(300, genre.totalDurationSeconds)
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `Notification album art embeds JPEG bytes and decodes ARGB_8888 bitmap for platform MediaSession`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val sampleTrack = DownloadedTrack(
            id = 919L,
            title = "Lossless Velvet",
            artist = "Anuj Studio",
            album = "Obsidian Master",
            durationSeconds = 240,
            localFilePath = ""
        )
        val artBmp = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.CYAN)
        }
        try {
            val cacheKey = FastAlbumArtHelper.buildTrackCacheKey(sampleTrack, "384")
            FastAlbumArtHelper.putMemoryCachedBitmap(cacheKey, artBmp)
            ObsidianApplication.playerManager.playPlaylist(listOf(sampleTrack), startIndex = 0, isShuffle = false)

            // Trigger service update + allow IO JPEG encoding & main-looper MediaSession push to complete
            ObsidianPlaybackService.updateNotification()
            val deadline = System.currentTimeMillis() + 3000L
            var liveMeta = service.buildLiveSessionMediaMetadata(sampleTrack)
            while ((liveMeta.artworkData == null || liveMeta.artworkData!!.isEmpty()) && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
                liveMeta = service.buildLiveSessionMediaMetadata(sampleTrack)
            }
            ShadowLooper.idleMainLooper()

            assertNotNull("Live MediaMetadata must embed JPEG artworkData", liveMeta.artworkData)
            assertTrue("Embedded artworkData must be non-empty", liveMeta.artworkData!!.isNotEmpty())

            // Verify ObsidianBitmapLoader decodes ARGB_8888 safely from embedded metadata
            val loader = service.createBitmapLoader()
            val decoded = loader.loadBitmapFromMetadata(liveMeta)?.get()
            assertNotNull("ObsidianBitmapLoader must decode embedded artworkData", decoded)
            assertFalse("Decoded bitmap must not be recycled", decoded!!.isRecycled)
            assertEquals(android.graphics.Bitmap.Config.ARGB_8888, decoded.config)

            // Verify live Media3 MediaSessionLegacyStub (which feeds OriginOS 6 / Android 13-16 SystemUI)
            // populates PlaybackStateCompat.customActions AND MediaMetadataCompat artwork bitmap!
            val liveSession = getLiveMediaSession(service)
            val implField = MediaSession::class.java.getDeclaredField("impl").apply { isAccessible = true }
            val sessionImpl = implField.get(liveSession)!!
            var cls: Class<*>? = sessionImpl.javaClass
            var legacyStubField: java.lang.reflect.Field? = null
            while (cls != null && legacyStubField == null) {
                legacyStubField = runCatching { cls!!.getDeclaredField("sessionLegacyStub") }.getOrNull()
                cls = cls.superclass
            }
            val legacyStub = legacyStubField!!.apply { isAccessible = true }.get(sessionImpl)!!
            val getSessionCompat = legacyStub.javaClass.getDeclaredMethod("getSessionCompat").apply { isAccessible = true }
            val sessionCompat = getSessionCompat.invoke(legacyStub)!!
            val getController = sessionCompat.javaClass.getMethod("getController")
            val compatController = getController.invoke(sessionCompat)!!

            val getPlaybackState = compatController.javaClass.getMethod("getPlaybackState")
            val compatState = getPlaybackState.invoke(compatController)
            assertNotNull("MediaSessionLegacyStub must publish PlaybackStateCompat for OriginOS 6", compatState)

            val getCustomActions = compatState!!.javaClass.getMethod("getCustomActions")
            @Suppress("UNCHECKED_CAST")
            val customActions = (getCustomActions.invoke(compatState) as? List<Any>).orEmpty()
            val customActionIds = customActions.map { actionObj ->
                actionObj.javaClass.getMethod("getAction").invoke(actionObj) as String
            }
            val customActionIcons = customActions.map { actionObj ->
                actionObj.javaClass.getMethod("getIcon").invoke(actionObj) as Int
            }
            assertTrue(
                "MediaSessionLegacyStub PlaybackStateCompat must expose ACTION_SHUFFLE for OriginOS 6 (actual: $customActionIds)",
                customActionIds.contains(ObsidianPlaybackService.ACTION_SHUFFLE)
            )
            assertTrue(
                "MediaSessionLegacyStub PlaybackStateCompat must expose ACTION_CLOSE_NOTIFICATION for OriginOS 6 (actual: $customActionIds)",
                customActionIds.contains(ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION)
            )
            assertTrue(
                "Every OriginOS 6 custom action must carry a valid drawable icon resId (actual: $customActionIcons)",
                customActionIcons.all { it != 0 }
            )

            val sessionImplField = sessionCompat.javaClass.getDeclaredField("impl").apply { isAccessible = true }
            val compatSessionImpl = sessionImplField.get(sessionCompat)!!
            var metaCls: Class<*>? = compatSessionImpl.javaClass
            var metadataField: java.lang.reflect.Field? = null
            while (metaCls != null && metadataField == null) {
                metadataField = runCatching { metaCls!!.getDeclaredField("metadata") }.getOrNull()
                    ?: runCatching { metaCls!!.getDeclaredField("mMetadata") }.getOrNull()
                metaCls = metaCls.superclass
            }
            val compatMeta = metadataField!!.apply { isAccessible = true }.get(compatSessionImpl)
            assertNotNull("MediaSessionLegacyStub must publish MediaMetadataCompat to platform MediaSession", compatMeta)
            val getString = compatMeta!!.javaClass.getDeclaredMethod("getString", String::class.java).apply { isAccessible = true }
            assertEquals("Lossless Velvet", getString.invoke(compatMeta, "android.media.metadata.TITLE"))
            val getBitmap = compatMeta.javaClass.getDeclaredMethod("getBitmap", String::class.java).apply { isAccessible = true }
            val albumArtBmp = (getBitmap.invoke(compatMeta, "android.media.metadata.ALBUM_ART")
                ?: getBitmap.invoke(compatMeta, "android.media.metadata.ART")) as? android.graphics.Bitmap
            assertNotNull(
                "MediaSessionLegacyStub MediaMetadataCompat must publish decoded ALBUM_ART bitmap for notification shade",
                albumArtBmp
            )
            assertFalse("Published notification album art bitmap must not be recycled", albumArtBmp!!.isRecycled)
        } finally {
            ObsidianApplication.playerManager.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `AudioPlayerManager keeps ExoPlayer internal shuffleModeEnabled false so ShuffleManager is single source of truth`() {
        val tracks = listOf(
            DownloadedTrack(id = 1001L, title = "One", artist = "A", album = "X", durationSeconds = 180, localFilePath = ""),
            DownloadedTrack(id = 1002L, title = "Two", artist = "B", album = "Y", durationSeconds = 190, localFilePath = ""),
            DownloadedTrack(id = 1003L, title = "Three", artist = "C", album = "Z", durationSeconds = 200, localFilePath = "")
        )
        val pm = ObsidianApplication.playerManager
        try {
            pm.playPlaylist(tracks, startIndex = 0, isShuffle = true)
            ShadowLooper.idleMainLooper()
            assertTrue("ShuffleManager logical shuffle must be enabled", pm.isShuffleEnabled())
            assertFalse(
                "ExoPlayer internal shuffleModeEnabled must stay false to prevent double-shuffle glitches",
                pm.exoPlayer.shuffleModeEnabled
            )

            pm.setShuffleEnabled(false)
            ShadowLooper.idleMainLooper()
            assertFalse("ShuffleManager logical shuffle must be disabled", pm.isShuffleEnabled())
            assertFalse("ExoPlayer internal shuffleModeEnabled must stay false", pm.exoPlayer.shuffleModeEnabled)

            pm.setShuffleEnabled(true)
            ShadowLooper.idleMainLooper()
            assertTrue("ShuffleManager logical shuffle must be re-enabled", pm.isShuffleEnabled())
            assertFalse("ExoPlayer internal shuffleModeEnabled must stay false after re-enabling shuffle", pm.exoPlayer.shuffleModeEnabled)
        } finally {
            pm.pause()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `ObsidianApplication onTrimMemory UI_HIDDEN preserves hot notification artwork while CRITICAL evicts cache`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val sampleTrack = DownloadedTrack(
            id = 2026L,
            title = "Keep Warm",
            artist = "Obsidian",
            album = "Cache Test",
            durationSeconds = 210,
            localFilePath = ""
        )
        val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        val key = FastAlbumArtHelper.buildTrackCacheKey(sampleTrack, "384")
        FastAlbumArtHelper.putMemoryCachedBitmap(key, bmp)

        // Minimizing app (UI_HIDDEN = 20) must NOT nuke the hot album art cache
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertNotNull(
            "TRIM_MEMORY_UI_HIDDEN must keep active notification artwork warm in RAM",
            FastAlbumArtHelper.getMemoryCachedBitmap(key)
        )

        // Severe critical memory pressure MUST evict the full RAM cache
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(
            "TRIM_MEMORY_RUNNING_CRITICAL must clear RAM artwork cache",
            null,
            FastAlbumArtHelper.getMemoryCachedBitmap(key)
        )
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `Synced lyrics ticking in notification preserves album art even after LRU cache eviction`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val lyricTrack = DownloadedTrack(
            id = 4410L,
            title = "Midnight Velvet",
            artist = "Anuj Studio",
            album = "Synced Master",
            durationSeconds = 200,
            localFilePath = "",
            lyrics = "[00:05.00]First synced line glowing\n[00:12.00]Second synced line flowing"
        )
        val artBmp = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.MAGENTA)
        }
        try {
            val cacheKey = FastAlbumArtHelper.buildTrackCacheKey(lyricTrack, "384")
            FastAlbumArtHelper.putMemoryCachedBitmap(cacheKey, artBmp)
            ObsidianApplication.playerManager.playPlaylist(listOf(lyricTrack), startIndex = 0, isShuffle = false)
            service.onTrackArtworkLoaded(lyricTrack, artBmp, isFallback = false)

            // Wait for initial artwork pin & JPEG bytes
            ObsidianPlaybackService.updateNotification()
            ShadowLooper.idleMainLooper()
            val metaBefore = service.buildLiveSessionMediaMetadata(lyricTrack)
            assertNotNull("Artwork bytes must be embedded before lyrics start", metaBefore.artworkData)

            // Simulate user scrolling library and evicting FastAlbumArtHelper LRU memory cache
            FastAlbumArtHelper.trimMemoryCache(evictAll = true)

            // Advance playback position into synced lyric line 1 (6500ms) and trigger live lyric tick
            val pm = ObsidianApplication.playerManager
            pm.seekTo(6.5f, isScrubbing = false)
            service.handleProgressTick(6_500L)
            ShadowLooper.idleMainLooper()

            val metaDuringLyric1 = service.buildLiveSessionMediaMetadata(lyricTrack)
            assertTrue(
                "Subtitle must show active synced lyric line (actual: ${metaDuringLyric1.artist})",
                metaDuringLyric1.artist?.toString()?.contains("First synced line glowing") == true
            )
            assertNotNull(
                "Album art JPEG bytes MUST remain embedded when lyrics start showing",
                metaDuringLyric1.artworkData
            )
            assertTrue(metaDuringLyric1.artworkData!!.isNotEmpty())

            // Verify ObsidianBitmapLoader completes SYNCHRONOUSLY (isDone == true) so Media3 never wipes art
            val loaderFuture = service.createBitmapLoader().loadBitmapFromMetadata(metaDuringLyric1)
            assertNotNull(loaderFuture)
            assertTrue("BitmapLoader must complete synchronously on lyric tick to avoid blank-art frame", loaderFuture!!.isDone)
            val decodedBmp = loaderFuture.get()
            assertNotNull("Decoded notification art must remain non-null during synced lyrics", decodedBmp)
            assertFalse("Decoded notification art must not be recycled", decodedBmp.isRecycled)

            // Verify MediaNotificationManager keeps largeIcon populated during lyric updates
            val liveSession = getLiveMediaSession(service)
            val providerField = ObsidianPlaybackService::class.java.getDeclaredField("notificationProvider").apply {
                isAccessible = true
            }
            val provider = providerField.get(service) as MediaNotificationManager
            val notif = provider.buildNotification(liveSession).notification
            assertNotNull("Notification largeIcon must remain non-null when lyrics display", notif.getLargeIcon())
        } finally {
            ObsidianApplication.playerManager.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `Notification foreground state recovers cleanly after dismissNotificationAndPause when playback resumes`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val sampleTrack = DownloadedTrack(
            id = 5520L,
            title = "Recovery Anthem",
            artist = "Obsidian Lab",
            album = "Resilience",
            durationSeconds = 180,
            localFilePath = ""
        )
        try {
            // Start via onStartCommand (simulates startForegroundService)
            service.onStartCommand(android.content.Intent(service, ObsidianPlaybackService::class.java), 0, 1)
            ShadowLooper.idleMainLooper()
            assertTrue("Service notification must be active after start", ObsidianPlaybackService.isServiceNotificationActive())

            // Simulate user dismissing notification while service remains bound in memory
            service.dismissNotificationAndPause()
            ShadowLooper.idleMainLooper()
            assertFalse(
                "Dismissed notification must report inactive so ensureServiceStarted re-promotes foreground",
                ObsidianPlaybackService.isServiceNotificationActive()
            )

            // Resume playback: service must re-promote notification cleanly
            ObsidianApplication.playerManager.playPlaylist(listOf(sampleTrack), startIndex = 0, isShuffle = false)
            ObsidianPlaybackService.updateNotification()
            ShadowLooper.idleMainLooper()
            assertTrue(
                "Notification must re-promote to active foreground when playback starts after dismissal",
                ObsidianPlaybackService.isServiceNotificationActive()
            )
        } finally {
            ObsidianApplication.playerManager.pause()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `Infinity Autoplay toggles cleanly without clobbering into Repeat All and populates offline similar tracks`() {
        val pm = ObsidianApplication.playerManager
        val trackA = DownloadedTrack(id = 7001L, title = "Starboy", artist = "The Weeknd", album = "Starboy", genre = "Pop", durationSeconds = 230, localFilePath = "")
        val trackB = DownloadedTrack(id = 7002L, title = "Blinding Lights", artist = "The Weeknd", album = "After Hours", genre = "Pop", durationSeconds = 200, localFilePath = "")
        val trackC = DownloadedTrack(id = 7003L, title = "Midnight City", artist = "M83", album = "Hurry Up", genre = "Synthwave", durationSeconds = 244, localFilePath = "")
        try {
            pm.setAllLibraryTracks(listOf(trackA, trackB, trackC))
            pm.setNextRecommendedTrackProvider { seed ->
                if (seed?.id == trackA.id) trackB else trackC
            }
            // Start playing a 1-song context
            pm.playPlaylist(listOf(trackA), startIndex = 0, isShuffle = false, autoPlay = false)
            ShadowLooper.idleMainLooper()

            // Enable Infinity Autoplay (∞)
            pm.setAutoplayMode(com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY)
            assertEquals(
                "Infinity Autoplay must stay AUTOPLAY_LIBRARY and never clobber into REPEAT_ALL",
                com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY,
                pm.getAutoplayMode()
            )
            assertEquals(
                "Infinity Autoplay must use REPEAT_MODE_OFF so end-of-queue triggers similar recommendations",
                Player.REPEAT_MODE_OFF,
                pm.getRepeatMode()
            )
            val upcomingOn = pm.getUpcomingQueueEntries()
            assertTrue("Infinity Autoplay must populate similar offline upcoming songs", upcomingOn.isNotEmpty())
            assertEquals("First Infinity Autoplay pick must come from RecommendationEngine provider", trackB.id, upcomingOn.first().track.id)

            // Disable Infinity Autoplay (∞ OFF -> STOP_AFTER_TRACK)
            pm.setAutoplayMode(com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK)
            assertEquals(com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK, pm.getAutoplayMode())
            val upcomingOff = pm.getUpcomingQueueEntries()
            assertTrue("With Infinity Autoplay OFF and 1-song context, upcoming must be empty", upcomingOff.isEmpty())

            // Switching to Repeat All / Repeat One stays independent and persists across playPlaylist
            pm.setAutoplayMode(com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL)
            assertEquals(com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL, pm.getAutoplayMode())
            assertEquals(Player.REPEAT_MODE_ALL, pm.getRepeatMode())
            pm.playPlaylist(listOf(trackA, trackB), startIndex = 0, isShuffle = false, autoPlay = false)
            assertEquals("playPlaylist must preserve active Repeat All mode", com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL, pm.getAutoplayMode())
        } finally {
            pm.setNextRecommendedTrackProvider(null)
            pm.setAutoplayMode(com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY)
            pm.pause()
            ShadowLooper.idleMainLooper()
        }
    }
}

