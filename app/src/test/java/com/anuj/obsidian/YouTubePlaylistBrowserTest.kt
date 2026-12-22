package com.anuj.obsidian

import com.anuj.obsidian.data.remote.YouTubePlaylistLink
import com.anuj.obsidian.data.remote.YouTubePlaylistLinks
import com.anuj.obsidian.data.remote.youtubeplaylist.InMemoryYouTubePlaylistCache
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistDetails
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistEntry
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistLoadResult
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistPage
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistPageSource
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.ui.viewmodel.YouTubePlaylistBrowserController
import com.anuj.obsidian.ui.viewmodel.YouTubePlaylistPlayback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the YouTube playlist browsing flow: link detection, opening without
 * touching playback, ordered track browsing, explicit playback actions and request lifecycle.
 */
class YouTubePlaylistBrowserTest {

    // ------------------------------------------------------------------ links

    @Test
    fun `detects playlist links from web and youtube music`() {
        assertEquals(
            "PLabc123",
            YouTubePlaylistLinks.parse("https://www.youtube.com/playlist?list=PLabc123")?.playlistId
        )
        assertEquals(
            "OLAK5uy_xyz",
            YouTubePlaylistLinks.parse("https://music.youtube.com/playlist?list=OLAK5uy_xyz&si=share")?.playlistId
        )
        assertEquals(
            "PLabc123",
            YouTubePlaylistLinks.parse("youtube.com/playlist?list=PLabc123")?.playlistId
        )
    }

    @Test
    fun `watch and youtu be links keep video and playlist ids`() {
        val watch = YouTubePlaylistLinks.parse(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLabc123&index=4"
        )
        assertEquals("PLabc123", watch?.playlistId)
        assertEquals("dQw4w9WgXcQ", watch?.videoId)

        val short = YouTubePlaylistLinks.parse("https://youtu.be/dQw4w9WgXcQ?list=PLabc123")
        assertEquals("PLabc123", short?.playlistId)
        assertEquals("dQw4w9WgXcQ", short?.videoId)
    }

    @Test
    fun `single video links are not playlists`() {
        assertNull(YouTubePlaylistLinks.parse("https://youtu.be/dQw4w9WgXcQ"))
        assertNull(YouTubePlaylistLinks.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubePlaylistLinks.parse("https://www.youtube.com/playlist"))
        assertNull(YouTubePlaylistLinks.parse("https://open.spotify.com/playlist/abc"))
        assertNull(YouTubePlaylistLinks.parse(""))
    }

    @Test
    fun `video plus playlist link opens the playlist with the video highlighted`() = runTest {
        val link = YouTubePlaylistLinks.parse("https://www.youtube.com/watch?v=vid00000001&list=PLabc123")!!
        val controller = controllerWith(FakePageSource(mapOf(1 to page(1, listOf(entry(1))))))

        controller.open(link, backgroundScope, FakePlayback())
        advanceUntilIdle()

        assertTrue(controller.state.value.isOpen)
        assertEquals("PLabc123", controller.state.value.playlistId)
        assertEquals("vid00000001", controller.state.value.highlightVideoId)
    }

    // ------------------------------------------------------- opening is inert

    @Test
    fun `opening a playlist starts no playback and leaves song and queue unchanged`() = runTest {
        val playback = FakePlayback()
        val controller = controllerWith(
            FakePageSource(mapOf(1 to page(1, listOf(entry(1), entry(2)), hasMore = false)))
        )

        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()

        assertTrue(controller.state.value.isOpen)
        assertEquals(2, controller.state.value.entries.size)
        assertTrue("opening must not invoke playback", playback.invocations.isEmpty())
        assertEquals("Existing Song", playback.currentSong)
        assertEquals(listOf("Existing Queue"), playback.queue)
    }

    @Test
    fun `tracks keep the original order even when a page arrives unsorted`() = runTest {
        val controller = controllerWith(
            FakePageSource(mapOf(1 to page(1, listOf(entry(3), entry(1), entry(2)))))
        )

        controller.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()

        assertEquals(listOf(1, 2, 3), controller.state.value.entries.map { it.position })
    }

    // ------------------------------------------------------------- playback

    @Test
    fun `tapping a track plays it with the whole playlist as context`() = runTest {
        val playback = FakePlayback()
        val controller = controllerWith(
            FakePageSource(mapOf(1 to page(1, listOf(entry(1), entry(2), entry(3)))))
        )
        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()

        controller.playEntry(controller.state.value.entries[1])
        advanceUntilIdle()

        val call = playback.invocations.last()
        assertEquals("playEntry", call.kind)
        assertEquals("v2", call.entry?.track?.videoId)
        assertEquals(listOf("v1", "v2", "v3"), call.entries.map { it.track.videoId })
        assertEquals("Song 2", playback.currentSong)
    }

    @Test
    fun `play all preloads remaining pages and starts from the first available track`() = runTest {
        val playback = FakePlayback()
        val source = FakePageSource(
            mapOf(
                1 to page(1, listOf(entry(1), entry(2)), hasMore = true),
                51 to page(51, listOf(entry(3)), hasMore = false)
            )
        )
        val controller = controllerWith(source)
        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()

        controller.playAll()
        advanceUntilIdle()

        val call = playback.invocations.single { it.kind == "playAll" }
        assertEquals(listOf("v1", "v2", "v3"), call.entries.map { it.track.videoId })
        assertEquals(listOf(1, 51), source.requestedPages)
    }

    @Test
    fun `shuffle never changes the displayed order`() = runTest {
        val playback = FakePlayback()
        val controller = controllerWith(
            FakePageSource(mapOf(1 to page(1, listOf(entry(1), entry(2), entry(3)))))
        )
        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()
        val before = controller.state.value.entries.map { it.stableKey }

        controller.shuffle()
        advanceUntilIdle()

        assertEquals(before, controller.state.value.entries.map { it.stableKey })
        assertEquals("shuffle", playback.invocations.last().kind)
    }

    @Test
    fun `add to queue appends without interrupting playback`() = runTest {
        val playback = FakePlayback()
        val controller = controllerWith(
            FakePageSource(mapOf(1 to page(1, listOf(entry(1), entry(2)))))
        )
        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()

        controller.addToQueue()
        advanceUntilIdle()

        assertEquals("Existing Song", playback.currentSong)
        assertEquals(listOf("Existing Queue", "Song 1", "Song 2"), playback.queue)
    }

    @Test
    fun `unavailable entries stay displayed but are skipped by playback`() = runTest {
        val playback = FakePlayback()
        val controller = controllerWith(
            FakePageSource(
                mapOf(
                    1 to page(
                        1,
                        listOf(
                            entry(1),
                            entry(2, unavailable = "Private"),
                            entry(3)
                        )
                    )
                )
            )
        )
        controller.open(link(), backgroundScope, playback)
        advanceUntilIdle()

        assertEquals(3, controller.state.value.entries.size)
        controller.playAll()
        advanceUntilIdle()

        val call = playback.invocations.single { it.kind == "playAll" }
        assertEquals(listOf("v1", "v3"), call.entries.map { it.track.videoId })
        assertEquals(3, controller.state.value.entries.size)
    }

    // ------------------------------------------------------- loading/caching

    @Test
    fun `large playlists load page by page`() = runTest {
        val source = FakePageSource(
            mapOf(
                1 to page(1, (1..50).map { entry(it) }, hasMore = true),
                51 to page(51, (51..100).map { entry(it) }, hasMore = false)
            )
        )
        val controller = controllerWith(source)
        controller.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()
        assertEquals(50, controller.state.value.entries.size)

        controller.loadMore()
        advanceUntilIdle()

        assertEquals(100, controller.state.value.entries.size)
        assertEquals(listOf(1, 51), source.requestedPages)
    }

    @Test
    fun `load more is deduped while a request is in flight`() = runTest {
        val source = FakePageSource(
            mapOf(
                1 to page(1, listOf(entry(1)), hasMore = true),
                51 to page(51, listOf(entry(2)), hasMore = false)
            )
        )
        val controller = controllerWith(source)
        controller.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()

        source.gate = CompletableDeferred()
        controller.loadMore()
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()

        assertEquals(listOf(1, 51), source.requestedPages)
        source.gate?.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `cached playlist paints instantly and a failed refresh keeps it`() = runTest {
        val cache = InMemoryYouTubePlaylistCache()
        val first = YouTubePlaylistBrowserController(
            pageSourceProvider = { FakePageSource(mapOf(1 to page(1, listOf(entry(1), entry(2))))) },
            cache = cache
        )
        first.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()
        first.close()

        val failing = YouTubePlaylistBrowserController(
            pageSourceProvider = {
                FakePageSource(mapOf(1 to YouTubePlaylistLoadResult.Failure("Network down", isTransient = true)))
            },
            cache = cache,
            nowMillis = { Long.MAX_VALUE / 2 }
        )
        failing.open(link(), backgroundScope, FakePlayback())

        // Cached rows are visible before the refresh finishes.
        assertEquals(2, failing.state.value.entries.size)
        assertTrue(failing.state.value.isShowingCachedData)

        advanceUntilIdle()

        assertEquals(2, failing.state.value.entries.size)
        assertEquals("Network down", failing.state.value.errorMessage)
        assertTrue(failing.state.value.canRetry)
        assertFalse(failing.state.value.isEmpty)
    }

    @Test
    fun `an empty extraction is empty while a failure is never empty`() = runTest {
        val emptyController = controllerWith(
            FakePageSource(mapOf(1 to page(1, emptyList(), hasMore = false, isEmpty = true)))
        )
        emptyController.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()
        assertTrue(emptyController.state.value.isEmpty)
        assertNull(emptyController.state.value.errorMessage)

        val failedController = controllerWith(
            FakePageSource(mapOf(1 to YouTubePlaylistLoadResult.Failure("Extraction failed")))
        )
        failedController.open(link("PLfailed"), backgroundScope, FakePlayback())
        advanceUntilIdle()
        assertFalse(failedController.state.value.isEmpty)
        assertNotNull(failedController.state.value.errorMessage)
        assertEquals("Extraction failed", failedController.state.value.errorMessage)
    }

    @Test
    fun `leaving the browser cancels in flight requests`() = runTest {
        val source = FakePageSource(mapOf(1 to page(1, listOf(entry(1)))))
        source.gate = CompletableDeferred()
        val controller = controllerWith(source)

        controller.open(link(), backgroundScope, FakePlayback())
        advanceUntilIdle()
        assertEquals(listOf(1), source.requestedPages)

        controller.close()
        advanceUntilIdle()

        assertTrue(source.cancelledDuringLoad)
        assertFalse(controller.state.value.isOpen)
    }

    // --------------------------------------------------------------- helpers

    private fun controllerWith(
        source: YouTubePlaylistPageSource,
        cache: InMemoryYouTubePlaylistCache = InMemoryYouTubePlaylistCache()
    ): YouTubePlaylistBrowserController = YouTubePlaylistBrowserController(
        pageSourceProvider = { source },
        cache = cache
    )

    private fun link(playlistId: String = "PLabc123"): YouTubePlaylistLink =
        YouTubePlaylistLink(
            playlistId = playlistId,
            playlistUrl = "https://www.youtube.com/playlist?list=$playlistId"
        )

    private fun entry(
        index: Int,
        unavailable: String = ""
    ): YouTubePlaylistEntry = YouTubePlaylistEntry(
        position = index,
        track = YtDlpTrackInfo(
            videoId = "v$index",
            webpageUrl = "https://www.youtube.com/watch?v=v$index",
            title = "Song $index",
            artist = "Artist $index",
            durationSeconds = 60
        ),
        unavailableReason = unavailable
    )

    private fun page(
        start: Int,
        entries: List<YouTubePlaylistEntry>,
        hasMore: Boolean = false,
        isEmpty: Boolean = false
    ): YouTubePlaylistLoadResult.Success = YouTubePlaylistLoadResult.Success(
        YouTubePlaylistPage(
            details = YouTubePlaylistDetails(
                playlistId = "PLabc123",
                title = "Test Playlist",
                channel = "Test Channel"
            ),
            entries = entries,
            pageStart = start,
            hasMore = hasMore,
            isEmpty = isEmpty
        )
    )

    private class FakePageSource(
        private val pages: Map<Int, YouTubePlaylistLoadResult>
    ) : YouTubePlaylistPageSource {
        val requestedPages = mutableListOf<Int>()
        var gate: CompletableDeferred<Unit>? = null
        var cancelledDuringLoad = false

        override suspend fun loadPage(
            link: YouTubePlaylistLink,
            pageStart: Int,
            pageSize: Int
        ): YouTubePlaylistLoadResult {
            requestedPages += pageStart
            try {
                gate?.await()
            } catch (e: CancellationException) {
                cancelledDuringLoad = true
                throw e
            }
            return pages[pageStart] ?: YouTubePlaylistLoadResult.Failure("Missing page $pageStart")
        }
    }

    private class FakePlayback : YouTubePlaylistPlayback {
        data class Invocation(
            val kind: String,
            val entries: List<YouTubePlaylistEntry>,
            val playlistId: String,
            val entry: YouTubePlaylistEntry? = null
        )

        val invocations = mutableListOf<Invocation>()
        var currentSong: String? = "Existing Song"
        val queue = mutableListOf("Existing Queue")

        override fun playAll(entries: List<YouTubePlaylistEntry>, playlistId: String) {
            invocations += Invocation("playAll", entries, playlistId)
            currentSong = entries.firstOrNull()?.displayTitle
            queue.clear()
            queue += entries.drop(1).map { it.displayTitle }
        }

        override fun shuffle(entries: List<YouTubePlaylistEntry>, playlistId: String) {
            invocations += Invocation("shuffle", entries, playlistId)
            currentSong = entries.firstOrNull()?.displayTitle
        }

        override fun playEntry(
            entry: YouTubePlaylistEntry,
            context: List<YouTubePlaylistEntry>,
            playlistId: String
        ) {
            invocations += Invocation("playEntry", context, playlistId, entry)
            currentSong = entry.displayTitle
        }

        override fun addToQueue(entries: List<YouTubePlaylistEntry>, playlistId: String) {
            invocations += Invocation("addToQueue", entries, playlistId)
            queue += entries.map { it.displayTitle }
        }
    }
}
