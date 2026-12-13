package com.anuj.obsidian

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.ui.haptics.ObsidianHapticEvent
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ObsidianHapticServiceTest {

    private class RecordingView(context: Context) : View(context) {
        val performedConstants = mutableListOf<Int>()
        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            performedConstants += feedbackConstant
            return true
        }
    }

    @Before
    fun setUp() {
        ObsidianHapticService.resetForTest()
    }

    @After
    fun tearDown() {
        ObsidianHapticService.resetForTest()
    }

    @Test
    fun `resolves API-appropriate HapticFeedbackConstants across Android versions`() {
        // Play/Pause: TOGGLE_ON / TOGGLE_OFF on API 34+, CONTEXT_CLICK on API < 34
        assertEquals(
            HapticFeedbackConstants.TOGGLE_ON,
            ObsidianHapticService.resolvePlayPauseConstant(true, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            HapticFeedbackConstants.TOGGLE_OFF,
            ObsidianHapticService.resolvePlayPauseConstant(false, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            HapticFeedbackConstants.CONTEXT_CLICK,
            ObsidianHapticService.resolvePlayPauseConstant(true, Build.VERSION_CODES.TIRAMISU)
        )

        // Seek scrub detents & commit
        assertEquals(
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK,
            ObsidianHapticService.resolveSeekDetentConstant(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            ObsidianHapticService.resolveSeekDetentConstant(Build.VERSION_CODES.TIRAMISU)
        )
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            ObsidianHapticService.resolveSeekCommitConstant(Build.VERSION_CODES.R)
        )
        assertEquals(
            HapticFeedbackConstants.CONTEXT_CLICK,
            ObsidianHapticService.resolveSeekCommitConstant(Build.VERSION_CODES.Q)
        )

        // Track transitions: manual vs auto-advance
        assertEquals(
            HapticFeedbackConstants.SEGMENT_TICK,
            ObsidianHapticService.resolveTrackTransitionConstant(isManual = true, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            ObsidianHapticService.resolveTrackTransitionConstant(isManual = false, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
    }

    @Test
    fun `dispatches HapticFeedbackConstants on attached view with debouncing and seek detents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hostView = RecordingView(context)
        val capturedEvents = mutableListOf<Pair<ObsidianHapticEvent, Int>>()
        var fakeClockMs = 1_000L

        ObsidianHapticService.clockProvider = { fakeClockMs }
        ObsidianHapticService.attachHostView(hostView)
        ObsidianHapticService.setDispatchObserverForTest { event, constant, _ ->
            capturedEvents += event to constant
        }

        // 1. Play/pause respects cooldown window
        assertTrue(ObsidianHapticService.onPlayPause(isPlayingAfterToggle = true))
        fakeClockMs += 10L
        assertFalse(ObsidianHapticService.onPlayPause(isPlayingAfterToggle = false))
        fakeClockMs += 50L
        assertTrue(ObsidianHapticService.onPlayPause(isPlayingAfterToggle = false))

        // 2. Seek start + quantized scrub detents + seek commit
        assertTrue(ObsidianHapticService.onSeekStart(initialFraction = 0.10f))
        fakeClockMs += 50L
        // Tiny sub-detent move (< 3.5%) should not fire
        assertFalse(ObsidianHapticService.onSeekScrubProgress(0.11f))
        // Detent move (>= 3.5%) fires once cooldown satisfied
        assertTrue(ObsidianHapticService.onSeekScrubProgress(0.15f))
        // Immediately moving again within 38ms cooldown is debounced
        fakeClockMs += 12L
        assertFalse(ObsidianHapticService.onSeekScrubProgress(0.25f))
        // After cooldown with sufficient delta, detent fires again
        fakeClockMs += 40L
        assertTrue(ObsidianHapticService.onSeekScrubProgress(0.32f))
        fakeClockMs += 50L
        assertTrue(ObsidianHapticService.onSeekCommit())

        // 3. Track transition debounces automatic reactive callback right after manual skip
        assertTrue(ObsidianHapticService.onTrackTransition(isManual = true))
        fakeClockMs += 25L
        assertFalse(ObsidianHapticService.onTrackTransition(isManual = false))
        fakeClockMs += 150L
        assertTrue(ObsidianHapticService.onTrackTransition(isManual = false))

        assertEquals(8, hostView.performedConstants.size)
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, capturedEvents[0].second)
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, capturedEvents[1].second)
        assertEquals(ObsidianHapticEvent.SEEK_START, capturedEvents[2].first)
        assertEquals(ObsidianHapticEvent.SEEK_DETENT, capturedEvents[3].first)
        assertEquals(ObsidianHapticEvent.SEEK_DETENT, capturedEvents[4].first)
        assertEquals(ObsidianHapticEvent.SEEK_COMMIT, capturedEvents[5].first)
        assertEquals(ObsidianHapticEvent.TRACK_TRANSITION_MANUAL, capturedEvents[6].first)
        assertEquals(ObsidianHapticEvent.TRACK_TRANSITION_AUTO, capturedEvents[7].first)
    }

    @Test
    fun `disabled state and detached host view fail safely without throwing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hostView = RecordingView(context)

        // Detached view returns false cleanly
        assertFalse(ObsidianHapticService.onPlayPause(isPlayingAfterToggle = true))

        // Disabled service never invokes host view
        ObsidianHapticService.attachHostView(hostView)
        ObsidianHapticService.setEnabled(false)
        assertFalse(ObsidianHapticService.onPlayPause(isPlayingAfterToggle = true))
        assertFalse(ObsidianHapticService.onSeekCommit())
        assertFalse(ObsidianHapticService.onTrackTransition(isManual = true))
        assertTrue(hostView.performedConstants.isEmpty())
    }
}
