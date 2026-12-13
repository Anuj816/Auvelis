package com.anuj.obsidian

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.player.MediaNotificationManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class NotificationLyricsOptimizationTest {

    private fun syncedTrack(
        id: Long = 777L,
        lyrics: String = "[00:05.00]First line awakens\n[00:12.00]Second line echoes\n[00:25.00]After instrumental solo"
    ) = DownloadedTrack(
        id = id,
        title = "Obsidian Echo",
        artist = "Kairo Synth",
        album = "Nocturne",
        durationSeconds = 180,
        format = "FLAC",
        lyrics = lyrics
    )

    @Test
    fun `resolveNotificationSubtitle handles intro, synced lines, instrumental breaks, and plain lyrics`() {
        val track = syncedTrack()

        // Before first timestamp -> tag subtitle
        assertEquals(
            "Kairo Synth • Nocturne",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 2_000L, liveLyricsEnabled = true)
        )

        // Active first line
        assertEquals(
            "♪ First line awakens",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 6_000L, liveLyricsEnabled = true)
        )

        // Second line starts at 12_000ms (8_000ms duration -> endMs = 20_000ms; +2500ms grace = 22_500ms)
        assertEquals(
            "♪ Second line echoes",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 15_000L, liveLyricsEnabled = true)
        )

        // Long instrumental break at 23_000ms (> endMs + 2500ms grace and < 25_000ms third line)
        assertEquals(
            "Kairo Synth • Nocturne",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 23_000L, liveLyricsEnabled = true)
        )

        // Third line resumes after instrumental break
        assertEquals(
            "♪ After instrumental solo",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 26_000L, liveLyricsEnabled = true)
        )

        // Toggle off -> tag subtitle
        assertEquals(
            "Kairo Synth • Nocturne",
            MediaNotificationManager.resolveNotificationSubtitle(track, positionMs = 26_000L, liveLyricsEnabled = false)
        )

        // Plain unsynced lyrics sanitize newlines cleanly
        val plain = syncedTrack(lyrics = "First line\nSecond line")
        assertEquals(
            "♪ First line",
            MediaNotificationManager.resolveNotificationSubtitle(plain, positionMs = 10_000L, liveLyricsEnabled = true)
        )
    }

    private fun getSessionFromService(service: ObsidianPlaybackService): androidx.media3.session.MediaSession {
        val field = ObsidianPlaybackService::class.java.getDeclaredField("mediaSession").apply {
            isAccessible = true
        }
        return field.get(service) as androidx.media3.session.MediaSession
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `notification lyrics unfreeze after late async lyric injection and respond to offset nudges`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val session = getSessionFromService(service)
        val pm = ObsidianApplication.playerManager
        val initialBlankTrack = syncedTrack(id = 888L, lyrics = "")
        val notificationManager = MediaNotificationManager(context)
        try {
            KaraokeEnhancerAndCardExporter.setTrackOffsetMs(context, 888L, 0L)
            ObsidianApplication.repository.persistLiveLyricsInNotification(true)
            pm.playPlaylist(listOf(initialBlankTrack), startIndex = 0, isShuffle = false)

            // 1. Initial notification build when track has blank lyrics caches 0..Long.MAX_VALUE window
            notificationManager.buildNotification(session)
            // Repeating within blank-lyric state is O(1) false (no redundant rebuild)
            assertFalse(notificationManager.hasNotificationDisplayChanged(2_000L))

            // 2. Late async lyrics arrive mid-song -> previously froze permanently at 0..Long.MAX_VALUE
            val lrc = "[00:05.00]Async chorus arrives\n[00:10.00]Next lyric line flows"
            pm.updateTrackLyrics(888L, lrc, initialBlankTrack.title, initialBlankTrack.artist)

            // Must detect change at 6_000ms and rebuild cleanly
            assertTrue(notificationManager.hasNotificationDisplayChanged(6_000L))
            pm.seekTo(6f, isScrubbing = true)
            val line1Extras = notificationManager.buildNotification(session).notification.extras
            assertTrue(
                line1Extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
                    ?.contains("Async chorus arrives") == true
            )

            // Advancing to next lyric line returns true (and toggling 11_500ms within 10s+ stays cached)
            assertTrue(notificationManager.hasNotificationDisplayChanged(11_000L))
            pm.seekTo(11.5f, isScrubbing = true)
            notificationManager.buildNotification(session)
            assertFalse(notificationManager.hasNotificationDisplayChanged(11_500L))

            // 3. Changing offset shifts active lyric window immediately
            KaraokeEnhancerAndCardExporter.setTrackOffsetMs(context, 888L, -6_000L)
            assertTrue(notificationManager.hasNotificationDisplayChanged(11_500L))
            notificationManager.buildNotification(session)

            // 4. Setting toggle off invalidates fast path immediately
            ObsidianApplication.repository.persistLiveLyricsInNotification(false)
            assertTrue(notificationManager.hasNotificationDisplayChanged(11_500L))
            notificationManager.buildNotification(session)
            assertFalse(notificationManager.hasNotificationDisplayChanged(12_000L))

            // Restore clean default
            ObsidianApplication.repository.persistLiveLyricsInNotification(true)
            KaraokeEnhancerAndCardExporter.setTrackOffsetMs(context, 888L, 0L)
        } finally {
            notificationManager.release()
            pm.stopPlayback()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `ObsidianPlaybackService exposes live lyrics on artist, subtitle, and displaySubtitle MediaMetadata`() {
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val track = syncedTrack(id = 999L, lyrics = "[00:00.00]Live SystemUI lyric\n[00:10.00]Second stanza")
        try {
            ObsidianApplication.repository.persistLiveLyricsInNotification(true)
            ObsidianApplication.playerManager.playPlaylist(listOf(track), startIndex = 0, isShuffle = false)

            val meta = service.buildLiveSessionMediaMetadata(track)
            assertEquals("Obsidian Echo", meta.title?.toString())
            assertEquals("Obsidian Echo", meta.displayTitle?.toString())
            assertEquals("♪ Live SystemUI lyric", meta.artist?.toString())
            assertEquals("♪ Live SystemUI lyric", meta.subtitle?.toString())
        } finally {
            ObsidianApplication.playerManager.stopPlayback()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
