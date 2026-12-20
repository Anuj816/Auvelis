package com.anuj.obsidian

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toTrackIdentity
import com.anuj.obsidian.data.model.toTrackLocation
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.InlineLyricRecompositionProbes
import com.anuj.obsidian.ui.components.ObsidianInlineQueueView
import com.anuj.obsidian.ui.components.WaveformRecompositionProbes
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.AudioWaveformExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class FullPlayerReengineeringValidationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun makeTrack(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
        durationSeconds: Int = 210
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        durationSeconds = durationSeconds,
        format = "FLAC",
        sampleRate = "96 kHz",
        bitrateKbps = 1411,
        albumArtUrl = "",
        localFilePath = "",
        lyrics = "[00:00.00]Intro line\n[00:05.00]Chorus line",
        isFavorite = false
    )

    private fun makeQueueEntries(count: Int, idOffset: Long = 100L): List<QueueEntry> =
        List(count) { idx ->
            val trackId = idOffset + idx
            val t = makeTrack(
                id = trackId,
                title = "Symphony No. ${idx + 1}",
                artist = "Composer ${idx % 12}",
                durationSeconds = 180 + (idx % 90)
            )
            QueueEntry(
                entryId = "entry_$trackId",
                trackIdentity = t.toTrackIdentity(),
                location = t.toTrackLocation(),
                track = t
            )
        }

    @Test
    fun waveformSeekbar_subSecondPositionTicksDoNotRecomposeHostAndUpdateWholeSecondsOnly() {
        val posFlow = MutableStateFlow(10.0f)
        val hostRecompositions = AtomicInteger(0)
        val seekEvents = mutableListOf<Pair<Float, Boolean>>()
        val track = makeTrack(id = 42L, durationSeconds = 200)

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    SideEffect { hostRecompositions.incrementAndGet() }
                    Box(modifier = Modifier.size(width = 360.dp, height = 100.dp)) {
                        WaveformSeekbar(
                            currentPositionFlow = posFlow,
                            durationSeconds = track.durationSeconds,
                            onSeek = { target, dragging -> seekEvents += target to dragging },
                            trackId = track,
                            isPlaying = true
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val initialHostRecompositions = hostRecompositions.get()
        composeTestRule.onNodeWithText("0:10").assertIsDisplayed()

        // Emit 30 high-frequency sub-second ticks inside second 10 (10.03s .. 10.90s)
        for (i in 1..30) {
            posFlow.value = 10.0f + (i * 0.03f)
        }
        composeTestRule.waitForIdle()

        // Host must not recompose from currentPositionFlow updates
        assertEquals(initialHostRecompositions, hostRecompositions.get())
        // Timestamp still cleanly displays 0:10
        composeTestRule.onNodeWithText("0:10").assertIsDisplayed()

        // Advance past whole second boundary -> displays 0:11
        posFlow.value = 11.2f
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("0:11").assertIsDisplayed()
        assertEquals(initialHostRecompositions, hostRecompositions.get())

        // Semantic seek interaction works accurately on the M3 Slider (valueRange = 0f..1f -> 0.5f = 100s)
        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { action ->
                action(0.5f)
            }
        composeTestRule.waitForIdle()
        assertTrue("Expected seek callback on SetProgress", seekEvents.isNotEmpty())
        assertEquals(100f, seekEvents.last().first, 1.0f)
    }

    private fun drawComposeHostView(hostView: View?) {
        val view = requireNotNull(hostView) { "Compose host view was not captured" }
        composeTestRule.runOnIdle {
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bmp))
            } finally {
                bmp.recycle()
            }
        }
    }

    @Test
    fun waveformSeekbar_granularStateScopingIsolatesHighFrequencyPositionTicks() {
        val posFlow = MutableStateFlow(10.0f)
        val track = makeTrack(id = 43L, durationSeconds = 200)
        var hostView: View? = null

        val seekbarOuter = AtomicInteger(0)
        val sliderRegion = AtomicInteger(0)
        val trackCanvas = AtomicInteger(0)
        val trackGeometryBuilds = AtomicInteger(0)
        val thumbLeaf = AtomicInteger(0)
        val timestampRow = AtomicInteger(0)
        val elapsedLeaf = AtomicInteger(0)
        val totalLeaf = AtomicInteger(0)

        WaveformRecompositionProbes.onSeekbarOuterRecompose = { seekbarOuter.incrementAndGet() }
        WaveformRecompositionProbes.onSliderRegionRecompose = { sliderRegion.incrementAndGet() }
        WaveformRecompositionProbes.onTrackCanvasRecompose = { trackCanvas.incrementAndGet() }
        WaveformRecompositionProbes.onTrackGeometryBuild = { trackGeometryBuilds.incrementAndGet() }
        WaveformRecompositionProbes.onThumbRecompose = { thumbLeaf.incrementAndGet() }
        WaveformRecompositionProbes.onTimestampRowRecompose = { timestampRow.incrementAndGet() }
        WaveformRecompositionProbes.onElapsedTimeLeafRecompose = { elapsedLeaf.incrementAndGet() }
        WaveformRecompositionProbes.onTotalTimeLeafRecompose = { totalLeaf.incrementAndGet() }

        try {
            composeTestRule.setContent {
                hostView = LocalView.current
                ObsidianTheme {
                    CompositionLocalProvider(LocalReducedMotion provides true) {
                        Box(modifier = Modifier.size(width = 360.dp, height = 100.dp)) {
                            WaveformSeekbar(
                                currentPositionFlow = posFlow,
                                durationSeconds = track.durationSeconds,
                                onSeek = { _, _ -> },
                                trackId = track,
                                isPlaying = true
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("0:10").assertIsDisplayed()
            drawComposeHostView(hostView)
            assertTrue("Initial draw must populate drawWithCache geometry", trackGeometryBuilds.get() >= 1)

            // Reset counters after initial composition + layout + first real Skia draw
            seekbarOuter.set(0)
            sliderRegion.set(0)
            trackCanvas.set(0)
            trackGeometryBuilds.set(0)
            thumbLeaf.set(0)
            timestampRow.set(0)
            elapsedLeaf.set(0)
            totalLeaf.set(0)

            // Emit 60 high-frequency playback ticks across 2 seconds (10.03s .. 12.01s) with real draws
            for (i in 1..60) {
                posFlow.value = 10.0f + (i * 0.0335f)
                if (i % 10 == 0) {
                    composeTestRule.waitForIdle()
                    drawComposeHostView(hostView)
                }
            }
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)

            composeTestRule.onNodeWithText("0:12").assertIsDisplayed()
            assertEquals("Outer WaveformSeekbar must not recompose on playback ticks", 0, seekbarOuter.get())
            assertEquals("WaveformSliderRegion must not recompose on playback ticks", 0, sliderRegion.get())
            assertEquals("WaveformBarsTrackCanvas must not recompose on playback ticks", 0, trackCanvas.get())
            assertEquals("CachedWaveformPathGeometry must not rebuild on playback ticks", 0, trackGeometryBuilds.get())
            assertEquals("WaveformPlayheadThumb must not recompose on playback ticks", 0, thumbLeaf.get())
            assertEquals("WaveformTimestampRow must not recompose on playback ticks", 0, timestampRow.get())
            assertEquals("Static total duration leaf must not recompose on playback ticks", 0, totalLeaf.get())
            assertTrue(
                "Elapsed leaf should only recompose on whole-second boundaries (10->11->12), was ${elapsedLeaf.get()}",
                elapsedLeaf.get() in 2..3
            )
        } finally {
            WaveformRecompositionProbes.reset()
        }
    }

    @Test
    fun waveformSeekbar_drawWithCacheRebuildsOnlyOnTrackOrGeometryChange() {
        val posFlow = MutableStateFlow(5.0f)
        var currentTrack by mutableStateOf(makeTrack(id = 70L, durationSeconds = 200))
        var widthDp by mutableStateOf(360.dp)
        var hostView: View? = null
        val geometryBuilds = AtomicInteger(0)

        WaveformRecompositionProbes.onTrackGeometryBuild = { geometryBuilds.incrementAndGet() }

        try {
            composeTestRule.setContent {
                hostView = LocalView.current
                ObsidianTheme {
                    CompositionLocalProvider(LocalReducedMotion provides true) {
                        Box(modifier = Modifier.size(width = widthDp, height = 100.dp)) {
                            WaveformSeekbar(
                                currentPositionFlow = posFlow,
                                durationSeconds = currentTrack.durationSeconds,
                                onSeek = { _, _ -> },
                                trackId = currentTrack,
                                isPlaying = true,
                                abLoopStartMs = 30_000L,
                                abLoopEndMs = 90_000L
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)
            assertTrue("Initial render must build cached waveform Path geometry", geometryBuilds.get() >= 1)

            // Progress updates + redraws must never invalidate drawWithCache
            geometryBuilds.set(0)
            for (i in 1..40) {
                posFlow.value = 5.0f + (i * 0.25f)
                if (i % 10 == 0) {
                    composeTestRule.waitForIdle()
                    drawComposeHostView(hostView)
                }
            }
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)
            assertEquals("Progress ticks must not rebuild drawWithCache waveform geometry", 0, geometryBuilds.get())

            // Changing the track must rebuild cached waveform Path geometry
            currentTrack = makeTrack(id = 71L, durationSeconds = 240)
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)
            assertTrue("Track change must rebuild drawWithCache waveform geometry", geometryBuilds.get() >= 1)

            // Changing container geometry (width) must rebuild cached waveform Path geometry
            geometryBuilds.set(0)
            widthDp = 300.dp
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)
            assertTrue("Geometry resize must rebuild drawWithCache waveform geometry", geometryBuilds.get() >= 1)

            // Subsequent progress updates on the resized track still cause 0 cache rebuilds
            geometryBuilds.set(0)
            posFlow.value = 42.5f
            composeTestRule.waitForIdle()
            drawComposeHostView(hostView)
            assertEquals("Post-resize progress update must not rebuild drawWithCache", 0, geometryBuilds.get())
        } finally {
            WaveformRecompositionProbes.reset()
        }
    }

    @Test
    fun fullPlayerSheet_positionTicksIsolateOuterSheetWaveformAndInlineLyricTicker() {
        val posFlow = MutableStateFlow(1.0f)
        val track = makeTrack(id = 44L, title = "Granular Sync", durationSeconds = 180).copy(
            lyrics = "[00:00.00]Intro line\n[00:05.00]Chorus line\n[00:10.00]Bridge line"
        )

        val hostRecompositions = AtomicInteger(0)
        val seekbarOuter = AtomicInteger(0)
        val trackCanvas = AtomicInteger(0)
        val lyricOuter = AtomicInteger(0)
        val lyricLeaf = AtomicInteger(0)

        WaveformRecompositionProbes.onSeekbarOuterRecompose = { seekbarOuter.incrementAndGet() }
        WaveformRecompositionProbes.onTrackCanvasRecompose = { trackCanvas.incrementAndGet() }
        InlineLyricRecompositionProbes.onTickerOuterRecompose = { lyricOuter.incrementAndGet() }
        InlineLyricRecompositionProbes.onLyricTextLeafRecompose = { lyricLeaf.incrementAndGet() }

        try {
            composeTestRule.setContent {
                ObsidianTheme {
                    CompositionLocalProvider(LocalReducedMotion provides true) {
                        SideEffect { hostRecompositions.incrementAndGet() }
                        Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                            FullPlayerSheet(
                                track = track,
                                previousTrack = null,
                                nextTrack = makeTrack(id = 45L),
                                isPlaying = true,
                                currentPositionFlow = posFlow,
                                durationSeconds = track.durationSeconds,
                                isShuffle = false,
                                autoplayMode = AutoplayMode.REPEAT_ALL,
                                speed = 1.0f,
                                isSheet = true,
                                onDismiss = {},
                                onTogglePlayPause = {},
                                onPlayNext = {},
                                onPlayPrevious = {},
                                onSeek = { _, _ -> },
                                onToggleShuffle = {},
                                onToggleRepeat = {},
                                onToggleFavorite = {},
                                onOpenLyrics = {},
                                onOpenTagInspector = {}
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Intro line").assertIsDisplayed()

            hostRecompositions.set(0)
            seekbarOuter.set(0)
            trackCanvas.set(0)
            lyricOuter.set(0)
            lyricLeaf.set(0)

            // Emit 30 ticks strictly within the first lyric line (1.05s .. 4.05s)
            for (i in 1..30) {
                posFlow.value = 1.0f + (i * 0.1f)
                if (i % 5 == 0) {
                    composeTestRule.waitForIdle()
                }
            }
            composeTestRule.waitForIdle()

            assertEquals("FullPlayerSheet host must not recompose on playback ticks", 0, hostRecompositions.get())
            assertEquals("WaveformSeekbar outer must not recompose on playback ticks", 0, seekbarOuter.get())
            assertEquals("WaveformBarsTrackCanvas must not recompose on playback ticks", 0, trackCanvas.get())
            assertEquals("InlineSyncedLyricTicker outer shell must not recompose on playback ticks", 0, lyricOuter.get())
            assertEquals("InlineSyncedLyricTextLeaf must not recompose within the same lyric line", 0, lyricLeaf.get())

            // Cross the [00:05.00] lyric boundary -> ONLY the inner lyric text leaf updates
            posFlow.value = 5.5f
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithText("Chorus line").assertIsDisplayed()
            assertEquals("FullPlayerSheet host must not recompose on lyric line change", 0, hostRecompositions.get())
            assertEquals("InlineSyncedLyricTicker outer shell must not recompose on lyric line change", 0, lyricOuter.get())
            assertTrue("InlineSyncedLyricTextLeaf should recompose on lyric line change", lyricLeaf.get() >= 1)
        } finally {
            WaveformRecompositionProbes.reset()
            InlineLyricRecompositionProbes.reset()
        }
    }

    @Test
    fun fullPlayerSheet_808SongQueueOpenCloseAndBackgroundQueueUpdatesRemainResponsive() {
        val posFlow = MutableStateFlow(25f)
        val currentTrack = makeTrack(id = 1L, title = "Hero Ballad", artist = "Obsidian Live")
        val initialUpcoming = makeQueueEntries(808, idOffset = 1000L)
        var upcomingState by mutableStateOf(initialUpcoming)
        var playPauseClicks = 0

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                        FullPlayerSheet(
                            track = currentTrack,
                            previousTrack = makeTrack(id = 2L, title = "Prev Song"),
                            nextTrack = initialUpcoming.first().track,
                            isPlaying = true,
                            currentPositionFlow = posFlow,
                            durationSeconds = currentTrack.durationSeconds,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            speed = 1.0f,
                            isSheet = true,
                            queueEntries = emptyList(),
                            upcomingEntries = upcomingState,
                            onDismiss = {},
                            onTogglePlayPause = { playPauseClicks++ },
                            onPlayNext = {},
                            onPlayPrevious = {},
                            onSeek = { _, _ -> },
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onToggleFavorite = {},
                            onOpenLyrics = {},
                            onOpenTagInspector = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // Background queue mutation while inline queue is closed
        upcomingState = makeQueueEntries(808, idOffset = 2000L)
        composeTestRule.waitForIdle()

        // Open inline queue via the header queue button
        composeTestRule.onNodeWithTag("full_player_queue_btn").performClick()
        composeTestRule.waitForIdle()

        // Verify 808-song queue mounted and first row is visible
        composeTestRule.onNodeWithText("Symphony No. 1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertIsDisplayed()

        // Close inline queue cleanly by tapping compact header artwork
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").performClick()
        composeTestRule.waitForIdle()

        // Playback controls remain responsive immediately after closing large inline queue
        composeTestRule.onNodeWithTag("full_player_play_pause").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, playPauseClicks)
    }

    @Test
    fun fullPlayerSheet_rapidToolsTogglePreservesArtworkAndAbLoopAccess() {
        val posFlow = MutableStateFlow(12f)
        val currentTrack = makeTrack(id = 7L, title = "Studio Master", artist = "Audio Lab")
        var loopACount = 0

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                        FullPlayerSheet(
                            track = currentTrack,
                            previousTrack = null,
                            nextTrack = makeTrack(id = 8L, title = "Next Studio Track"),
                            isPlaying = true,
                            currentPositionFlow = posFlow,
                            durationSeconds = 240,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.STOP_AFTER_TRACK,
                            speed = 1.0f,
                            isSheet = true,
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onPlayNext = {},
                            onPlayPrevious = {},
                            onSeek = { _, _ -> },
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onToggleFavorite = {},
                            onOpenLyrics = {},
                            onOpenTagInspector = {},
                            onSetLoopA = { loopACount++ }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // Rapid open -> close -> open toggle cycle
        repeat(2) {
            composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("full_player_vis_switch_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("mornye_action_sheet_close").performClick()
            composeTestRule.waitForIdle()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").fetchSemanticsNodes().size
            )
        }

        // Open overflow and trigger A-B Loop button; row auto-closes the sheet
        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_ab_loop_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, loopACount)
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("full_player_ab_loop_button").fetchSemanticsNodes().size
        )
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").fetchSemanticsNodes().size
        )
    }

    @Test
    fun inlineQueueView_largeQueueSearchFilteringAndDuplicateHandling() {
        val currentTrack = makeTrack(id = 5L, title = "Now Playing", artist = "Band")
        val queue = makeQueueEntries(50, idOffset = 500L)
        val upcoming = makeQueueEntries(800, idOffset = 1000L)
        var query by mutableStateOf("")

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    Box(modifier = Modifier.size(width = 412.dp, height = 700.dp)) {
                        ObsidianInlineQueueView(
                            currentTrack = currentTrack,
                            isPlaying = true,
                            queueEntries = queue + queue.take(3), // deliberate duplicates to exercise dedup path
                            upcomingEntries = upcoming,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            isAudioMixEnabled = false,
                            audioMixDurationSec = 6f,
                            accentColor = androidx.compose.ui.graphics.Color(0xFF8C7DFF),
                            searchQuery = query
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Symphony No. 1").assertIsDisplayed()

        // Filter into the 800-item upcoming list (offloaded to Dispatchers.Default for >150 items)
        query = "Symphony No. 799"
        composeTestRule.waitUntil(timeoutMillis = 3_000L) {
            composeTestRule.onAllNodesWithText("Symphony No. 799").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Symphony No. 799").assertIsDisplayed()

        // Clear search returns immediately to unfiltered direct-list mode
        query = ""
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Symphony No. 1").assertIsDisplayed()
    }

    @Test
    fun syncedLyricsParser_getCachedReturnsFastPathHitAfterParse() {
        val uniqueLrc = "[00:01.00]Line One Test\n[00:04.50]Line Two Test\n[00:09.00]Line Three Test"
        assertNull(SyncedLyricsParser.getCached(uniqueLrc))
        val parsed = SyncedLyricsParser.parse(uniqueLrc)
        assertEquals(3, parsed.size)
        val cached = SyncedLyricsParser.getCached(uniqueLrc)
        assertNotNull(cached)
        assertEquals(parsed, cached)
    }

    @Test
    fun audioWaveformExtractor_cancelsCooperativelyOnRapidTrackSwitching() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("waveform_cancel_test_", ".bin", context.cacheDir)
        try {
            // Write 256 KB synthetic audio-like payload
            val data = ByteArray(256 * 1024) { idx -> ((idx * 31) and 0xFF).toByte() }
            tempFile.writeBytes(data)

            val track = makeTrack(id = 99991L).copy(localFilePath = tempFile.absolutePath)
            // Park the extraction inside its test hook so the cancel lands while it is
            // running; the next ensureActive() then cancels it deterministically instead
            // of racing a sub-millisecond extraction.
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            AudioWaveformExtractor.onExtractionEnteredForTest = {
                entered.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            val job = try {
                val running = async(Dispatchers.Default) {
                    AudioWaveformExtractor.extractWaveformAmplitudes(
                        context = context,
                        trackId = track.id,
                        localFilePath = track.localFilePath,
                        barCount = 54
                    )
                }
                assertTrue("Extraction never started", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                // Cancel to simulate rapid skip, then let the extractor observe it.
                running.cancel()
                running
            } finally {
                release.countDown()
                AudioWaveformExtractor.onExtractionEnteredForTest = null
            }
            job.join()
            assertTrue(job.isCancelled)

            // Subsequent fresh extraction on another track completes cleanly
            val track2 = makeTrack(id = 99992L).copy(localFilePath = tempFile.absolutePath)
            val bars = AudioWaveformExtractor.extractWaveformAmplitudes(
                context = context,
                trackId = track2.id,
                localFilePath = track2.localFilePath,
                barCount = 54
            )
            assertNotNull(bars)
            assertEquals(54, bars!!.size)
            assertTrue(bars.all { it in 0.05f..1.0f })
        } catch (e: CancellationException) {
            throw e
        } finally {
            tempFile.delete()
        }
    }
}
