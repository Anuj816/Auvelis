package com.anuj.obsidian

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toTrackIdentity
import com.anuj.obsidian.data.model.toTrackLocation
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.components.ObsidianInlineQueueView
import com.anuj.obsidian.ui.player.QueueSessionHelper
import com.anuj.obsidian.ui.theme.ObsidianTheme
import org.junit.Assert.assertEquals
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
class QueueSessionHelperAndUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(id: Long, title: String, durationSec: Int) = DownloadedTrack(
        id = id,
        title = title,
        artist = "Obsidian Studio",
        album = "Reference",
        durationSeconds = durationSec,
        format = "flac",
        sampleRate = "96 kHz",
        bitDepth = "24-bit"
    )

    private fun sampleEntry(
        track: DownloadedTrack,
        entryId: String = java.util.UUID.randomUUID().toString()
    ) = QueueEntry(
        entryId = entryId,
        trackIdentity = track.toTrackIdentity(),
        location = track.toTrackLocation(),
        track = track
    )

    @Test
    fun computeRemainingPlaybackMs_scalesRemainingDurationByPlaybackSpeed() {
        val current = sampleTrack(1L, "Opening", 120)
        val queue = listOf(sampleEntry(sampleTrack(2L, "Second", 180)))
        val upcoming = listOf(sampleEntry(sampleTrack(3L, "Third", 120)))

        // Remaining on current: 90s; queue: 180s; upcoming: 120s => 390s = 390_000 ms
        val remaining1x = QueueSessionHelper.computeRemainingPlaybackMs(
            currentTrack = current,
            currentPositionMs = 30_000L,
            queueEntries = queue,
            upcomingEntries = upcoming,
            playbackSpeed = 1.0f
        )
        assertEquals(390_000L, remaining1x)

        // At 1.5x speed => 390_000 / 1.5 = 260_000 ms
        val remaining15x = QueueSessionHelper.computeRemainingPlaybackMs(
            currentTrack = current,
            currentPositionMs = 30_000L,
            queueEntries = queue,
            upcomingEntries = upcoming,
            playbackSpeed = 1.5f
        )
        assertEquals(260_000L, remaining15x)

        assertEquals(
            0L,
            QueueSessionHelper.computeRemainingPlaybackMs(
                currentTrack = null,
                currentPositionMs = 0L,
                queueEntries = emptyList(),
                upcomingEntries = emptyList(),
                playbackSpeed = 1.0f
            )
        )
    }

    @Test
    fun formatFinishClockTime_formatsExpectedWallClockString() {
        assertEquals("", QueueSessionHelper.formatFinishClockTime(0L))
        val formatted24 = QueueSessionHelper.formatFinishClockTime(
            remainingMs = 15 * 60_000L,
            nowEpochMs = 1_700_000_000_000L,
            is24Hour = true
        )
        assertTrue(formatted24.startsWith("Ends "))
        assertTrue(formatted24.contains(":"))
    }

    @Test
    fun obsidianInlineQueueView_displaysFinishClockAndSupportsUndoBannerAction() {
        val current = sampleTrack(10L, "Active Track", 200)
        val queued = listOf(sampleEntry(sampleTrack(11L, "Next Track", 240)))
        var undoClicks = 0

        composeTestRule.setContent {
            ObsidianTheme {
                ObsidianInlineQueueView(
                    currentTrack = current,
                    isPlaying = true,
                    queueEntries = queued,
                    upcomingEntries = emptyList(),
                    isShuffle = false,
                    autoplayMode = AutoplayMode.REPEAT_ALL,
                    isAudioMixEnabled = false,
                    audioMixDurationSec = 6f,
                    accentColor = Color(0xFF00E5FF),
                    estimatedFinishTime = "Ends 6:42 PM",
                    queueUndoLabel = "Cleared queue",
                    onUndoQueueAction = { undoClicks++ },
                    onDismissQueueUndo = {}
                )
            }
        }

        composeTestRule.onNodeWithText("1 songs • Ends 6:42 PM • Looping").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inline_queue_undo_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cleared queue").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inline_queue_undo_btn").performClick()
        assertEquals(1, undoClicks)
    }

    @Test
    fun obsidianInlineQueueView_handlesDuplicateEntryIdsWithoutCrash() {
        val current = sampleTrack(10L, "Active Track", 200)
        val duplicateQueued = listOf(
            sampleEntry(sampleTrack(11L, "Dup A", 180), entryId = "dup-1"),
            sampleEntry(sampleTrack(12L, "Dup B", 190), entryId = "dup-1")
        )
        val duplicateUpcoming = listOf(
            sampleEntry(sampleTrack(13L, "Up A", 200), entryId = "up-dup"),
            sampleEntry(sampleTrack(14L, "Up B", 210), entryId = "up-dup")
        )

        composeTestRule.setContent {
            ObsidianTheme {
                ObsidianInlineQueueView(
                    currentTrack = current,
                    isPlaying = false,
                    queueEntries = duplicateQueued,
                    upcomingEntries = duplicateUpcoming,
                    isShuffle = false,
                    autoplayMode = AutoplayMode.REPEAT_ALL,
                    isAudioMixEnabled = false,
                    audioMixDurationSec = 4f,
                    accentColor = Color(0xFF00E5FF)
                )
            }
        }

        composeTestRule.onNodeWithText("Dup A").assertIsDisplayed()
    }

    @Test
    fun selectSongsForQueueSheet_handlesZeroIdTracksWithoutDuplicateKeyCrash() {
        val zeroIdTracks = listOf(
            sampleTrack(0L, "Unsaved Track Alpha", 180).copy(localFilePath = "/music/alpha.flac"),
            sampleTrack(0L, "Unsaved Track Beta", 200).copy(localFilePath = "/music/beta.flac")
        )

        composeTestRule.setContent {
            ObsidianTheme {
                com.anuj.obsidian.ui.components.SelectSongsForQueueSheet(
                    allTracks = zeroIdTracks,
                    onAddNext = {},
                    onAddEnd = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Unsaved Track Alpha").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unsaved Track Beta").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unsaved Track Alpha").performClick()
        composeTestRule.onNodeWithText("1 selected").assertIsDisplayed()
    }

    @Test
    fun androidSystemVolumeController_rendersSafelyWithoutRangeCrash() {
        composeTestRule.setContent {
            ObsidianTheme {
                com.anuj.obsidian.ui.components.AndroidSystemVolumeController(
                    appColors = ObsidianTheme.colors,
                    showRotaryDial = true
                )
            }
        }

        composeTestRule.onNodeWithTag("android_volume_slider").assertIsDisplayed()
    }

    @Test
    fun getActiveThemePalette_computesHighContrastForegroundsForDarkBlueAccent() {
        val settings = com.anuj.obsidian.data.model.AppSettings(
            themePreset = "custom",
            customPrimaryColor = 0xFF1A2AFFL,
            customSecondaryColor = 0xFF00E5FFL,
            customBackgroundColor = 0xFF060709L
        )
        val palette = com.anuj.obsidian.ui.theme.getActiveThemePalette(settings)
        assertTrue(
            "Dark blue primary must resolve to bright onPrimary text",
            palette.onPrimary.luminance() > 0.8f
        )
        assertTrue(
            "Dark blue primary must boost primaryLight for dark glass readability",
            palette.primaryLight.luminance() > 0.25f
        )
    }

    @Test
    fun searchResultCard_rendersMetadataAndActionButtonsCleanly() {
        val item = com.anuj.obsidian.data.model.SearchResultItem(
            id = "spotify_track_1",
            title = "tres veinte",
            artist = "Milo Mae, Deep Nao",
            album = "tres veinte",
            durationSeconds = 195,
            coverUrl = "",
            isMetadataOnly = true
        )
        composeTestRule.setContent {
            ObsidianTheme {
                com.anuj.obsidian.ui.screens.SearchResultCard(
                    item = item,
                    isDownloaded = false,
                    onPlay = {},
                    onDownload = {},
                    onAddToQueue = {},
                    onStartArtistRadio = {}
                )
            }
        }

        composeTestRule.onNodeWithText("tres veinte").assertIsDisplayed()
        composeTestRule.onNodeWithTag("play_track_spotify_track_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("download_track_spotify_track_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_actions_track_spotify_track_1").performClick()
        composeTestRule.onNodeWithTag("queue_track_spotify_track_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("radio_track_spotify_track_1").assertIsDisplayed()
    }
}
