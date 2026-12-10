package com.anuj.obsidian

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.memory.MemoryCache
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalNavAnimatedVisibilityScope
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.SharedArtworkCacheRegistry
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.MiniPlayerBar
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w900dp-h1200dp")
@OptIn(ExperimentalSharedTransitionApi::class)
class SharedPlayerTransitionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(
        id: Long,
        title: String,
        artist: String,
        album: String = "Reference Sessions",
        durationSeconds: Int = 215
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        format = "FLAC",
        sampleRate = "96 kHz",
        bitrateKbps = 2400,
        albumArtUrl = "",
        localFilePath = "",
        lyrics = "",
        isFavorite = false
    )

    private fun startedLifecycleOwner(): LifecycleOwner {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        return owner
    }

    @Composable
    private fun SharedPlayerTransitionHost(
        track: DownloadedTrack,
        nextTrack: DownloadedTrack? = null,
        isFullPlayerVisible: Boolean,
        isPlaying: Boolean,
        isReducedMotion: Boolean = false,
        width: Dp = 412.dp,
        height: Dp = 892.dp,
        onExpand: () -> Unit,
        onCollapse: () -> Unit
    ) {
        val lifecycleOwner = remember { startedLifecycleOwner() }
        val positionFlow = remember { MutableStateFlow(42f) }

        ObsidianTheme {
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycleOwner,
                LocalReducedMotion provides isReducedMotion
            ) {
                Box(modifier = Modifier.size(width, height)) {
                    val playerTransition = updateTransition(
                        targetState = isFullPlayerVisible,
                        label = "TestPlayerTransition"
                    )
                    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            playerTransition.AnimatedVisibility(
                                visible = { !it },
                                enter = if (isReducedMotion) fadeIn(MotionSpec.TweenQuick) else ObsidianMotion.Player.MiniBarEnter,
                                exit = if (isReducedMotion) fadeOut(MotionSpec.TweenQuick) else ObsidianMotion.Player.MiniBarExit
                            ) {
                                CompositionLocalProvider(
                                    LocalSharedTransitionScope provides this@SharedTransitionLayout,
                                    LocalNavAnimatedVisibilityScope provides this
                                ) {
                                    MiniPlayerBar(
                                        track = track,
                                        isPlaying = isPlaying,
                                        playbackSpeed = 1f,
                                        currentPositionFlow = positionFlow,
                                        durationSeconds = track.durationSeconds,
                                        previousTrack = null,
                                        nextTrack = nextTrack,
                                        onTogglePlayPause = {},
                                        onPlayNext = {},
                                        onPlayPrevious = {},
                                        onSeek = { _, _ -> },
                                        onClickBar = onExpand
                                    )
                                }
                            }
                        }

                        playerTransition.AnimatedVisibility(
                            visible = { it },
                            enter = if (isReducedMotion) fadeIn(MotionSpec.TweenQuick) else ObsidianMotion.Player.FullSheetEnter,
                            exit = if (isReducedMotion) fadeOut(MotionSpec.TweenQuick) else ObsidianMotion.Player.FullSheetExit
                        ) {
                            CompositionLocalProvider(
                                LocalSharedTransitionScope provides this@SharedTransitionLayout,
                                LocalNavAnimatedVisibilityScope provides this
                            ) {
                                FullPlayerSheet(
                                    track = track,
                                    previousTrack = null,
                                    nextTrack = nextTrack,
                                    isPlaying = isPlaying,
                                    currentPositionFlow = positionFlow,
                                    durationSeconds = track.durationSeconds,
                                    isShuffle = false,
                                    autoplayMode = AutoplayMode.REPEAT_ALL,
                                    speed = 1.0f,
                                    onDismiss = onCollapse,
                                    onTogglePlayPause = {},
                                    onPlayNext = {},
                                    onPlayPrevious = {},
                                    onSeek = { _, _ -> },
                                    onToggleShuffle = {},
                                    onToggleRepeat = {},
                                    onToggleFavorite = {},
                                    onOpenLyrics = {},
                                    onOpenTagInspector = {},
                                    isSheet = true
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun expandAndCollapse_coordinatesSharedArtworkTitleAndArtistCleanly() {
        val track = sampleTrack(id = 101L, title = "Nocturne in Obsidian", artist = "Anuj Quartet")
        var isFull by mutableStateOf(false)

        composeTestRule.setContent {
            SharedPlayerTransitionHost(
                track = track,
                isFullPlayerVisible = isFull,
                isPlaying = false,
                onExpand = { isFull = true },
                onCollapse = { isFull = false }
            )
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_artwork", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_title", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_artist", useUnmergedTree = true).assertIsDisplayed()

        // Tap Mini Player -> expand via SharedTransitionLayout
        composeTestRule.onNodeWithTag("mini_player_bar").performClick()
        composeTestRule.waitForIdle()
        assertTrue(isFull)

        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_track_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_track_artist").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()

        // Dismiss Full Player -> collapse back to Mini Player
        composeTestRule.onNodeWithTag("full_player_dismiss").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_artwork", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_title", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun trackChangeWhileExpanded_collapsesSmoothlyWithUpdatedMetadata() {
        val trackA = sampleTrack(id = 201L, title = "First Movement", artist = "Ensemble Alpha")
        val trackB = sampleTrack(id = 202L, title = "Second Movement", artist = "Ensemble Beta")
        var currentTrack by mutableStateOf(trackA)
        var isFull by mutableStateOf(false)

        composeTestRule.setContent {
            SharedPlayerTransitionHost(
                track = currentTrack,
                nextTrack = if (currentTrack.id == trackA.id) trackB else null,
                isFullPlayerVisible = isFull,
                isPlaying = false,
                onExpand = { isFull = true },
                onCollapse = { isFull = false }
            )
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("First Movement").assertIsDisplayed()

        composeTestRule.runOnIdle { isFull = true }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("First Movement").assertIsDisplayed()

        // Switch tracks inside Full Player, then collapse back to Mini Player
        composeTestRule.runOnIdle { currentTrack = trackB }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Second Movement").assertIsDisplayed()

        composeTestRule.runOnIdle { isFull = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Second Movement").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ensemble Beta").assertIsDisplayed()
    }

    @Test
    fun rapidExpandCollapseInterruptions_settleCleanlyWithoutCrashing() {
        val track = sampleTrack(id = 301L, title = "Pulse Velocity", artist = "Kinetic Synth")
        var isFull by mutableStateOf(false)

        composeTestRule.setContent {
            SharedPlayerTransitionHost(
                track = track,
                isFullPlayerVisible = isFull,
                isPlaying = true,
                onExpand = { isFull = true },
                onCollapse = { isFull = false }
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.mainClock.advanceTimeBy(64L)
        composeTestRule.runOnIdle { isFull = true }
        composeTestRule.mainClock.advanceTimeBy(48L)
        composeTestRule.runOnIdle { isFull = false }
        composeTestRule.mainClock.advanceTimeBy(48L)
        composeTestRule.runOnIdle { isFull = true }
        composeTestRule.mainClock.advanceTimeBy(800L)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_track_title").assertIsDisplayed()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle { isFull = false }
        composeTestRule.mainClock.advanceTimeBy(800L)
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mini_player_artwork", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun landscapeAndReducedMotion_expandAndCollapseCleanly() {
        val track = sampleTrack(id = 401L, title = "Wide Horizon", artist = "Stereo Collective")
        var isFull by mutableStateOf(false)

        composeTestRule.setContent {
            SharedPlayerTransitionHost(
                track = track,
                isFullPlayerVisible = isFull,
                isPlaying = true,
                isReducedMotion = true,
                width = 840.dp,
                height = 390.dp,
                onExpand = { isFull = true },
                onCollapse = { isFull = false }
            )
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_bar").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_track_title").assertIsDisplayed()

        composeTestRule.onNodeWithTag("full_player_dismiss").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
    }

    @Test
    fun sharedArtworkCacheRegistry_prioritizesHeroAndEvictsOldEntries() {
        val miniKey = MemoryCache.Key("mini_art_9001_a")
        val heroKey = MemoryCache.Key("hero_art_img_9001_a_512")

        SharedArtworkCacheRegistry.recordMini(9001L, miniKey)
        assertEquals(miniKey, SharedArtworkCacheRegistry.getWarmPlaceholder(9001L))

        SharedArtworkCacheRegistry.recordHero(9001L, heroKey)
        assertEquals(heroKey, SharedArtworkCacheRegistry.getWarmPlaceholder(9001L))

        // Insert > 16 tracks and verify bounded eviction prevents unbounded growth
        for (i in 10000L..10025L) {
            SharedArtworkCacheRegistry.recordMini(i, MemoryCache.Key("mini_art_$i"))
            SharedArtworkCacheRegistry.recordHero(i, MemoryCache.Key("hero_art_$i"))
        }
        assertNull(SharedArtworkCacheRegistry.getWarmPlaceholder(9001L))
        assertEquals(
            MemoryCache.Key("hero_art_10025"),
            SharedArtworkCacheRegistry.getWarmPlaceholder(10025L)
        )
    }
}
