package com.anuj.obsidian

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.ObsidianInlineQueueView
import com.anuj.obsidian.ui.components.QueueFilterHelper
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class QueueScrollAndDateSortTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun makeTrack(
        id: Long,
        title: String,
        dateAddedTimestamp: Long,
        trackNumber: Int = 1,
        path: String = "/music/$id.flac",
        tagsLoaded: Boolean = true
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album",
        durationSeconds = 210,
        format = "FLAC",
        bitDepth = "24-bit",
        sampleRate = "96 kHz",
        bitrateKbps = 2400,
        albumArtUrl = "",
        localFilePath = path,
        fileSizeMb = 24f,
        lyrics = "",
        isrc = "",
        releaseDate = "2025",
        genre = "Electronic",
        trackNumber = trackNumber,
        providerSource = "MediaStore",
        isFavorite = false,
        dateAddedTimestamp = dateAddedTimestamp,
        tagsLoaded = tagsLoaded
    )

    @Test
    fun resolveTrackDateAddedMs_usesRealHistoricalTimestampsNeverNow() {
        val nowMs = 1_796_000_000_000L // Dec 2026
        val jan2024Sec = 1_704_067_200L
        val jun2025Sec = 1_748_736_000L
        val mar2023Ms = 1_677_628_800_000L

        // MediaStore DATE_ADDED (seconds) is preserved accurately in ms
        assertEquals(
            jan2024Sec * 1000L,
            LibraryScannerRepository.resolveTrackDateAddedMs(
                mediaStoreDateAddedRaw = jan2024Sec,
                mediaStoreDateModifiedRaw = 1_677_628_800L, // older mtime from 2023
                fileLastModifiedMs = mar2023Ms,
                fallbackNowMs = nowMs
            )
        )

        // When externally modified later than DATE_ADDED, picks the newer file timestamp (not nowMs)
        assertEquals(
            jun2025Sec * 1000L,
            LibraryScannerRepository.resolveTrackDateAddedMs(
                mediaStoreDateAddedRaw = jan2024Sec,
                mediaStoreDateModifiedRaw = jun2025Sec,
                fallbackNowMs = nowMs
            )
        )

        // Direct folder / SAF scans preserve real file.lastModified()
        assertEquals(
            mar2023Ms,
            LibraryScannerRepository.resolveTrackDateAddedMs(
                fileLastModifiedMs = mar2023Ms,
                fallbackNowMs = nowMs
            )
        )

        // Bogus future timestamps (> 24h ahead) and zero timestamps fall back cleanly
        val farFutureMs = nowMs + 10L * 86_400_000L
        assertEquals(
            nowMs,
            LibraryScannerRepository.resolveTrackDateAddedMs(
                mediaStoreDateAddedRaw = 0L,
                fileLastModifiedMs = farFutureMs,
                fallbackNowMs = nowMs
            )
        )
    }

    @Test
    fun dateAddedSort_newestFirstAndOldestFirstWithNaturalTieBreaking() {
        val tOld = makeTrack(1L, "Oldest Song", dateAddedTimestamp = 1_600_000_000_000L, trackNumber = 1)
        val tMidTrack1 = makeTrack(2L, "Album Opening", dateAddedTimestamp = 1_700_000_000_000L, trackNumber = 1)
        val tMidTrack2 = makeTrack(3L, "Album Second", dateAddedTimestamp = 1_700_000_000_000L, trackNumber = 2)
        val tNew = makeTrack(4L, "Brand New Release", dateAddedTimestamp = 1_750_000_000_000L, trackNumber = 1)

        val shuffledInput = listOf(tMidTrack2, tOld, tNew, tMidTrack1)

        // Descending = Newest First (Poweramp default), preserving Track 1 -> Track 2 for same timestamp
        val newestFirst = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = shuffledInput,
            sortMode = "DATE_ADDED",
            isDesc = true,
            folderFilter = null,
            query = "",
            quickFilter = "ALL"
        )
        assertEquals(listOf(4L, 2L, 3L, 1L), newestFirst.map { it.id })

        // Ascending = Oldest First, preserving Track 1 -> Track 2 for same timestamp
        val oldestFirst = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = shuffledInput,
            sortMode = "DATE_ADDED",
            isDesc = false,
            folderFilter = null,
            query = "",
            quickFilter = "ALL"
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), oldestFirst.map { it.id })
    }

    @Test
    fun scanLocalDirectory_repairsCorruptedScanTimeTimestampsWithoutResettingTagsLoaded() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val tempDir = File(context.cacheDir, "date_repair_test_${System.nanoTime()}").apply { mkdirs() }

        try {
            val olderFile = File(tempDir, "01 - Older Track.flac").apply { writeBytes(ByteArray(2048) { 1 }) }
            val newerFile = File(tempDir, "02 - Newer Track.flac").apply { writeBytes(ByteArray(2048) { 2 }) }
            val olderEpoch = 1_650_000_000_000L // Apr 2022
            val newerEpoch = 1_720_000_000_000L // Jul 2024
            olderFile.setLastModified(olderEpoch)
            newerFile.setLastModified(newerEpoch)

            // Simulate tracks previously saved with buggy scan-time System.currentTimeMillis()
            val buggyScanTime = System.currentTimeMillis()
            val trackDao = db.trackDao()
            trackDao.insertTracks(
                listOf(
                    makeTrack(
                        id = 0L,
                        title = "Older Track",
                        dateAddedTimestamp = buggyScanTime,
                        path = olderFile.absolutePath,
                        tagsLoaded = true
                    ).copy(fileSizeMb = olderFile.length() / (1024f * 1024f)),
                    makeTrack(
                        id = 0L,
                        title = "Newer Track",
                        dateAddedTimestamp = buggyScanTime - 10L, // inverted order from buggy scan
                        path = newerFile.absolutePath,
                        tagsLoaded = true
                    ).copy(fileSizeMb = newerFile.length() / (1024f * 1024f))
                )
            )

            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)
            scanner.scanLocalDirectory(tempDir, context, skipPermissionCheckForTesting = true)

            val repaired = trackDao.getAllTracksList()
            assertEquals(2, repaired.size)
            val repairedOlder = repaired.first { it.localFilePath == olderFile.absolutePath }
            val repairedNewer = repaired.first { it.localFilePath == newerFile.absolutePath }

            // Timestamps repaired to real filesystem mtime (within 2s filesystem granularity)
            assertTrue(kotlin.math.abs(repairedOlder.dateAddedTimestamp - olderFile.lastModified()) <= 2_000L)
            assertTrue(kotlin.math.abs(repairedNewer.dateAddedTimestamp - newerFile.lastModified()) <= 2_000L)
            assertTrue(repairedNewer.dateAddedTimestamp > repairedOlder.dateAddedTimestamp)
            // tagsLoaded MUST stay true so unchanged tracks don't trigger a tag extraction storm
            assertTrue(repairedOlder.tagsLoaded)
            assertTrue(repairedNewer.tagsLoaded)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun inlineQueue_scrollsHeaderButtonsOffscreenAndReachesVeryLastSong() {
        val current = makeTrack(1000L, "Now Playing Song", 1_750_000_000_000L)
        val upcoming = (1..120).map { idx ->
            makeTrack(idx.toLong(), "Queued Track $idx", 1_700_000_000_000L + idx * 1000L)
                .toQueueEntry()
                .copy(entryId = "up_$idx")
        }
        var capturedListState: LazyListState? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    val state = rememberLazyListState()
                    capturedListState = state
                    Box(modifier = Modifier.size(380.dp, 640.dp)) {
                        ObsidianInlineQueueView(
                            currentTrack = current,
                            isPlaying = true,
                            queueEntries = emptyList(),
                            upcomingEntries = upcoming,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            isAudioMixEnabled = false,
                            audioMixDurationSec = 6f,
                            accentColor = Color(0xFF9C6BFF),
                            showCompactHeader = true,
                            listState = state,
                            topHeaderSlot = {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(64.dp)
                                        .testTag("custom_queue_top_header")
                                ) {
                                    Text("Playing Queue")
                                }
                            },
                            bottomContentPadding = 120.dp
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        // At the top, header + 4-pill buttons + Continue Playing are all visible
        composeTestRule.onNodeWithTag("custom_queue_top_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_pill_audiomix").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_pill_shuffle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_pill_repeat").assertIsDisplayed()
        composeTestRule.onNodeWithTag("obsidian_pill_infinity").assertIsDisplayed()

        // Scroll all the way to the very last track in the 120-song queue
        val latch = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            CoroutineScope(Dispatchers.Main).launch {
                val totalItems = capturedListState?.layoutInfo?.totalItemsCount ?: 124
                capturedListState?.scrollToItem((totalItems - 1).coerceAtLeast(0))
                latch.countDown()
            }
        }
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        assertTrue(latch.await(2, TimeUnit.SECONDS))

        // Top header and 4-pill buttons MUST have scrolled completely offscreen
        composeTestRule.onNodeWithTag("custom_queue_top_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("obsidian_queue_header_artwork").assertDoesNotExist()
        composeTestRule.onNodeWithTag("obsidian_pill_audiomix").assertDoesNotExist()
        composeTestRule.onNodeWithTag("obsidian_pill_shuffle").assertDoesNotExist()

        // And the very last song (#120) MUST be completely visible
        composeTestRule.onNodeWithText("Queued Track 120").assertIsDisplayed()
    }

    @Test
    fun queueFilterHelper_countMatchesMatchesFilterIndexedSize() {
        val entries = (1..30).map { i ->
            makeTrack(i.toLong(), if (i % 3 == 0) "Ambient Mix $i" else "Rock Track $i", 1_700_000_000_000L)
                .toQueueEntry()
        }
        assertEquals(
            QueueFilterHelper.filterIndexed(entries, "ambient mix").size,
            QueueFilterHelper.countMatches(entries, "ambient mix")
        )
        assertEquals(10, QueueFilterHelper.countMatches(entries, "ambient mix"))
        assertEquals(30, QueueFilterHelper.countMatches(entries, "   "))
    }
}
