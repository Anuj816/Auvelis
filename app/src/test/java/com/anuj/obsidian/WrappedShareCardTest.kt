package com.anuj.obsidian

import android.content.Intent
import android.net.Uri
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.WrappedPeriod
import com.anuj.obsidian.ui.screens.buildWrappedImageShareIntent
import com.anuj.obsidian.ui.screens.buildWrappedShareCardStats
import com.anuj.obsidian.ui.screens.clearSharedRecapFiles
import com.anuj.obsidian.ui.screens.wrappedShareFileName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class WrappedShareCardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun track() = DownloadedTrack(
        id = 1L,
        title = "Night Drive",
        artist = "Aurora Lane",
        album = "Neon Rooms",
        durationSeconds = 210
    )

    @Test
    fun shareFileName_isTimestampedPng() {
        assertEquals("auvelis_wrapped_1729000000000.png", wrappedShareFileName(1_729_000_000_000L))
        assertNotEquals(
            wrappedShareFileName(1_729_000_000_000L),
            wrappedShareFileName(1_729_000_000_001L)
        )
    }

    @Suppress("DEPRECATION")
    @Test
    fun imageShareIntent_carriesPngStreamGrantAndClipData() {
        val uri = Uri.parse("content://com.anuj.auvelis.fileprovider/shared_recap/auvelis_wrapped_1.png")
        val intent = buildWrappedImageShareIntent(uri, "My Auvelis Wrapped")

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("image/png", intent.type)
        assertEquals(uri, intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("My Auvelis Wrapped", intent.getStringExtra(Intent.EXTRA_SUBJECT))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        // The clip data is what actually carries the read grant to the receiver.
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
    }

    @Test
    fun clearSharedRecapFiles_emptiesOnlyTheRecapDirectory() {
        val recapDir = tempFolder.newFolder("shared_recap")
        val otherDir = tempFolder.newFolder("other")
        File(recapDir, "old.png").writeText("old")
        File(recapDir, "older.png").writeText("older")
        val untouched = File(otherDir, "keep.png").apply { writeText("keep") }

        clearSharedRecapFiles(recapDir)

        assertTrue(recapDir.listFiles().isNullOrEmpty())
        assertTrue(untouched.exists())
    }

    @Test
    fun cardStats_keepOnlyValuesTheSummaryActuallyHas() {
        val full = buildWrappedShareCardStats(
            AnalyticsSummary(
                hasEnoughData = true,
                period = WrappedPeriod.LAST_7_DAYS,
                totalListeningDurationMinutes = 95L,
                totalPlays = 1234,
                uniqueTracksPlayed = 12,
                uniqueArtistsPlayed = 3,
                topArtist = "Aurora Lane",
                topArtistPlays = 21,
                topTrack = track() to 9,
                losslessPurityPercent = 64
            )
        )
        assertEquals("7 Days", full.periodLabel)
        assertEquals("1h 35m", full.minutes)
        assertEquals("1,234", full.plays)
        assertEquals("12", full.songs)
        assertEquals("3", full.artists)
        assertEquals("Aurora Lane", full.topArtist)
        assertEquals("21", full.topArtistPlays)
        assertEquals("Night Drive", full.topTrack)
        assertEquals("Aurora Lane", full.topTrackArtist)
        assertEquals("9", full.topTrackPlays)
        assertEquals(64, full.purityPercent)

        val sparse = buildWrappedShareCardStats(AnalyticsSummary(hasEnoughData = true))
        assertNull(sparse.minutes)
        assertNull(sparse.plays)
        assertNull(sparse.songs)
        assertNull(sparse.artists)
        assertNull(sparse.topArtist)
        assertNull(sparse.topArtistPlays)
        assertNull(sparse.topTrack)
        assertNull(sparse.topTrackArtist)
        assertNull(sparse.topTrackPlays)
        assertEquals(0, sparse.purityPercent)
    }
}
