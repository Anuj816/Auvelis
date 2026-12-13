package com.anuj.obsidian

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.ObsidianSwitch
import com.anuj.obsidian.ui.screens.settings.SettingsStudioToggleRow
import com.anuj.obsidian.ui.theme.ObsidianTheme
import org.junit.Assert.assertFalse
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
class LiquidGlassSwitchTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun obsidianLiquidGlassSwitch_togglesStateAndSatisfiesAccessibilityTouchTarget() {
        var isChecked by mutableStateOf(false)

        composeTestRule.setContent {
            ObsidianTheme {
                ObsidianSwitch(
                    checked = isChecked,
                    onCheckedChange = { isChecked = it },
                    modifier = Modifier.testTag("liquid_switch_under_test")
                )
            }
        }

        val node = composeTestRule.onNodeWithTag("liquid_switch_under_test")
        node.assertIsDisplayed()
        node.assertIsEnabled()
        node.assertIsOff()
        node.assertWidthIsAtLeast(48.dp)
        node.assertHeightIsAtLeast(48.dp)

        node.performClick()
        composeTestRule.mainClock.advanceTimeBy(160L)
        composeTestRule.waitForIdle()

        assertTrue(isChecked)
        node.assertIsOn()

        node.performClick()
        composeTestRule.mainClock.advanceTimeBy(160L)
        composeTestRule.waitForIdle()

        assertFalse(isChecked)
        node.assertIsOff()
    }

    @Test
    fun obsidianLiquidGlassSwitch_disabledStateBlocksInteractionAndReducedMotionRenders() {
        var isChecked by mutableStateOf(true)

        composeTestRule.setContent {
            ObsidianTheme {
                CompositionLocalProvider(
                    LocalReducedMotion provides true
                ) {
                    ObsidianSwitch(
                        checked = isChecked,
                        enabled = false,
                        onCheckedChange = { isChecked = it },
                        modifier = Modifier.testTag("liquid_switch_disabled")
                    )
                }
            }
        }

        val node = composeTestRule.onNodeWithTag("liquid_switch_disabled")
        node.assertIsDisplayed()
        node.assertIsNotEnabled()
        node.assertIsOn()
        node.performClick()
        composeTestRule.waitForIdle()
        assertTrue(isChecked)
    }

    @Test
    fun settingsStudioToggleRow_togglesViaLiquidGlassSwitchAndRowClick() {
        var rowChecked by mutableStateOf(false)

        composeTestRule.setContent {
            ObsidianTheme {
                SettingsStudioToggleRow(
                    title = "Enable Studio Surface",
                    description = "Material 3 tonal controls",
                    checked = rowChecked,
                    onCheckedChange = { rowChecked = it },
                    badge = "STUDIO",
                    switchTestTag = "studio_row_switch"
                )
            }
        }

        composeTestRule.onNodeWithText("Enable Studio Surface").assertIsDisplayed()
        val switchNode = composeTestRule.onNodeWithTag("studio_row_switch")
        switchNode.assertIsOff()

        switchNode.performClick()
        composeTestRule.mainClock.advanceTimeBy(120L)
        composeTestRule.waitForIdle()
        assertTrue(rowChecked)
        switchNode.assertIsOn()

        composeTestRule.onNodeWithText("Enable Studio Surface").performClick()
        composeTestRule.mainClock.advanceTimeBy(120L)
        composeTestRule.waitForIdle()
        assertFalse(rowChecked)
        switchNode.assertIsOff()
    }
}
