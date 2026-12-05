package com.anuj.obsidian

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.anuj.obsidian.ui.theme.ObsidianTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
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
class GreetingScreenshotTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun obsidianHeader_displaysBrandingAndDispatchesActions() {
    var recognitionClicked = false
    var settingsClicked = false

    composeTestRule.setContent {
      ObsidianTheme {
        Box(modifier = Modifier.width(360.dp)) {
          ObsidianHeader(
            currentTab = com.anuj.obsidian.ui.AppTab.HOME,
            isPlaying = true,
            onOpenRecognition = { recognitionClicked = true },
            onOpenSettings = { settingsClicked = true }
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onRoot().assertExists()
    val titleBounds = composeTestRule.onNodeWithText("Home").assertIsDisplayed().getUnclippedBoundsInRoot()
    val idBounds = composeTestRule.onNodeWithTag("header_song_recognition_btn").getUnclippedBoundsInRoot()
    val dspBounds = composeTestRule.onNodeWithTag("header_dsp_settings_btn").getUnclippedBoundsInRoot()
    assertTrue("Title should sit strictly left of ID button", titleBounds.right <= idBounds.left)
    assertTrue("ID button should sit strictly left of DSP button", idBounds.right <= dspBounds.left)

    composeTestRule.onNodeWithTag("header_song_recognition_btn").performClick()
    composeTestRule.onNodeWithTag("header_dsp_settings_btn").performClick()
    assertTrue(recognitionClicked)
    assertTrue(settingsClicked)
  }

  @Test
  fun obsidianHeader_displaysObsidianBrandOnSettingsTab() {
    composeTestRule.setContent {
      ObsidianTheme {
        Box(modifier = Modifier.width(360.dp)) {
          ObsidianHeader(
            currentTab = com.anuj.obsidian.ui.AppTab.SETTINGS,
            isPlaying = false,
            onOpenSettings = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Obsidian").assertIsDisplayed()
  }
}

