package com.anuj.obsidian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.screens.ObsidianSongCard
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LibraryMultiSelectAndGlassTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun obsidianSongCard_supportsLongPressMultiSelectAndTogglesSelectionIndicator() {
        val sampleTrack = DownloadedTrack(
            id = 42L,
            title = "Midnight Glass",
            artist = "Obsidian Artist",
            album = "Studio Master",
            durationSeconds = 248,
            format = "flac",
            sampleRate = "96 kHz",
            bitDepth = "24-bit"
        )
        var inSelectionMode by mutableStateOf(false)
        var isSelected by mutableStateOf(false)
        var playedCount = 0

        composeTestRule.setContent {
            ObsidianTheme {
                ObsidianSongCard(
                    track = sampleTrack,
                    isPlaying = false,
                    inSelectionMode = inSelectionMode,
                    isSelected = isSelected,
                    onSelectTrack = {
                        if (inSelectionMode) {
                            isSelected = !isSelected
                        } else {
                            playedCount++
                        }
                    },
                    onLongPressTrack = {
                        inSelectionMode = true
                        isSelected = true
                    },
                    onToggleFavorite = {},
                    onOptionsClicked = {},
                    modifier = Modifier.testTag("song_card_multi_select")
                )
            }
        }

        val card = composeTestRule.onNodeWithTag("song_card_multi_select")
        card.assertIsDisplayed()
        composeTestRule.onNodeWithText("Midnight Glass").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Favorite").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Options").assertIsDisplayed()

        // Normal tap triggers playback when not in selection mode
        card.performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, playedCount)
        assertFalse(inSelectionMode)

        // Long-press enters multi-select mode and selects the track
        card.performTouchInput { longClick() }
        composeTestRule.waitForIdle()
        assertTrue(inSelectionMode)
        assertTrue(isSelected)
        composeTestRule.onNodeWithContentDescription("Selected").assertIsDisplayed()

        // Tapping again while in selection mode toggles selection cleanly
        card.performClick()
        composeTestRule.waitForIdle()
        assertFalse(isSelected)
        composeTestRule.onNodeWithContentDescription("Select").assertIsDisplayed()
    }

    @Test
    fun obsidianTheme_providesMaterial3TonalSurfaceHierarchyFromSettings() {
        var resolvedPalette: AppThemePalette? = null
        var settingsState by mutableStateOf(
            AppSettings(
                themeMode = "tinted",
                themePreset = "velvet"
            )
        )

        composeTestRule.setContent {
            ObsidianTheme(settings = settingsState) {
                resolvedPalette = ObsidianTheme.colors
            }
        }
        composeTestRule.waitForIdle()
        val normalPalette = requireNotNull(resolvedPalette)
        assertNotEquals(normalPalette.background, normalPalette.surfaceCard)
        assertNotEquals(normalPalette.surfaceCard, normalPalette.surfaceElevated)

        settingsState = settingsState.copy(themeMode = "pitch_black")
        composeTestRule.waitForIdle()
        val amoledPalette = requireNotNull(resolvedPalette)
        assertEquals(androidx.compose.ui.graphics.Color.Black, amoledPalette.background)
        assertNotEquals(amoledPalette.background, amoledPalette.surfaceCard)
    }
}
