package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import com.anuj.obsidian.data.repository.SmartPlaylistEngine
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for sorting, library aggregation, queue resolution,
 * smart playlist ranking, and hardware tier budgeting without Robolectric overhead.
 */
class PureEngineLogicUnitTest {

    private fun track(
        id: Long,
        title: String,
        artist: String = "Artist $id",
        album: String = "Album $id",
        genre: String = "Electronic",
        format: String = "FLAC",
        bitDepth: String = "24-bit",
        sampleRate: String = "96 kHz",
        bpm: Float? = null,
        dateAddedTimestamp: Long = id * 1_000L
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = 210,
        format = format,
        bitDepth = bitDepth,
        sampleRate = sampleRate,
        bitrateKbps = 2400,
        albumArtUrl = "",
        localFilePath = "/music/$id.$format",
        genre = genre,
        bpm = bpm,
        dateAddedTimestamp = dateAddedTimestamp
    )

    @Test
    fun `SmartPlaylistEngine HIGHEST_RESOLUTION sorts accurately by numeric sample rate`() {
        val tracks = listOf(
            track(1L, "Standard CD", sampleRate = "44.1 kHz"),
            track(2L, "DSD Studio", sampleRate = "192 kHz"),
            track(3L, "DVD Audio", sampleRate = "48 kHz"),
            track(4L, "Hi-Res Master", sampleRate = "96 kHz"),
            track(5L, "Unknown Rate", sampleRate = "")
        )
        val playlist = SmartPlaylistEntity(
            name = "Hi-Res Masters",
            rulesJson = "",
            sortBy = "HIGHEST_RESOLUTION",
            maxTracks = 10
        )

        val sorted = SmartPlaylistEngine.evaluate(playlist, tracks)
        assertEquals(listOf(2L, 4L, 3L, 1L, 5L), sorted.map { it.id })
    }

    @Test
    fun `SmartPlaylistEngine TITLE and ARTIST comparators sort case-insensitively`() {
        val tracks = listOf(
            track(1L, "zebra", artist = "beta"),
            track(2L, "Alpha", artist = "Gamma"),
            track(3L, "middle", artist = "alpha")
        )
        val byTitle = SmartPlaylistEngine.evaluate(
            SmartPlaylistEntity(name = "Title", rulesJson = "", sortBy = "TITLE"),
            tracks
        )
        assertEquals(listOf(2L, 3L, 1L), byTitle.map { it.id })

        val byArtist = SmartPlaylistEngine.evaluate(
            SmartPlaylistEntity(name = "Artist", rulesJson = "", sortBy = "ARTIST"),
            tracks
        )
        assertEquals(listOf(3L, 1L, 2L), byArtist.map { it.id })
    }

    @Test
    fun `ViewModelLibraryFlows builds sorted albums, artists, genres, and lossless search results`() = runBlocking {
        val tracks = listOf(
            track(1L, "Track A", artist = "zeta", album = "Zoo", genre = "Synthwave", format = "FLAC", bitDepth = "24-bit"),
            track(2L, "Track B", artist = "Alpha", album = "aurora", genre = "ambient", format = "MP3", bitDepth = "16-bit"),
            track(3L, "Track C", artist = "Alpha", album = "aurora", genre = "ambient", format = "AAC", bitDepth = "24-bit")
        )

        val albums = ViewModelLibraryFlows.buildAlbums(tracks)
        assertEquals(listOf("aurora", "Zoo"), albums.map { it.title })

        val artists = ViewModelLibraryFlows.buildArtists(tracks)
        assertEquals(listOf("Alpha", "zeta"), artists.map { it.name })

        val genres = ViewModelLibraryFlows.buildGenres(tracks)
        assertEquals(listOf("ambient", "Synthwave"), genres.map { it.name })

        val losslessMatches = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = tracks,
            sortMode = "TITLE",
            isDesc = false,
            folderFilter = null,
            query = "",
            quickFilter = "LOSSLESS"
        )
        assertEquals(listOf(1L, 3L), losslessMatches.map { it.id })

        val trackSearch = ViewModelLibraryFlows.buildGlobalSearchResults(
            allTracks = tracks,
            query = "Track",
            filter = GlobalSearchFilter.TRACKS
        )
        assertEquals(listOf(1L, 2L, 3L), trackSearch.matchingTracks.map { it.id })
    }

    @Test
    fun `PlaybackQueueResolutionHelper getUpcomingQueueEntries avoids duplicates across library fill`() {
        val tracks = listOf(
            track(1L, "One", artist = "A1", genre = "Jazz"),
            track(2L, "Two", artist = "A1", genre = "Jazz"),
            track(3L, "Three", artist = "A2", genre = "Rock"),
            track(4L, "Four", artist = "A3", genre = "Electronic")
        )
        val shuffleManager = ShuffleManager()
        shuffleManager.setLibraryContext(tracks.take(2), startIndex = 0, shuffle = false)

        val lock = Any()
        val upcoming = PlaybackQueueResolutionHelper.getUpcomingQueueEntries(
            maxCount = 10,
            playerLock = lock,
            shuffleManager = shuffleManager,
            allLibraryTracksProvider = { tracks },
            currentPlayingTrackProvider = { tracks[0] },
            currentRepeatModeProvider = { 0 },
            autoplayModeProvider = { AutoplayMode.AUTOPLAY_LIBRARY },
            recentAutoplayTrackIdsProvider = { setOf(3L) },
            nextRecommendedTrackProvider = { { tracks[1] } }
        )

        val ids = upcoming.map { it.track.id }
        assertFalse("Current track should not appear in upcoming list", 1L in ids)
        assertEquals("Upcoming entries must be unique", ids.distinct().size, ids.size)
        assertTrue("Expected remaining tracks 2, 3, 4", ids.containsAll(listOf(2L, 3L, 4L)))
    }

    @Test
    fun `DevicePerformanceManager classifies hardware tiers and caps budgets on pure JVM`() {
        DevicePerformanceManager.resetRuntimeThrottle()
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = true,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false
            )
        )
        assertEquals(
            DevicePerformanceTier.HIGH,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 8192L
            )
        )

        val budget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.POTATO,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 120,
            isScrolling = false
        )
        assertEquals(24, budget.targetFps)
        assertFalse(budget.enableBlurPasses)
        assertTrue(budget.isReducedMotion)
    }

    @Test
    fun `ObsidianJankMonitor computePercentilesMs computes accurate P50 P90 P95 P99 and throttle recovers`() {
        val emptyReport = com.anuj.obsidian.ui.animation.ObsidianJankMonitor.computePercentilesMs(
            samplesNs = LongArray(10),
            count = 0,
            scratch = LongArray(10)
        )
        assertEquals(0, emptyReport.sampledFrames)
        assertEquals(0f, emptyReport.p50FrameMs, 0.001f)

        val samples = LongArray(100) { idx -> (idx + 1) * 1_000_000L } // 1ms..100ms
        val scratch = LongArray(100)
        val report = com.anuj.obsidian.ui.animation.ObsidianJankMonitor.computePercentilesMs(samples, 100, scratch)
        assertEquals(100, report.sampledFrames)
        assertTrue(report.p50FrameMs in 49.0f..51.0f)
        assertTrue(report.p90FrameMs in 89.0f..91.0f)
        assertTrue(report.p95FrameMs in 94.0f..96.0f)
        assertTrue(report.p99FrameMs in 98.0f..100.0f)
        assertTrue(report.p50FrameMs <= report.p90FrameMs)
        assertTrue(report.p90FrameMs <= report.p95FrameMs)
        assertTrue(report.p95FrameMs <= report.p99FrameMs)

        DevicePerformanceManager.resetRuntimeThrottle()
        val (escalated, streakAfterSpike) = DevicePerformanceManager.evaluateFrameHealth(
            avgFrameMs = 38.0f,
            jankRatio = 0.60f,
            currentLevel = 0
        )
        assertEquals(2, escalated)
        assertEquals(0, streakAfterSpike)
    }
}
