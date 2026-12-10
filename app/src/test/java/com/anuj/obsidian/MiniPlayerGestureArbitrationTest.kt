package com.anuj.obsidian

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.MiniPlayerBar
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h892dp")
class MiniPlayerGestureArbitrationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(id: Long, title: String) = DownloadedTrack(
        id = id,
        title = title,
        artist = "Reference Artist",
        album = "Reference Album",
        durationSeconds = 240,
        format = "FLAC",
        sampleRate = "96 kHz",
        bitrateKbps = 2400,
        albumArtUrl = "",
        localFilePath = "",
        lyrics = "",
        isFavorite = false
    )

    private fun resumedLifecycleOwner(): LifecycleOwner {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        return owner
    }

    @Test
    fun miniPlayerBar_tapsOnPlayPauseNextAndBody_neverConflictWithGestures() {
        var playPauseClicks = 0
        var nextClicks = 0
        var prevClicks = 0
        var barClicks = 0
        var verticalDragEvents = 0

        composeTestRule.setContent {
            val lifecycleOwner = remember { resumedLifecycleOwner() }
            val positionFlow = remember { MutableStateFlow(30f) }
            ObsidianTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalReducedMotion provides true
                ) {
                    Box(modifier = Modifier.width(380.dp)) {
                        MiniPlayerBar(
                            modifier = Modifier.fillMaxWidth(),
                            track = sampleTrack(1L, "Echoes"),
                            previousTrack = sampleTrack(0L, "Meddle"),
                            nextTrack = sampleTrack(2L, "One of These Days"),
                            isPlaying = true,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            onTogglePlayPause = { playPauseClicks++ },
                            onPlayNext = { nextClicks++ },
                            onPlayPrevious = { prevClicks++ },
                            onVerticalDrag = { verticalDragEvents++ },
                            onClickBar = { barClicks++ }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_play_pause").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, playPauseClicks)
        assertEquals(0, barClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, prevClicks)

        composeTestRule.onNodeWithTag("mini_player_next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, nextClicks)
        assertEquals(0, barClicks)
        assertEquals(1, playPauseClicks)

        composeTestRule.onNodeWithTag("mini_player_title", useUnmergedTree = true).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, barClicks)
        assertEquals(1, playPauseClicks)
        assertEquals(1, nextClicks)
        assertEquals(0, verticalDragEvents)
    }

    @Test
    fun miniPlayerBar_horizontalSwipesTriggerSkipWithoutFiringBarClick() {
        var nextCalls = 0
        var prevCalls = 0
        var barClicks = 0
        var verticalDragCalls = 0

        composeTestRule.setContent {
            val lifecycleOwner = remember { resumedLifecycleOwner() }
            val positionFlow = remember { MutableStateFlow(12f) }
            ObsidianTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalReducedMotion provides true
                ) {
                    Box(modifier = Modifier.width(380.dp)) {
                        MiniPlayerBar(
                            modifier = Modifier.fillMaxWidth(),
                            track = sampleTrack(10L, "Starless"),
                            previousTrack = sampleTrack(9L, "Fallen Angel"),
                            nextTrack = sampleTrack(11L, "Red"),
                            isPlaying = false,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            onPlayNext = { nextCalls++ },
                            onPlayPrevious = { prevCalls++ },
                            onVerticalDrag = { verticalDragCalls++ },
                            onClickBar = { barClicks++ }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipeLeft(startX = width * 0.65f, endX = width * 0.15f, durationMillis = 120L)
        }
        composeTestRule.waitForIdle()
        assertEquals(1, nextCalls)
        assertEquals(0, prevCalls)
        assertEquals(0, barClicks)
        assertEquals(0, verticalDragCalls)

        composeTestRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipeRight(startX = width * 0.20f, endX = width * 0.70f, durationMillis = 120L)
        }
        composeTestRule.waitForIdle()
        assertEquals(1, prevCalls)
        assertEquals(0, barClicks)
        assertEquals(0, verticalDragCalls)
    }

    @Test
    fun miniPlayerBar_verticalSwipeUpTriggersExpandCallbacksWithoutClickOrSkip() {
        var verticalDragDeltaSum = 0f
        var verticalDragEnds = 0
        var nextCalls = 0
        var prevCalls = 0
        var barClicks = 0

        composeTestRule.setContent {
            val lifecycleOwner = remember { resumedLifecycleOwner() }
            val positionFlow = remember { MutableStateFlow(5f) }
            ObsidianTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalReducedMotion provides true
                ) {
                    Box(modifier = Modifier.width(380.dp)) {
                        MiniPlayerBar(
                            modifier = Modifier.fillMaxWidth(),
                            track = sampleTrack(20L, "Lateralus"),
                            isPlaying = false,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            onPlayNext = { nextCalls++ },
                            onPlayPrevious = { prevCalls++ },
                            onVerticalDrag = { delta -> verticalDragDeltaSum += delta },
                            onVerticalDragEnd = { verticalDragEnds++ },
                            onClickBar = { barClicks++ }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_bar").performTouchInput {
            val centerX = width * 0.45f
            swipeUp(
                startY = height * 0.8f,
                endY = height * 0.8f - 180f,
                durationMillis = 140L
            )
            // Keep Offset referenced cleanly if needed in future gestures
            Offset(centerX, height * 0.5f)
        }
        composeTestRule.waitForIdle()

        assertTrue("Expected upward vertical drag delta, got $verticalDragDeltaSum", verticalDragDeltaSum < -30f)
        assertEquals(1, verticalDragEnds)
        assertEquals(0, barClicks)
        assertEquals(0, nextCalls)
        assertEquals(0, prevCalls)
    }
}
