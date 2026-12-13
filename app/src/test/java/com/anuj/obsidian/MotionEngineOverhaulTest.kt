package com.anuj.obsidian

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.animation.AnimatedFavoriteIcon
import com.anuj.obsidian.ui.animation.AnimatedPlayPauseIcon
import com.anuj.obsidian.ui.animation.AnimatedVinylRecordPlatter
import com.anuj.obsidian.ui.animation.EdgeZoomCornerShapes
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform
import com.anuj.obsidian.ui.animation.computePagerEdgeOverscrollZoom
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressScale
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.ArtworkCarousel
import com.anuj.obsidian.ui.components.FullPlayerDominantPlayButton
import com.anuj.obsidian.ui.components.ObsidianNavItem
import com.anuj.obsidian.ui.components.ObsidianSlidingBottomNavBar
import com.anuj.obsidian.ui.components.ObsidianSwitch
import com.anuj.obsidian.ui.components.computeNavDockEdgeZoom
import com.anuj.obsidian.ui.components.computeNavRubberBandSlot
import com.anuj.obsidian.ui.theme.ObsidianTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MotionEngineOverhaulTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(id: Long, title: String) = DownloadedTrack(
        id = id,
        title = title,
        artist = "Obsidian Ensemble",
        album = "Reference Sessions",
        durationSeconds = 215,
        format = "flac",
        sampleRate = "96 kHz",
        bitDepth = "24-bit"
    )

    @Test
    fun obsidianMotionCategories_preserveLegacyAliasIdentityAndValidPhysics() {
        assertSame(ObsidianMotion.Player.FractionSpring, ObsidianMotion.PlayerFractionSpring)
        assertSame(ObsidianMotion.Player.ScaleSpring, ObsidianMotion.PlayerScaleSpring)
        assertSame(ObsidianMotion.Player.ArtworkPlayScaleSpring, ObsidianMotion.ArtworkPlayScaleSpring)
        assertSame(ObsidianMotion.Player.HeroSwitchSpring, ObsidianMotion.HeroSwitchSpring)
        assertSame(ObsidianMotion.Player.FadeEnterSpring, ObsidianMotion.PlayerFadeEnterSpring)
        assertSame(ObsidianMotion.Player.FadeExitSpring, ObsidianMotion.PlayerFadeExitSpring)

        assertSame(ObsidianMotion.Gesture.SettlingSpring, ObsidianMotion.GestureSettlingSpring)
        assertSame(ObsidianMotion.Gesture.CarouselSnapSpring, ObsidianMotion.CarouselSnapSpring)
        assertSame(ObsidianMotion.Gesture.CarouselBounceSpring, ObsidianMotion.CarouselBounceSpring)

        assertSame(ObsidianMotion.Micro.SwitchLiquid, ObsidianMotion.SwitchLiquidSpring)
        assertSame(ObsidianMotion.Micro.SwitchReduced, ObsidianMotion.SwitchReducedSpring)
        assertSame(ObsidianMotion.Micro.SwitchPress, ObsidianMotion.SwitchPressSpring)

        assertSame(ObsidianMotion.Navigation.LensSpring, ObsidianMotion.LiquidNavLensSpring)
        assertSame(ObsidianMotion.Navigation.EdgeZoomSpring, ObsidianMotion.LiquidEdgeZoomSpring)
        assertSame(ObsidianMotion.Navigation.OrbPopSpring, ObsidianMotion.LiquidOrbPopSpring)
        assertSame(ObsidianMotion.Navigation.PageSwitchSpring, ObsidianMotion.LiquidPageSwitchSpring)

        val criticalSprings = listOf(
            ObsidianMotion.Micro.PressScale,
            ObsidianMotion.Micro.IconPop,
            ObsidianMotion.Micro.FavoriteBurst,
            ObsidianMotion.Micro.SwitchLiquid,
            ObsidianMotion.Component.Smooth,
            ObsidianMotion.Component.Bouncy,
            ObsidianMotion.Navigation.LensSpring,
            ObsidianMotion.Navigation.PageSwitchSpring,
            ObsidianMotion.Player.ScaleSpring,
            ObsidianMotion.Gesture.SettlingSpring,
            ObsidianMotion.Sheets.OnboardingCardSpring,
            ObsidianMotion.Lyrics.RowSpring
        )
        criticalSprings.forEach { spec ->
            assertTrue("Stiffness must be positive", spec.stiffness > 0f)
            assertTrue("Damping ratio must be positive", spec.dampingRatio > 0f)
        }
        assertTrue(MotionSpec.DurationQuick < MotionSpec.DurationStandard)
        assertTrue(MotionSpec.DurationStandard < MotionSpec.DurationExpressive)
    }

    @Test
    fun edgeZoomAndRubberBandPhysics_handleNaNAndBoundaryOffsetsCleanly() {
        val center = computeEdgeZoomPageTransform(0f)
        assertEquals(1f, center.scaleX, 0.0001f)
        assertEquals(1f, center.alpha, 0.0001f)
        assertEquals(0, center.cornerDp)

        val nanPage = computeEdgeZoomPageTransform(Float.NaN)
        assertEquals(1f, nanPage.scaleX, 0.0001f)
        assertEquals(0, nanPage.cornerDp)

        val leftNeighbor = computeEdgeZoomPageTransform(-0.5f)
        assertEquals(0f, leftNeighbor.pivotFractionX, 0.0001f)
        assertTrue(leftNeighbor.scaleX in 0.90f..1f)
        assertTrue(leftNeighbor.cornerDp in EdgeZoomCornerShapes.indices)

        val rightNeighbor = computeEdgeZoomPageTransform(0.5f)
        assertEquals(1f, rightNeighbor.pivotFractionX, 0.0001f)
        assertTrue(rightNeighbor.alpha in 0.70f..1f)

        val leftEdgePull = computePagerEdgeOverscrollZoom(-0.8f)
        assertTrue(leftEdgePull.isLeftEdge)
        assertEquals(0f, leftEdgePull.pivotFractionX, 0.0001f)
        assertTrue(leftEdgePull.scaleX > 1f)
        assertTrue(leftEdgePull.edgeGlowAlpha > 0f)

        val infOverscroll = computePagerEdgeOverscrollZoom(Float.POSITIVE_INFINITY)
        assertEquals(1f, infOverscroll.scaleX, 0.0001f)
        assertEquals(0f, infOverscroll.edgeGlowAlpha, 0.0001f)

        assertEquals(0f, computeNavRubberBandSlot(-1f, 0f), 0.0001f)
        assertTrue(computeNavRubberBandSlot(-0.5f, 3f) < 0f)
        assertTrue(computeNavRubberBandSlot(3.5f, 3f) > 3f)
        assertEquals(1f, computeNavDockEdgeZoom(Float.NaN, 3f, 0f).scaleX, 0.0001f)
    }

    @Test
    fun obsidianSwitch_respectsReducedMotionAndTogglesCleanly() {
        var checked by mutableStateOf(false)
        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    ObsidianSwitch(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        modifier = Modifier.testTag("m3_reduced_switch")
                    )
                }
            }
        }
        val switchNode = composeTestRule.onNodeWithTag("m3_reduced_switch")
        switchNode.assertIsDisplayed()
        switchNode.performClick()
        composeTestRule.waitForIdle()
        assertTrue(checked)
        switchNode.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        )
    }

    @Test
    fun localReducedMotion_propagatesAcrossMotionPrimitivesAndControls() {
        var resolvedReduced = false
        var isPlaying by mutableStateOf(false)
        var isFavorite by mutableStateOf(false)
        var toggleCount = 0

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    androidx.compose.foundation.layout.Column {
                        resolvedReduced = isObsidianReducedMotion()
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .pressScale(scaleDown = 0.9f, onClick = { toggleCount++ })
                                .staggeredListItemEnter(index = 0)
                                .testTag("reduced_press_target")
                        )
                        AnimatedPlayPauseIcon(isPlaying = isPlaying)
                        AnimatedFavoriteIcon(
                            isFavorite = isFavorite,
                            activeTint = Color.Red,
                            inactiveTint = Color.Gray
                        )
                        FullPlayerDominantPlayButton(
                            isPlaying = isPlaying,
                            loadingType = PlaybackLoadingType.NONE,
                            playBtnSize = 68.dp,
                            playIconSize = 34.dp,
                            dynamicPrimaryColor = Color.Cyan,
                            onTogglePlayPause = { isPlaying = !isPlaying }
                        )
                        AnimatedVinylRecordPlatter(isPlaying = true)
                    }
                }
            }
        }

        assertTrue(resolvedReduced)
        composeTestRule.onNodeWithTag("reduced_press_target").performClick()
        assertEquals(1, toggleCount)

        composeTestRule.runOnUiThread {
            isPlaying = true
            isFavorite = true
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Favorited").assertIsDisplayed()
        composeTestRule.onNodeWithTag("full_player_play_pause").performClick()
        composeTestRule.waitForIdle()
        assertFalse(isPlaying)
    }

    @Test
    fun rapidToggleAndTrackSwitches_doNotDesyncSwitchNavOrCarousel() {
        var checked by mutableStateOf(false)
        var activeTab by mutableIntStateOf(0)
        var currentTrack by mutableStateOf(sampleTrack(1L, "Track One"))
        var isPlaying by mutableStateOf(false)

        val navItems = listOf(
            ObsidianNavItem(AppTab.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
            ObsidianNavItem(AppTab.LIBRARY, "Library", Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic, "nav_library")
        )

        composeTestRule.setContent {
            ObsidianTheme {
                val appColors = ObsidianTheme.colors
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { navItems.size })

                androidx.compose.foundation.layout.Column {
                    ObsidianSwitch(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        modifier = Modifier.testTag("glass_switch_test")
                    )
                    ObsidianSlidingBottomNavBar(
                        items = navItems,
                        pagerState = pagerState,
                        activeIndex = activeTab,
                        appColors = appColors,
                        onSelectTab = { tab -> activeTab = tab.ordinal }
                    )
                    ArtworkCarousel(
                        currentTrack = currentTrack,
                        previousTrack = sampleTrack(2L, "Track Zero"),
                        nextTrack = sampleTrack(3L, "Track Two"),
                        onPlayNext = { currentTrack = sampleTrack(3L, "Track Two") },
                        onPlayPrevious = { currentTrack = sampleTrack(2L, "Track Zero") },
                        isPlaying = isPlaying,
                        appColors = appColors
                    )
                }
            }
        }

        repeat(4) {
            composeTestRule.onNodeWithTag("glass_switch_test").performClick()
            composeTestRule.runOnUiThread {
                activeTab = (activeTab + 1) % 2
                isPlaying = !isPlaying
                currentTrack = sampleTrack(10L + it, "Track $it")
            }
        }
        composeTestRule.waitForIdle()

        assertFalse(checked)
        composeTestRule.onNodeWithTag("glass_switch_test").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)
        )
        composeTestRule.onNodeWithTag("nav_home").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_library").assertIsDisplayed()
    }
}
