package com.anuj.obsidian

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.os.TransactionTooLargeException
import android.view.View
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.player.ObsidianExpandedWidgetProvider
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.player.ObsidianWidgetProvider
import com.anuj.obsidian.ui.player.SafeArtworkBitmapHelper
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetRegressionTest {

    private lateinit var context: Context
    private lateinit var appWidgetManager: AppWidgetManager

    private fun sampleTrack(
        id: Long = 101L,
        title: String = "Midnight Signal",
        artist: String = "Bicep",
        album: String = "Isles",
        durationSec: Int = 240,
        format: String = "FLAC",
        sampleRate: String = "96 kHz",
        isFavorite: Boolean = true,
        lyrics: String = "",
        localFilePath: String = "/storage/emulated/0/Music/track_$id.flac"
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSec,
        format = format,
        sampleRate = sampleRate,
        isFavorite = isFavorite,
        lyrics = lyrics,
        localFilePath = localFilePath
    )

    private fun waitForWidgetCondition(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25L)
        }
    }

    private fun settleInitialWidgetCreation() {
        waitForWidgetCondition(timeoutMs = 1_500L) {
            ObsidianWidgetProvider.lastPublishedSnapshot != null
        }
        Thread.sleep(50L)
    }

    private fun settleWidgetAsyncWork(timeoutMs: Long = 5_000L) {
        ShadowLooper.idleMainLooper()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val children = ObsidianWidgetProvider.widgetIoScope.coroutineContext[Job]?.children?.toList().orEmpty()
            if (children.none { !it.isCompleted }) break
            ShadowLooper.idleMainLooper()
            Thread.sleep(25L)
        }
        ShadowLooper.idleMainLooper()
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        appWidgetManager = AppWidgetManager.getInstance(context)
        ObsidianWidgetProvider.resetWidgetTrackingStateForTest()
        ObsidianWidgetProvider.partialUpdateDispatcher = { mgr, id, rv ->
            val existing = shadowOf(mgr).getViewFor(id)
            if (existing != null) {
                rv.reapply(context, existing)
            } else {
                mgr.updateAppWidget(id, rv)
            }
        }
    }

    @org.junit.After
    fun tearDown() {
        ObsidianWidgetProvider.partialUpdateDispatcher = { mgr, id, rv ->
            mgr.partiallyUpdateAppWidget(id, rv)
        }
    }

    @Test
    fun `01 throttled progress updates while playing advance progress and keep chronometer synced`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val track = sampleTrack(id = 1L, durationSec = 200)
        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = track.title,
            artist = track.artist,
            isPlaying = true,
            art = null,
            subtitleOverride = com.anuj.obsidian.ui.player.MediaNotificationManager.formatTagSubtitle(track),
            positionMs = 10_000L,
            durationMs = 200_000L,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(track),
            trackIdOverride = track.id
        )

        waitForWidgetCondition {
            val view = shadowMgr.getViewFor(expandedId)
            view?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 10
        }
        settleWidgetAsyncWork()

        // Sub-throttle tick (e.g. +1s elapsed) should NOT push a redundant Binder update
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 11_000L,
            durationMs = 200_000L,
            isPlaying = true,
            force = false
        )
        assertEquals(10_000L, ObsidianWidgetProvider.lastWidgetPositionMs)

        // Advance virtual SystemClock past WIDGET_PROGRESS_THROTTLE_MS (4s) -> periodic update must fire
        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + ObsidianWidgetProvider.WIDGET_PROGRESS_THROTTLE_MS + 250L)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 45_000L,
            durationMs = 200_000L,
            isPlaying = true,
            force = false
        )

        waitForWidgetCondition {
            val expView = shadowMgr.getViewFor(expandedId)
            val cmpView = shadowMgr.getViewFor(compactId)
            expView?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 45 &&
                cmpView?.findViewById<ProgressBar>(R.id.widget_progress)?.progress == 45
        }

        val compactView = shadowMgr.getViewFor(compactId)
        val expandedView = shadowMgr.getViewFor(expandedId)
        assertEquals(45, compactView.findViewById<ProgressBar>(R.id.widget_progress).progress)
        assertEquals(200, compactView.findViewById<ProgressBar>(R.id.widget_progress).max)
        assertEquals(45, expandedView.findViewById<ProgressBar>(R.id.widget_expanded_progress).progress)
        assertEquals("3:20", expandedView.findViewById<TextView>(R.id.widget_expanded_dur).text.toString())
        val chronometer = expandedView.findViewById<Chronometer>(R.id.widget_expanded_pos)
        assertNotNull(chronometer)
    }

    @Test
    fun `02 immediate progress reset on seek completion and duration discovery`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val track = sampleTrack(id = 2L, durationSec = 180)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 30_000L,
            durationMs = 180_000L,
            isPlaying = true,
            force = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 30
        }

        // Immediate seek jump to 120s (force = true) must update immediately without waiting for throttle
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 120_000L,
            durationMs = 180_000L,
            isPlaying = true,
            force = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 120 &&
                shadowMgr.getViewFor(compactId)?.findViewById<ProgressBar>(R.id.widget_progress)?.progress == 120
        }
        assertEquals(120, shadowMgr.getViewFor(expandedId).findViewById<ProgressBar>(R.id.widget_expanded_progress).progress)

        // Duration change from 180s -> 240s (without force) must trigger immediate duration update
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 120_000L,
            durationMs = 240_000L,
            isPlaying = true,
            force = false
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.max == 240
        }
        assertEquals("4:00", shadowMgr.getViewFor(expandedId).findViewById<TextView>(R.id.widget_expanded_dur).text.toString())

        // Playback completion reset to 0s paused
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 0L,
            durationMs = 240_000L,
            isPlaying = false,
            force = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 0
        }
        assertEquals(0, shadowMgr.getViewFor(compactId).findViewById<ProgressBar>(R.id.widget_progress).progress)
        assertFalse(ObsidianWidgetProvider.lastWidgetPlaying ?: true)
    }

    @Test
    fun `03 pausing playback stops periodic progress work and updates play icon and accessibility label`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val track = sampleTrack(id = 3L, durationSec = 200)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 50_000L,
            durationMs = 200_000L,
            isPlaying = true,
            force = true
        )
        waitForWidgetCondition {
            ObsidianWidgetProvider.lastAppliedPlaying == true &&
                shadowMgr.getViewFor(compactId)?.findViewById<ImageButton>(R.id.widget_btn_play)?.contentDescription ==
                    context.getString(R.string.notif_action_pause)
        }

        // Transition to paused
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 50_000L,
            durationMs = 200_000L,
            isPlaying = false,
            force = false
        )
        waitForWidgetCondition {
            ObsidianWidgetProvider.lastAppliedPlaying == false &&
                shadowMgr.getViewFor(compactId)?.findViewById<ImageButton>(R.id.widget_btn_play)?.contentDescription ==
                    context.getString(R.string.notif_action_play) &&
                shadowMgr.getViewFor(expandedId)?.findViewById<ImageButton>(R.id.widget_expanded_btn_play)?.contentDescription ==
                    context.getString(R.string.notif_action_play)
        }
        assertEquals(
            context.getString(R.string.notif_action_play),
            shadowMgr.getViewFor(expandedId).findViewById<ImageButton>(R.id.widget_expanded_btn_play).contentDescription
        )

        // Even after advancing clock by 10 seconds while paused, non-forced ticks must be ignored
        val pushTimeBefore = ObsidianWidgetProvider.lastProgressPushElapsedMs
        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + 10_000L)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 51_000L,
            durationMs = 200_000L,
            isPlaying = false,
            force = false
        )
        assertEquals(pushTimeBefore, ObsidianWidgetProvider.lastProgressPushElapsedMs)
    }

    @Test
    fun `04 zero installed widgets short-circuits periodic work cleanly`() {
        ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = false)
        val track = sampleTrack(id = 4L)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 15_000L,
            durationMs = 180_000L,
            isPlaying = true,
            force = false
        )
        assertEquals(-1L, ObsidianWidgetProvider.lastWidgetTrackId)
    }

    @Test
    fun `05 track change synchronizes both compact and expanded widgets consistently`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleWidgetAsyncWork()

        val trackA = sampleTrack(id = 10L, title = "Track Alpha", artist = "Artist A", durationSec = 180)
        val trackB = sampleTrack(id = 20L, title = "Track Beta", artist = "Artist B", durationSec = 300, format = "WAV", sampleRate = "192 kHz")

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackA.title,
            artist = trackA.artist,
            isPlaying = true,
            art = null,
            positionMs = 95_000L,
            durationMs = 180_000L,
            formatBadge = ObsidianWidgetProvider.buildFormatBadge(trackA),
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackA),
            trackIdOverride = trackA.id
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(compactId)?.findViewById<TextView>(R.id.widget_title)?.text == "Track Alpha"
        }

        // Switch to Track B at position 0
        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackB.title,
            artist = trackB.artist,
            isPlaying = true,
            art = null,
            positionMs = 0L,
            durationMs = 300_000L,
            formatBadge = ObsidianWidgetProvider.buildFormatBadge(trackB),
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackB),
            trackIdOverride = trackB.id
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(compactId)?.findViewById<TextView>(R.id.widget_title)?.text == "Track Beta" &&
                shadowMgr.getViewFor(expandedId)?.findViewById<TextView>(R.id.widget_expanded_title)?.text == "Track Beta"
        }

        val compactView = shadowMgr.getViewFor(compactId)
        val expandedView = shadowMgr.getViewFor(expandedId)
        assertEquals("Track Beta", compactView.findViewById<TextView>(R.id.widget_title).text.toString())
        assertEquals(0, compactView.findViewById<ProgressBar>(R.id.widget_progress).progress)
        assertEquals(300, compactView.findViewById<ProgressBar>(R.id.widget_progress).max)

        assertEquals("Track Beta", expandedView.findViewById<TextView>(R.id.widget_expanded_title).text.toString())
        assertEquals("WAV • 192 KHZ", expandedView.findViewById<TextView>(R.id.widget_expanded_badge).text.toString())
        assertEquals(0, expandedView.findViewById<ProgressBar>(R.id.widget_expanded_progress).progress)
        assertEquals("5:00", expandedView.findViewById<TextView>(R.id.widget_expanded_dur).text.toString())
    }

    @Test
    fun `06 stale asynchronous artwork from previous track is rejected after rapid track skip`() {
        val trackA = sampleTrack(id = 100L, title = "Old Track", artist = "Old Artist")
        val trackB = sampleTrack(id = 200L, title = "New Track", artist = "New Artist")

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackA.title,
            artist = trackA.artist,
            isPlaying = true,
            art = null,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackA),
            trackIdOverride = trackA.id
        )
        val versionA = ObsidianWidgetProvider.widgetStateVersion.get()
        assertTrue(ObsidianWidgetProvider.isArtworkCallbackStillCurrent(trackA, versionA, latestLiveTrack = trackA))

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackB.title,
            artist = trackB.artist,
            isPlaying = true,
            art = null,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackB),
            trackIdOverride = trackB.id
        )
        val versionB = ObsidianWidgetProvider.widgetStateVersion.get()
        assertTrue(versionB > versionA)

        assertFalse(ObsidianWidgetProvider.isArtworkCallbackStillCurrent(trackA, versionA, latestLiveTrack = trackB))
        assertFalse(ObsidianWidgetProvider.isArtworkCallbackStillCurrent(trackA, versionA, latestLiveTrack = null))
        assertTrue(ObsidianWidgetProvider.isArtworkCallbackStillCurrent(trackB, versionB, latestLiveTrack = trackB))
    }

    @Test
    fun `07 tracks with zero room id use full metadata identity key to prevent cross-track race`() {
        val streamTrackA = sampleTrack(id = 0L, title = "Stream Song One", artist = "Artist 1", localFilePath = "https://example.com/1.flac")
        val streamTrackB = sampleTrack(id = 0L, title = "Stream Song Two", artist = "Artist 2", localFilePath = "https://example.com/2.flac")

        val keyA = ObsidianWidgetProvider.trackIdentityKey(streamTrackA)
        val keyB = ObsidianWidgetProvider.trackIdentityKey(streamTrackB)
        assertNotEquals(keyA, keyB)

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = streamTrackB.title,
            artist = streamTrackB.artist,
            isPlaying = true,
            art = null,
            immediate = true,
            trackIdentityOverride = keyB,
            trackIdOverride = 0L
        )
        assertFalse(ObsidianWidgetProvider.isArtworkCallbackStillCurrent(streamTrackA, 1L, latestLiveTrack = streamTrackB))
    }

    @Test
    fun `08 outdated expectedVersion updateAllWidgets call cannot overwrite newer track metadata`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        settleInitialWidgetCreation()

        val trackA = sampleTrack(id = 11L, title = "Stale Song", artist = "Stale Artist")
        val trackB = sampleTrack(id = 22L, title = "Current Song", artist = "Current Artist")

        val staleVersion = ObsidianWidgetProvider.widgetStateVersion.incrementAndGet()
        val newerVersion = ObsidianWidgetProvider.widgetStateVersion.incrementAndGet()

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackB.title,
            artist = trackB.artist,
            isPlaying = true,
            art = null,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackB),
            trackIdOverride = trackB.id,
            expectedVersion = newerVersion
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(compactId)?.findViewById<TextView>(R.id.widget_title)?.text == "Current Song"
        }

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = trackA.title,
            artist = trackA.artist,
            isPlaying = false,
            art = null,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(trackA),
            trackIdOverride = trackA.id,
            expectedVersion = staleVersion
        )

        assertEquals("Current Song", ObsidianWidgetProvider.lastPublishedSnapshot?.title)
        assertEquals(true, ObsidianWidgetProvider.lastWidgetPlaying)
        assertEquals("Current Song", shadowMgr.getViewFor(compactId).findViewById<TextView>(R.id.widget_title).text.toString())
    }

    @Test
    fun `09 widget broadcast allowlist and provider lifecycle callbacks work on both compact and expanded providers`() {
        val compactProvider = ObsidianWidgetProvider()
        val expandedProvider = ObsidianExpandedWidgetProvider()

        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE))
        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_ENABLED))
        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_DISABLED))
        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_DELETED))
        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED))
        assertTrue(ObsidianWidgetProvider.isAllowedWidgetAction(AppWidgetManager.ACTION_APPWIDGET_RESTORED))
        assertFalse(ObsidianWidgetProvider.isAllowedWidgetAction("com.anuj.obsidian.SPOOFED_ACTION"))

        compactProvider.onReceive(context, Intent("com.anuj.obsidian.SPOOFED_ACTION"))
        expandedProvider.onReceive(context, Intent("com.anuj.obsidian.SPOOFED_ACTION"))

        compactProvider.onEnabled(context)
        expandedProvider.onEnabled(context)
        compactProvider.onDeleted(context, intArrayOf(1))
        expandedProvider.onDeleted(context, intArrayOf(2))
        compactProvider.onDisabled(context)
        expandedProvider.onDisabled(context)
    }

    @Test
    fun `10 all transport PendingIntents use distinct request codes and FLAG_IMMUTABLE`() {
        val compactPlay = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_PLAY_PAUSE, 201)
        val compactPrev = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_PREVIOUS, 202)
        val compactNext = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_NEXT, 203)
        val expandedShuffle = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_SHUFFLE, 301)
        val expandedPrev = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_PREVIOUS, 302)
        val expandedPlay = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_PLAY_PAUSE, 303)
        val expandedNext = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_NEXT, 304)
        val expandedFav = ObsidianWidgetProvider.getServicePendingIntent(context, ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE, 305)

        val allIntents = listOf(
            compactPlay, compactPrev, compactNext,
            expandedShuffle, expandedPrev, expandedPlay, expandedNext, expandedFav
        )
        assertEquals(8, allIntents.distinct().size)

        val shadowPlay = shadowOf(compactPlay)
        assertEquals(ObsidianPlaybackService.ACTION_PLAY_PAUSE, shadowPlay.savedIntent.action)
        assertTrue((shadowPlay.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertTrue((shadowPlay.flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0)
    }

    @Test
    fun `11 responsive widget sizing hides artwork on narrow widths and hides badge on short heights`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleWidgetAsyncWork()

        appWidgetManager.updateAppWidgetOptions(compactId, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        })
        appWidgetManager.updateAppWidgetOptions(expandedId, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 150)
        })
        settleWidgetAsyncWork()

        ObsidianWidgetProvider.updateCompactWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = compactId,
            art = null,
            subtitle = "Artist",
            title = "Title",
            isPlaying = true,
            posSec = 10,
            maxSec = 100
        )
        ObsidianWidgetProvider.updateExpandedWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = expandedId,
            art = null,
            title = "Title",
            subtitle = "Artist",
            badge = "FLAC • 96 KHZ",
            isPlaying = true,
            isShuffle = true,
            isFavorite = true,
            posSec = 10,
            maxSec = 100
        )
        assertEquals(View.VISIBLE, shadowMgr.getViewFor(compactId).findViewById<ImageView>(R.id.widget_art).visibility)
        assertEquals(View.VISIBLE, shadowMgr.getViewFor(expandedId).findViewById<ImageView>(R.id.widget_expanded_art).visibility)
        assertEquals(View.VISIBLE, shadowMgr.getViewFor(expandedId).findViewById<TextView>(R.id.widget_expanded_badge).visibility)

        appWidgetManager.updateAppWidgetOptions(compactId, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 185)
        })
        appWidgetManager.updateAppWidgetOptions(expandedId, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 185)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 115)
        })
        settleWidgetAsyncWork()

        ObsidianWidgetProvider.updateCompactWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = compactId,
            art = null,
            subtitle = "Artist",
            title = "Title",
            isPlaying = true,
            posSec = 10,
            maxSec = 100
        )
        ObsidianWidgetProvider.updateExpandedWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = expandedId,
            art = null,
            title = "Title",
            subtitle = "Artist",
            badge = "FLAC • 96 KHZ",
            isPlaying = true,
            isShuffle = false,
            isFavorite = false,
            posSec = 10,
            maxSec = 100
        )
        assertEquals(View.GONE, shadowMgr.getViewFor(compactId).findViewById<ImageView>(R.id.widget_art).visibility)
        assertEquals(View.GONE, shadowMgr.getViewFor(expandedId).findViewById<ImageView>(R.id.widget_expanded_art).visibility)
        assertEquals(View.GONE, shadowMgr.getViewFor(expandedId).findViewById<TextView>(R.id.widget_expanded_badge).visibility)
    }

    @Test
    fun `12 SafeArtworkBitmapHelper bounds oversized artwork and pushRemoteViewsSafely recovers from TransactionTooLargeException`() {
        val huge = Bitmap.createBitmap(1600, 1200, Bitmap.Config.RGB_565)
        val bounded = SafeArtworkBitmapHelper.ensureBoundedArgb8888(
            source = huge,
            maxDimPx = SafeArtworkBitmapHelper.MAX_WIDGET_ART_PX
        )
        assertNotNull(bounded)
        assertEquals(Bitmap.Config.ARGB_8888, bounded!!.config)
        assertEquals(256, bounded.width)
        assertEquals(192, bounded.height)

        var callCount = 0
        val views = RemoteViews(context.packageName, R.layout.widget_obsidian).apply {
            setTextViewText(R.id.widget_title, "Fallback Retry Track")
            setImageViewBitmap(R.id.widget_art, bounded)
        }
        ObsidianWidgetProvider.pushRemoteViewsSafely(
            appWidgetManager = appWidgetManager,
            appWidgetId = 99,
            views = views,
            artViewId = R.id.widget_art,
            hasBitmapArt = true,
            updateWidgetAction = { _, _ ->
                callCount++
                if (callCount == 1) {
                    throw RuntimeException(TransactionTooLargeException("Simulated Binder payload overflow"))
                }
            }
        )
        assertEquals(2, callCount)
        val parent = FrameLayout(context)
        val applied = views.apply(context, parent)
        assertEquals("Fallback Retry Track", applied.findViewById<TextView>(R.id.widget_title).text.toString())
    }

    @Test
    fun `13 live synced lyrics advance immediately across lines and paused chronometer formats MM SS cleanly`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val lrc = """
            [00:10.00] First synced line
            [00:12.00] Second synced line
            [00:14.00] Third synced line
        """.trimIndent()
        val track = sampleTrack(id = 77L, title = "Aise Kaise Jaane Doon", artist = "The Realfreedom", durationSec = 198, lyrics = lrc)

        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = track.title,
            artist = track.artist,
            isPlaying = true,
            art = null,
            subtitleOverride = "♪ First synced line",
            positionMs = 10_500L,
            durationMs = 198_000L,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(track),
            trackIdOverride = track.id
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<TextView>(R.id.widget_expanded_subtitle)?.text?.toString()
                ?.contains("First synced line") == true
        }

        // Advance only +2s (well below 4s progress throttle) -> lyric line changed must push immediately!
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 12_500L,
            durationMs = 198_000L,
            isPlaying = true,
            force = false
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<TextView>(R.id.widget_expanded_subtitle)?.text?.toString()
                ?.contains("Second synced line") == true &&
                shadowMgr.getViewFor(compactId)?.findViewById<TextView>(R.id.widget_artist)?.text?.toString()
                    ?.contains("Second synced line") == true
        }
        assertTrue(
            shadowMgr.getViewFor(expandedId).findViewById<TextView>(R.id.widget_expanded_subtitle).text.toString()
                .contains("Second synced line")
        )

        // Advance to third lyric line +2s later -> must also push immediately without getting swallowed
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 14_500L,
            durationMs = 198_000L,
            isPlaying = true,
            force = false
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<TextView>(R.id.widget_expanded_subtitle)?.text?.toString()
                ?.contains("Third synced line") == true
        }
        assertTrue(
            shadowMgr.getViewFor(compactId).findViewById<TextView>(R.id.widget_artist).text.toString()
                .contains("Third synced line")
        )

        // Verify MM:SS chronometer formatting matches native Chronometer width when paused
        assertEquals("01:54", ObsidianWidgetProvider.formatChronometerTimeSec(114))
        assertEquals("00:05", ObsidianWidgetProvider.formatChronometerTimeSec(5))
        assertEquals("1:01:05", ObsidianWidgetProvider.formatChronometerTimeSec(3665))
    }

    @Test
    fun `14 expanded and compact widgets bind interactive seek segments and compute safe seek targets`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val compactId = shadowMgr.createWidget(ObsidianWidgetProvider::class.java, R.layout.widget_obsidian)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleWidgetAsyncWork()

        ObsidianWidgetProvider.updateCompactWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = compactId,
            art = null,
            subtitle = "Artist",
            title = "Title",
            isPlaying = true,
            posSec = 20,
            maxSec = 200
        )
        ObsidianWidgetProvider.updateExpandedWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = expandedId,
            art = null,
            title = "Title",
            subtitle = "Artist",
            badge = "FLAC • 96 KHZ",
            isPlaying = true,
            isShuffle = true,
            isFavorite = true,
            posSec = 20,
            maxSec = 200
        )

        val compactView = shadowMgr.getViewFor(compactId)
        val expandedView = shadowMgr.getViewFor(expandedId)
        assertNotNull(compactView.findViewById<View>(R.id.widget_header))
        assertNotNull(expandedView.findViewById<View>(R.id.widget_expanded_header))
        for (segId in ObsidianWidgetProvider.COMPACT_SEEK_SEGMENT_IDS) {
            assertNotNull("Compact seek segment missing", compactView.findViewById<View>(segId))
        }
        for (segId in ObsidianWidgetProvider.EXPANDED_SEEK_SEGMENT_IDS) {
            assertNotNull("Expanded seek segment missing", expandedView.findViewById<View>(segId))
        }

        // All expanded seek broadcast PendingIntents must be distinct, immutable, and carry exact percentages
        val seekIntents = ObsidianWidgetProvider.EXPANDED_SEEK_PERCENTS.mapIndexed { idx, pct ->
            ObsidianWidgetProvider.getWidgetActionPendingIntent(
                context = context,
                action = ObsidianPlaybackService.ACTION_SEEK_TO,
                reqCode = 400 + idx,
                seekPercent = pct
            )
        }
        assertEquals(ObsidianWidgetProvider.EXPANDED_SEEK_PERCENTS.size, seekIntents.distinct().size)
        val midShadow = shadowOf(seekIntents[5])
        assertEquals(ObsidianPlaybackService.ACTION_SEEK_TO, midShadow.savedIntent.action)
        assertEquals(0.45f, midShadow.savedIntent.getFloatExtra(ObsidianPlaybackService.EXTRA_SEEK_PERCENT, -1f), 0.001f)
        assertTrue((midShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)

        // Verify seek math including end-of-track guard (prevents tapping far right from skipping song)
        assertEquals(0L, com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver.computeSeekTargetMs(200_000L, 0.0f, -1L))
        assertEquals(90_000L, com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver.computeSeekTargetMs(200_000L, 0.45f, -1L))
        assertEquals(196_000L, com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver.computeSeekTargetMs(200_000L, 0.98f, -1L))
        assertEquals(198_500L, com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver.computeSeekTargetMs(200_000L, 1.0f, -1L))
        assertEquals(42_000L, com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver.computeSeekTargetMs(200_000L, -1f, 42_000L))
    }

    @Test
    fun `15 immediate shuffle and favorite partial updates apply without full layout rebuild`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val track = sampleTrack(id = 88L, title = "Pulse", artist = "Bicep", isFavorite = false)
        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = track.title,
            artist = track.artist,
            isPlaying = true,
            art = null,
            positionMs = 15_000L,
            durationMs = 200_000L,
            isShuffle = false,
            isFavorite = false,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(track),
            trackIdOverride = track.id,
            forceFullRebuild = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<TextView>(R.id.widget_expanded_title)
                ?.text?.toString() == "Pulse" &&
                shadowMgr.getViewFor(expandedId)?.findViewById<ImageButton>(R.id.widget_expanded_btn_shuffle)
                    ?.contentDescription?.toString()?.endsWith("Off") == true
        }

        ObsidianWidgetProvider.updateToggleControlsImmediate(
            context = context,
            isShuffle = true,
            isFavorite = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ImageButton>(R.id.widget_expanded_btn_shuffle)
                ?.contentDescription?.toString()?.endsWith("On") == true
        }
        assertTrue(
            shadowMgr.getViewFor(expandedId).findViewById<ImageButton>(R.id.widget_expanded_btn_shuffle)
                .contentDescription.toString().endsWith("On")
        )
        assertEquals(true, ObsidianWidgetProvider.lastPublishedSnapshot?.isShuffle)
        assertEquals(true, ObsidianWidgetProvider.lastPublishedSnapshot?.isFavorite)
    }

    @Test
    fun `16 progress interpolates from the last anchor and re-anchors immediately on seek`() {
        val shadowMgr = shadowOf(appWidgetManager)
        val expandedId = shadowMgr.createWidget(ObsidianExpandedWidgetProvider::class.java, R.layout.widget_obsidian_expanded)
        settleInitialWidgetCreation()

        val track = sampleTrack(id = 16L, durationSec = 300)
        ObsidianWidgetProvider.updateAllWidgets(
            context = context,
            title = track.title,
            artist = track.artist,
            isPlaying = true,
            art = null,
            positionMs = 10_000L,
            durationMs = 300_000L,
            immediate = true,
            trackIdentityOverride = ObsidianWidgetProvider.trackIdentityKey(track),
            trackIdOverride = track.id,
            forceFullRebuild = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 10
        }

        // One second later a late tick still reports ~10.4s. Within the re-anchor tolerance the
        // bar is projected from the anchor (11s), not dragged back to the raw tick.
        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + 1_000L)
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 10_400L,
            durationMs = 300_000L,
            isPlaying = true,
            force = false
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 11
        }

        // A seek re-anchors to the authoritative target immediately, so the bar lands on 200s
        // and can never interpolate backwards from the pre-seek anchor.
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = context,
            track = track,
            positionMs = 200_000L,
            durationMs = 300_000L,
            isPlaying = true,
            force = true
        )
        waitForWidgetCondition {
            shadowMgr.getViewFor(expandedId)?.findViewById<ProgressBar>(R.id.widget_expanded_progress)?.progress == 200
        }
        assertEquals(200, shadowMgr.getViewFor(expandedId).findViewById<ProgressBar>(R.id.widget_expanded_progress).progress)
    }
}


