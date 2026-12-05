package com.anuj.obsidian

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.repository.PlaylistIoHelper
import com.anuj.obsidian.ui.components.EqualizerSliders
import com.anuj.obsidian.ui.components.ObsidianSwitch
import com.anuj.obsidian.ui.screens.AlbumGrid
import com.anuj.obsidian.ui.screens.ArtistGrid
import com.anuj.obsidian.ui.screens.GenreGrid
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class CrashHardeningAuditTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(id: Long, title: String) = DownloadedTrack(
        id = id,
        title = title,
        artist = "Obsidian Artist",
        album = "Obsidian Album",
        durationSeconds = 210,
        format = "flac",
        sampleRate = "96 kHz",
        bitDepth = "24-bit"
    )

    @Test
    fun applicationScope_hasCoroutineExceptionHandlerInstalled() {
        val handler = ObsidianApplication.applicationScope.coroutineContext[CoroutineExceptionHandler]
        assertNotNull("ObsidianApplication.applicationScope must install a CoroutineExceptionHandler", handler)
    }

    @Test
    fun coroutineExceptionHandler_capturesRuntimeFailureWithoutCrashingAndIgnoresCancellation() = runBlocking {
        val beforeCount = ObsidianCrashLogger.getLogs().size
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + ObsidianCrashLogger.coroutineExceptionHandler("AuditUnitTest")
        )

        val cancelJob = scope.launch {
            throw CancellationException("Normal coroutine cancellation")
        }
        cancelJob.join()
        assertEquals(
            "CancellationException should not pollute crash logs",
            beforeCount,
            ObsidianCrashLogger.getLogs().size
        )

        val crashJob = scope.launch {
            throw IllegalStateException("Simulated uncaught coroutine failure")
        }
        crashJob.join()
        assertTrue(
            "Real uncaught coroutine exception should be logged instead of crashing process",
            ObsidianCrashLogger.getLogs().size > beforeCount
        )
    }

    @Test
    fun playlistIoHelper_readPlaylistFromInvalidUri_returnsEmptyInsteadOfThrowing() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bogusUri = Uri.parse("content://com.anuj.obsidian.nonexistent.provider/missing.m3u")
        val parsed = PlaylistIoHelper.readPlaylistFromUri(context, bogusUri, "missing.m3u")
        assertTrue("Invalid/revoked SAF URI must gracefully return emptyList", parsed.isEmpty())
    }

    @Test
    fun equalizerSliders_handlesOutOfRangeAndNonFiniteGainsWithoutCrashing() {
        val corruptGains = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            -999f,
            999f,
            0f,
            12.5f,
            -18.3f,
            Float.NaN,
            3.0f
        )
        composeTestRule.setContent {
            ObsidianTheme {
                EqualizerSliders(
                    gains = corruptGains,
                    enabled = true,
                    onBandChange = { _, _ -> }
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun materialSurfaceAndSwitch_handleOutOfRangeAndNaNAccentBlendWithoutCrashing() {
        composeTestRule.setContent {
            ObsidianTheme {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.obsidianMaterialSurface(
                        accentTint = ObsidianTheme.colors.primary,
                        accentBlend = Float.NaN
                    )
                ) {
                    ObsidianSwitch(
                        checked = true,
                        onCheckedChange = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun albumGrid_rendersDuplicateAlbumKeysWithoutCrashing() {
        val track = sampleTrack(1L, "Echoes")
        val duplicateAlbums = listOf(
            AlbumInfo("Greatest Hits", "Unknown", "", "2024", listOf(track)),
            AlbumInfo("Greatest Hits", "Unknown", "", "2024", listOf(track))
        )

        composeTestRule.setContent {
            ObsidianTheme {
                AlbumGrid(albums = duplicateAlbums, onSelectAlbum = {})
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithText("Greatest Hits").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun artistGrid_rendersDuplicateArtistKeysWithoutCrashing() {
        val track = sampleTrack(1L, "Echoes")
        val duplicateArtists = listOf(
            ArtistInfo("Various Artists", 1, listOf(track)),
            ArtistInfo("Various Artists", 1, listOf(track))
        )

        composeTestRule.setContent {
            ObsidianTheme {
                ArtistGrid(artists = duplicateArtists, onSelectArtist = {})
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithText("Various Artists").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun genreGrid_rendersDuplicateGenreKeysWithoutCrashing() {
        val track = sampleTrack(1L, "Echoes")
        val duplicateGenres = listOf(
            GenreInfo("Electronic", listOf(track)),
            GenreInfo("Electronic", listOf(track))
        )

        composeTestRule.setContent {
            ObsidianTheme {
                GenreGrid(genres = duplicateGenres, onSelectGenre = {})
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithText("Electronic").fetchSemanticsNodes().isNotEmpty())
    }
}
