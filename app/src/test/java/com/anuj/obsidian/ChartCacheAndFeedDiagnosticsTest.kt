package com.anuj.obsidian

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiChartsModule
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChartCacheAndFeedDiagnosticsTest {

    private fun track(id: String): SearchResultItem = SearchResultItem(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationSeconds = 200,
        coverUrl = "",
        bitDepth = "16-bit",
        sampleRate = "44.1 kHz",
        provider = "YouTube Top Global",
        streamUrl = ""
    )

    private fun ytTrack(id: String): YtDlpTrackInfo = YtDlpTrackInfo(
        videoId = id,
        webpageUrl = "https://www.youtube.com/watch?v=$id",
        title = "Song $id",
        artist = "Artist",
        channel = "Artist - Topic",
        durationSeconds = 200,
        thumbnailUrl = ""
    )

    private fun fakeYtDlpEngine(tracks: () -> List<YtDlpTrackInfo>): YtDlpEngine = object : YtDlpEngine {
        override val status: StateFlow<YtDlpEngineStatus> = MutableStateFlow(
            YtDlpEngineStatus(isInitialized = true, isAvailable = true, healthCheckPassed = true)
        )

        override suspend fun ensureInitialized() = status.value
        override suspend fun reloadRuntime() = status.value
        override suspend fun searchYouTube(query: String, limit: Int) =
            YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)

        override suspend fun fetchPlaylistTracks(playlistUrl: String, limit: Int) =
            YtDlpSearchResponse(ok = true, tracks = tracks())

        override suspend fun extractInfo(url: String, audioQualityId: String) =
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)

        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ) = YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
    }

    @Test
    fun endpointCache_forceBypassesMemoryAndHttpCache_andEmptyNeverOverwritesGoodData() = runBlocking {
        MusicApiChartsModule.clearCacheForTesting()
        val calls = AtomicInteger(0)
        val key = "test::cache_${System.nanoTime()}"
        try {
            val first = MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false) {
                calls.incrementAndGet()
                listOf(track("t1"))
            }
            assertEquals("t1", first.first().id)

            // Fresh memory cache: no loader call
            MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false) {
                calls.incrementAndGet()
                listOf(track("t2"))
            }
            assertEquals(1, calls.get())

            // Forced refresh bypasses the endpoint memory cache
            val forced = MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = true) {
                calls.incrementAndGet()
                listOf(track("t3"))
            }
            assertEquals("t3", forced.first().id)
            assertEquals(2, calls.get())

            // Failed force refresh: caller sees failure, previous payload stays cached
            val failed = MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = true) {
                calls.incrementAndGet()
                emptyList()
            }
            assertTrue(failed.isEmpty())
            assertEquals(3, calls.get())
            val recovered = MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false) {
                calls.incrementAndGet()
                listOf(track("t4"))
            }
            assertEquals("t3", recovered.first().id)
            assertEquals("A failed fetch must not replace the last good payload", 3, calls.get())

            // HTTP cache policy: forced = FORCE_NETWORK, normal = 15-min minimum
            assertTrue(MusicApiChartsModule.chartCacheControlForTesting(forceRefresh = true).noCache)
            assertEquals(15 * 60, MusicApiChartsModule.chartCacheControlForTesting(forceRefresh = false).maxAgeSeconds)
        } finally {
            MusicApiChartsModule.clearCacheForTesting()
        }
    }

    @Test
    fun simultaneousRequestsForSameEndpoint_shareOneLoader() = runBlocking {
        MusicApiChartsModule.clearCacheForTesting()
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val key = "test::dedupe_${System.nanoTime()}"
        try {
            val loader: suspend () -> List<SearchResultItem> = {
                calls.incrementAndGet()
                gate.await()
                listOf(track("dedupe"))
            }
            val first = async(Dispatchers.IO) {
                MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false, loader = loader)
            }
            val second = async(Dispatchers.IO) {
                MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false, loader = loader)
            }
            delay(100L)
            gate.complete(Unit)
            assertEquals("dedupe", first.await().first().id)
            assertEquals("dedupe", second.await().first().id)
            assertEquals(1, calls.get())
        } finally {
            MusicApiChartsModule.clearCacheForTesting()
        }
    }

    @Test
    fun cancelledInFlightOwner_doesNotCancelWaiter_andFallsBackToLastGoodCache() = runTest {
        MusicApiChartsModule.clearCacheForTesting()
        val key = "test::owner_cancel_${System.nanoTime()}"
        try {
            // Seed a good payload so the fallback has something to serve.
            MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = false) {
                listOf(track("good"))
            }

            val gate = CompletableDeferred<Unit>()
            val owner = launch {
                MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = true) {
                    gate.await()
                    listOf(track("never"))
                }
            }
            runCurrent() // owner is parked in the loader

            val waiter = async {
                MusicApiChartsModule.getOrFetchTrackEndpointForTesting(key, forceRefresh = true) {
                    listOf(track("waiter_should_not_run"))
                }
            }
            runCurrent() // waiter joined the owner's in-flight fetch

            owner.cancel()
            val waiterResult = waiter.await()
            assertEquals(
                "A cancelled owner must not cancel its waiters; they keep the last good cache",
                "good",
                waiterResult.first().id
            )
        } finally {
            MusicApiChartsModule.clearCacheForTesting()
        }
    }

    @Test
    fun youtubeFeed_atomPrimary_thenFallback_andListChangeTracked() = runBlocking {
        MusicApiChartsModule.clearCacheForTesting()
        val playlist = MusicApiChartsModule.YT_TOP_SONGS_GLOBAL_PLAYLIST
        val playlistId = MusicApiChartsModule.extractYouTubePlaylistId(playlist)!!
        val fallbackTracks = MutableStateFlow(listOf(ytTrack("fallback1")))
        MusicApiChartsModule.ytDlpEngineOverrideForTesting = fakeYtDlpEngine { fallbackTracks.value }
        try {
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = { _, _, _ ->
                MusicApiChartsModule.YouTubeAtomFeedResult(
                    tracks = listOf(ytTrack("atom1")),
                    fromHttpCache = true,
                    httpCode = 200
                )
            }
            val primary = MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            assertEquals(1, primary.size)
            var info = MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!
            assertTrue("HTTP-cache hit must be reported", info.fromHttpCache)
            assertFalse("Fallback must not run when Atom has valid entries", info.fallbackUsed)
            assertEquals(1, info.validEntryCount)
            assertTrue(info.listChanged)

            // Same Atom list again: a 200 does not mean the chart changed
            MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            info = MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!
            assertFalse("Unchanged playlist must report listChanged=false", info.listChanged)

            // Empty Atom -> yt-dlp fallback; a different list is reported as changed
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = { _, _, _ ->
                MusicApiChartsModule.YouTubeAtomFeedResult(emptyList(), fromHttpCache = false, httpCode = 200)
            }
            fallbackTracks.value = listOf(ytTrack("fallback2"))
            val fallback = MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            assertEquals(1, fallback.size)
            info = MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!
            assertTrue(info.fallbackUsed)
            assertEquals(0, info.atomEntryCount)
            assertTrue(info.listChanged)
        } finally {
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = null
            MusicApiChartsModule.ytDlpEngineOverrideForTesting = null
            MusicApiChartsModule.clearCacheForTesting()
        }
    }

    @Test
    fun emptyYouTubeFeed_neverOverwritesVideoIdBaseline() = runBlocking {
        MusicApiChartsModule.clearCacheForTesting()
        val playlist = MusicApiChartsModule.YT_TOP_SONGS_INDIA_PLAYLIST
        val playlistId = MusicApiChartsModule.extractYouTubePlaylistId(playlist)!!
        MusicApiChartsModule.ytDlpEngineOverrideForTesting = fakeYtDlpEngine { emptyList() }
        try {
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = { _, _, _ ->
                MusicApiChartsModule.YouTubeAtomFeedResult(listOf(ytTrack("stable1")), fromHttpCache = false, httpCode = 200)
            }
            MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            assertTrue(MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!.listChanged)

            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = { _, _, _ ->
                MusicApiChartsModule.YouTubeAtomFeedResult(emptyList(), fromHttpCache = false, httpCode = 200)
            }
            val empty = MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            assertTrue(empty.isEmpty())
            val emptyInfo = MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!
            assertEquals(0, emptyInfo.validEntryCount)
            assertFalse("An empty result must not be reported as a changed list", emptyInfo.listChanged)

            // Baseline preserved: the same list as before the empty response is "unchanged"
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = { _, _, _ ->
                MusicApiChartsModule.YouTubeAtomFeedResult(listOf(ytTrack("stable1")), fromHttpCache = false, httpCode = 200)
            }
            MusicApiChartsModule.fetchYouTubeTopChartTracks(playlist, limit = 10)
            assertFalse(MusicApiChartsModule.lastYouTubeChartInfoForTesting(playlistId)!!.listChanged)
        } finally {
            MusicApiChartsModule.youtubeAtomFeedOverrideForTesting = null
            MusicApiChartsModule.ytDlpEngineOverrideForTesting = null
            MusicApiChartsModule.clearCacheForTesting()
        }
    }
}
