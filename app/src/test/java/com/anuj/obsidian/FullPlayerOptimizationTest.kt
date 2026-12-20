package com.anuj.obsidian

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.ui.components.computeFullPlayerLayoutMetrics
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.AudioOutputQualityEvaluator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w900dp-h1200dp")
class FullPlayerOptimizationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(
        id: Long = 1L,
        title: String = "Midnight Resonance",
        artist: String = "Obsidian Ensemble",
        album: String = "Reference Sessions",
        durationSeconds: Int = 240,
        format: String = "FLAC",
        sampleRate: String = "96 kHz",
        bitrateKbps: Int = 2840,
        albumArtUrl: String = "",
        localFilePath: String = "",
        lyrics: String = "[00:00.00]Opening chord\n[00:05.00]Second stanza in sync",
        isFavorite: Boolean = false
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        format = format,
        sampleRate = sampleRate,
        bitrateKbps = bitrateKbps,
        albumArtUrl = albumArtUrl,
        localFilePath = localFilePath,
        lyrics = lyrics,
        isFavorite = isFavorite
    )

    @Test
    fun audioOutputQualityEvaluator_omitsUnverifiedMetadataAndNeverFabricatesDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Blank metadata must NOT fabricate 44.1 kHz, 320 kbps, or M4A
        val blankLine = AudioOutputQualityEvaluator.buildVerifiedAudioSpecLine(
            sampleRate = "",
            bitrateKbps = 0,
            fileSizeMb = 0f,
            durationSeconds = 0,
            format = ""
        )
        assertEquals("", blankLine)
        assertFalse(blankLine.contains("44.1"))
        assertFalse(blankLine.contains("320"))
        assertFalse(blankLine.contains("M4A"))

        val evalBlank = AudioOutputQualityEvaluator.evaluate(context, "")
        assertEquals(0, evalBlank.sourceSampleRate)
        assertFalse("Blank sample rate must never claim NATIVE RATE", evalBlank.outputStatusLabel == "NATIVE RATE")
        assertFalse("Blank sample rate must never claim SRC RESAMPLED", evalBlank.outputStatusLabel == "SRC RESAMPLED")

        val verifiedLine = AudioOutputQualityEvaluator.buildVerifiedAudioSpecLine(
            sampleRate = "96 kHz",
            bitrateKbps = 2840,
            fileSizeMb = 0f,
            durationSeconds = 240,
            format = "flac",
            bitDepth = 24,
            loudnessLufs = -11.4f,
            bpm = 122.4f,
            musicalKey = "F#m"
        )
        assertEquals("96 KHZ · 24-BIT · 2840 KBPS · FLAC · -11.4 LUFS · 122 BPM · F#m", verifiedLine)
    }

    @Test
    fun adaptiveLayoutMetrics_adaptsToSmallCompactStandardTabletAndLandscape() {
        val splitScreenPortrait = computeFullPlayerLayoutMetrics(320.dp, 390.dp)
        assertFalse(splitScreenPortrait.isLandscape)
        assertTrue(splitScreenPortrait.isUltraCompactHeight)
        assertTrue(splitScreenPortrait.isNarrowWidth)
        assertTrue(splitScreenPortrait.needsVerticalScrollFallback)
        assertFalse(splitScreenPortrait.showInlineLyricTicker)

        val ultraCompact = computeFullPlayerLayoutMetrics(320.dp, 480.dp)
        assertFalse(ultraCompact.isLandscape)
        assertTrue(ultraCompact.isUltraCompactHeight)
        assertTrue(ultraCompact.isNarrowWidth)
        assertFalse(ultraCompact.needsVerticalScrollFallback)
        assertFalse(ultraCompact.showInlineLyricTicker)

        val compactPhone = computeFullPlayerLayoutMetrics(360.dp, 640.dp)
        assertFalse(compactPhone.isLandscape)
        assertTrue(compactPhone.isCompactHeight)
        assertFalse(compactPhone.needsVerticalScrollFallback)
        assertTrue(compactPhone.showInlineLyricTicker)

        val tabletPortrait = computeFullPlayerLayoutMetrics(800.dp, 1200.dp)
        assertFalse(tabletPortrait.isLandscape)
        assertTrue(tabletPortrait.isTabletWidth)
        assertEquals(600.dp, tabletPortrait.contentMaxWidth)

        val shortLandscape = computeFullPlayerLayoutMetrics(740.dp, 360.dp)
        assertTrue(shortLandscape.isLandscape)
        assertTrue(shortLandscape.isShortLandscape)

        val tabletLandscape = computeFullPlayerLayoutMetrics(1024.dp, 640.dp)
        assertTrue(tabletLandscape.isLandscape)
        assertFalse(tabletLandscape.isShortLandscape)
        assertTrue(tabletLandscape.isTabletWidth)
    }

    @Test
    fun fullPlayer_portrait_handlesShortAndLongTitlesMissingArtworkAndVerifiedMetadata() {
        val positionFlow = MutableStateFlow(12f)
        var currentTrack by mutableStateOf(
            sampleTrack(
                id = 10L,
                title = "An Exceptionally Long Audiophile Symphony Title That Must Overflow Smoothly Without Pushing Any Playback Controls Off Screen (24-Bit Remaster)",
                artist = "The Grand Philharmonic Orchestra of Neo-Obsidian",
                album = "Live at Studio One Complete Edition",
                format = "",
                sampleRate = "",
                bitrateKbps = 0,
                albumArtUrl = "",
                localFilePath = ""
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(360.dp, 760.dp)) {
                        FullPlayerSheet(
                            track = currentTrack,
                            previousTrack = sampleTrack(id = 9L, title = "Prev"),
                            nextTrack = sampleTrack(id = 11L, title = "Next"),
                            isPlaying = false,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            speed = 1.0f,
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
        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_made_by_anuj_logo").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_tag_inspector").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("full_player_previous").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("full_player_next").assertCountEquals(0)
        composeTestRule.onNodeWithTag("full_player_action_capsule").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_dsp_capsule_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("full_player_cast_button").assertCountEquals(0)
        composeTestRule.onNodeWithTag("full_player_favorite_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_more_tools_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_audio_spec_toggle").assertIsDisplayed()

        // Power tools moved to overflow sheet on default portrait player
        composeTestRule.onAllNodesWithTag("full_player_dsp_button").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("full_player_visualizer_button").assertCountEquals(0)
        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_visualizer_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_dsp_button").assertIsDisplayed()
        // Portrait overflow is an anchored popover, not the modal bottom sheet.
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_scrim").assertCountEquals(0)
        composeTestRule.onNodeWithTag("mornye_action_sheet_close").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("full_player_dsp_button").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("full_player_visualizer_button").assertCountEquals(0)

        // Must NOT fabricate default audio specs when missing
        composeTestRule.onAllNodesWithText("44.1 KHZ", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("320 KBPS", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("M4A", substring = true).assertCountEquals(0)

        // Rapid track switch to short title with verified FLAC metadata
        composeTestRule.runOnIdle {
            currentTrack = sampleTrack(
                id = 12L,
                title = "Pulse",
                artist = "A",
                album = "B",
                format = "FLAC",
                sampleRate = "192 kHz",
                bitrateKbps = 5200
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Pulse").assertIsDisplayed()
        composeTestRule.onNodeWithText("Hi-Res Lossless", substring = true).assertIsDisplayed()
    }

    @Test
    fun fullPlayer_rapidTrackChangesPlayPauseAndAllControlInteractions() {
        val positionFlow = MutableStateFlow(30f)
        var trackIndex by mutableIntStateOf(1)
        var isPlaying by mutableStateOf(true)
        var isShuffle by mutableStateOf(false)
        var autoplayMode by mutableStateOf(AutoplayMode.STOP_AFTER_TRACK)
        var playPauseClicks = 0
        var nextClicks = 0
        var prevClicks = 0
        var favoriteClicks = 0
        var immersiveVisClicks = 0
        var abStartMs by mutableStateOf<Long?>(null)
        var abEndMs by mutableStateOf<Long?>(null)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(390.dp, 820.dp)) {
                        FullPlayerSheet(
                            track = sampleTrack(
                                id = trackIndex.toLong(),
                                title = "Track #$trackIndex",
                                isFavorite = favoriteClicks % 2 == 1
                            ),
                            previousTrack = sampleTrack(id = 99L, title = "Prev"),
                            nextTrack = sampleTrack(id = 100L, title = "Next"),
                            isPlaying = isPlaying,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 200,
                            isShuffle = isShuffle,
                            autoplayMode = autoplayMode,
                            speed = 1.0f,
                            abLoopStartMs = abStartMs,
                            abLoopEndMs = abEndMs,
                            onSetLoopA = { abStartMs = 15_000L },
                            onSetLoopB = { abEndMs = 45_000L },
                            onClearAbLoop = { abStartMs = null; abEndMs = null },
                            onDismiss = {},
                            onTogglePlayPause = {
                                playPauseClicks++
                                isPlaying = !isPlaying
                            },
                            onPlayNext = {
                                nextClicks++
                                trackIndex++
                            },
                            onPlayPrevious = {
                                prevClicks++
                                trackIndex = (trackIndex - 1).coerceAtLeast(1)
                            },
                            onSeek = { pos, _ -> positionFlow.value = pos },
                            onToggleShuffle = { isShuffle = !isShuffle },
                            onToggleRepeat = {
                                autoplayMode = when (autoplayMode) {
                                    AutoplayMode.STOP_AFTER_TRACK -> AutoplayMode.REPEAT_ALL
                                    AutoplayMode.REPEAT_ALL -> AutoplayMode.REPEAT_ONE
                                    else -> AutoplayMode.STOP_AFTER_TRACK
                                }
                            },
                            onToggleFavorite = { favoriteClicks++ },
                            onOpenLyrics = {},
                            onOpenTagInspector = {},
                            onOpenImmersiveVisualizer = { immersiveVisClicks++ }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()

        // Rapid play/pause (immediate synchronous dispatch)
        repeat(6) {
            composeTestRule.onNodeWithTag("full_player_play_pause").performClick()
        }
        composeTestRule.waitForIdle()
        assertEquals(6, playPauseClicks)

        // Rapid track switches via artwork carousel swipes (left = next, right = previous)
        repeat(5) {
            composeTestRule.onNodeWithTag("artwork_carousel_center").performTouchInput { swipeLeft() }
            composeTestRule.waitForIdle()
        }
        repeat(2) {
            composeTestRule.onNodeWithTag("artwork_carousel_center").performTouchInput { swipeRight() }
            composeTestRule.waitForIdle()
        }
        composeTestRule.waitForIdle()
        assertEquals(5, nextClicks)
        assertEquals(2, prevClicks)
        assertEquals(4, trackIndex)

        // Favorite and Lyrics remain direct portrait controls
        composeTestRule.onNodeWithTag("full_player_favorite_button").performClick()
        composeTestRule.onNodeWithTag("full_player_lyrics_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, favoriteClicks)
        // Lyrics now expands in place inside the player instead of leaving for a separate surface
        composeTestRule.onNodeWithTag("full_player_inline_lyrics_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_lyrics_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("full_player_inline_lyrics_panel").assertCountEquals(0)

        // Shuffle, Repeat, Visualizer switch, Full Vis, A-B loop and DSP live in overflow and auto-close
        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_shuffle")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)
        assertTrue(isShuffle)

        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_repeat")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)
        assertEquals(AutoplayMode.REPEAT_ALL, autoplayMode)

        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_vis_switch_pill").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)

        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_immersive_visualizer_btn")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)
        assertEquals(1, immersiveVisClicks)

        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_ab_loop_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)
        assertEquals(15_000L, abStartMs)

        // Open DSP control remains responsive during playback
        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_dsp_button")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)
    }

    @Test
    fun fullPlayer_landscapeSmallAndLargeScreensAndRapidExpandCollapseAndLifecycle() {
        val positionFlow = MutableStateFlow(45f)
        var isExpanded by mutableStateOf(true)
        var containerWidth by mutableStateOf(780.dp)
        var containerHeight by mutableStateOf(360.dp)
        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fakeOwner.registry.currentState = Lifecycle.State.RESUMED

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalReducedMotion provides true,
                LocalLifecycleOwner provides fakeOwner
            ) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(containerWidth, containerHeight)) {
                        if (isExpanded) {
                            FullPlayerSheet(
                                track = sampleTrack(id = 77L, title = "Landscape Horizon"),
                                previousTrack = null,
                                nextTrack = sampleTrack(id = 78L, title = "Afterglow"),
                                isPlaying = true,
                                currentPositionFlow = positionFlow,
                                durationSeconds = 180,
                                isShuffle = true,
                                autoplayMode = AutoplayMode.REPEAT_ONE,
                                speed = 1.25f,
                                onDismiss = { isExpanded = false },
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
        }

        // Short landscape verification
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()
        composeTestRule.onNodeWithTag("land_player_shuffle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("land_player_repeat").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_open_visualizer_pill").assertIsDisplayed()

        // Switch to ultra-small portrait screen (320x480) — all essential controls must remain visible without scrolling
        composeTestRule.runOnIdle {
            containerWidth = 320.dp
            containerHeight = 480.dp
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_action_capsule").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_dsp_capsule_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("full_player_cast_button").assertCountEquals(0)
        composeTestRule.onNodeWithTag("full_player_favorite_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_more_tools_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("full_player_audio_spec_toggle").assertCountEquals(0)

        // Switch to large tablet screen (840x1100)
        composeTestRule.runOnIdle {
            containerWidth = 840.dp
            containerHeight = 1100.dp
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_action_capsule").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_dsp_capsule_button").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("full_player_cast_button").assertCountEquals(0)
        composeTestRule.onNodeWithTag("full_player_audio_spec_toggle").assertIsDisplayed()

        // Rapid expand/collapse stress test
        repeat(6) {
            composeTestRule.runOnIdle { isExpanded = !isExpanded }
            composeTestRule.waitForIdle()
        }
        assertTrue(isExpanded)
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()

        // Backgrounding and restoring lifecycle
        composeTestRule.runOnIdle {
            fakeOwner.registry.currentState = Lifecycle.State.CREATED
        }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle {
            fakeOwner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()
    }

    @Test
    fun waveformSeekbar_continuousSeekingAndUnverifiedDurationDisplay() {
        val positionFlow = MutableStateFlow(0f)
        var lastSeekPos by mutableFloatStateOf(-1f)
        var durationSec by mutableIntStateOf(0)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    WaveformSeekbar(
                        currentPositionFlow = positionFlow,
                        durationSeconds = durationSec,
                        onSeek = { pos, _ -> lastSeekPos = pos },
                        trackId = "seek_test",
                        isPlaying = false
                    )
                }
            }
        }

        // Unverified duration must display "--:--" and NOT fabricate "3:00"
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("--:--").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("3:00").assertCountEquals(0)

        // Update to verified duration and perform continuous TalkBack/semantics seeking
        composeTestRule.runOnIdle { durationSec = 200 }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("3:20").assertIsDisplayed()

        val seekFractions = listOf(0.10f, 0.25f, 0.50f, 0.75f, 0.90f)
        seekFractions.forEach { frac ->
            composeTestRule.onNode(
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
            ).performSemanticsAction(SemanticsActions.SetProgress) { action ->
                action(frac)
            }
            composeTestRule.waitForIdle()
            assertEquals(frac * 200f, lastSeekPos, 0.5f)
        }
    }

    @Test
    fun waveformSeekbar_dragReportsScrubbingAndReleaseCommitsFinalSeek() {
        val positionFlow = MutableStateFlow(0f)
        val seekEvents = mutableListOf<Pair<Float, Boolean>>()

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    WaveformSeekbar(
                        currentPositionFlow = positionFlow,
                        durationSeconds = 200,
                        onSeek = { pos, scrubbing -> seekEvents += pos to scrubbing },
                        trackId = "seek_flag_test",
                        isPlaying = false
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        ).performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.5f, centerY))
            moveTo(Offset(width * 0.8f, centerY))
            up()
        }
        composeTestRule.waitForIdle()

        assertTrue("Dragging must emit seek updates", seekEvents.size >= 2)
        val (finalPos, finalScrubbing) = seekEvents.last()
        assertFalse("Releasing the thumb must commit with isScrubbing=false", finalScrubbing)
        assertTrue("Final commit should land near the release fraction (got $finalPos)", abs(finalPos - 160f) <= 15f)
        assertTrue(
            "Every drag tick before release must seek with isScrubbing=true",
            seekEvents.dropLast(1).all { it.second }
        )
    }

    @Test
    fun fullPlayer_inlineQueueAndBottomSectionsTransitionSmoothlyWithoutInterruptingPlayback() {
        val positionFlow = MutableStateFlow(74.5f)
        val queueTracks = listOf(
            sampleTrack(id = 201L, title = "Obsidian Prelude"),
            sampleTrack(id = 202L, title = "Nocturne in C Minor"),
            sampleTrack(id = 203L, title = "Quantum Drift")
        )
        var activeTrack by mutableStateOf(queueTracks[0])
        var isPlaying by mutableStateOf(true)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides false) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(390.dp, 820.dp)) {
                        FullPlayerSheet(
                            track = activeTrack,
                            previousTrack = null,
                            nextTrack = queueTracks[1],
                            isPlaying = isPlaying,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            speed = 1.0f,
                            onDismiss = {},
                            onTogglePlayPause = { isPlaying = !isPlaying },
                            onPlayNext = { activeTrack = queueTracks[1] },
                            onPlayPrevious = { activeTrack = queueTracks[0] },
                            onSeek = { pos, _ -> positionFlow.value = pos },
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

        // 1. Repeated Inline Queue open/close + track switch while queue is open
        composeTestRule.onNodeWithTag("full_player_queue_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_portrait_queue_btn").assertIsDisplayed()

        // Switch track while Inline Queue is open — playback state & position must not reset
        composeTestRule.runOnIdle {
            activeTrack = queueTracks[1]
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertIsDisplayed()
        assertTrue(isPlaying)
        assertEquals(74.5f, positionFlow.value, 0.01f)

        // Close Inline Queue via hero close control and verify artwork deck returns smoothly
        composeTestRule.onNodeWithTag("full_player_queue_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()

        // 2. Rapidly switch across Overflow -> Lyrics -> Queue -> Close Queue
        composeTestRule.onNodeWithTag("full_player_more_tools_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_vis_switch_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mornye_action_sheet_close").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("mornye_action_sheet_close").assertCountEquals(0)

        composeTestRule.onNodeWithTag("full_player_lyrics_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("full_player_inline_lyrics_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_lyrics_button").performClick()
        composeTestRule.waitForIdle()

        // Reopen Queue and close via active capsule queue button
        composeTestRule.onNodeWithTag("full_player_queue_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_portrait_queue_btn").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_portrait_queue_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()

        // Playback position and state remain untouched throughout all panel transitions
        assertTrue(isPlaying)
        assertEquals(74.5f, positionFlow.value, 0.01f)
    }

    @Test
    fun waveformSeekbar_genuineWaveformCacheRetentionAndAbLoopPreservation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val track = sampleTrack(
            id = 555L,
            title = "Waveform Verification",
            localFilePath = "/nonexistent/cached_seed_waveform.flac",
            durationSeconds = 180
        )

        val seeded = com.anuj.obsidian.util.AudioWaveformExtractor.generateSeedAmplitudes(
            seedKey = "${track.id}_${track.localFilePath}_${track.title}",
            barCount = 54
        )
        assertEquals(54, seeded.size)
        assertTrue(seeded.all { it in 0.18f..0.98f })

        val extracted = kotlinx.coroutines.runBlocking {
            com.anuj.obsidian.util.AudioWaveformExtractor.extractWaveformAmplitudes(
                context = context,
                trackId = track.id,
                localFilePath = track.localFilePath,
                barCount = 54
            )
        }
        assertEquals(54, extracted?.size)
        val cached = com.anuj.obsidian.util.AudioWaveformExtractor.getCachedAmplitudes(
            trackId = track.id,
            localFilePath = track.localFilePath,
            barCount = 54
        )
        assertTrue(cached != null && cached.size == 54)

        val positionFlow = MutableStateFlow(42f)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    WaveformSeekbar(
                        currentPositionFlow = positionFlow,
                        durationSeconds = track.durationSeconds,
                        onSeek = { pos, _ -> positionFlow.value = pos },
                        trackId = track,
                        barCount = 54,
                        isPlaying = true,
                        abLoopStartMs = 20_000L,
                        abLoopEndMs = 80_000L
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("waveform_seekbar").assertIsDisplayed()
        composeTestRule.onNodeWithText("0:42").assertIsDisplayed()
        composeTestRule.onNodeWithText("3:00").assertIsDisplayed()
    }
}

