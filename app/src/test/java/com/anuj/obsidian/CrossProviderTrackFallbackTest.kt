package com.anuj.obsidian

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.unified.CrossProviderTrackFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections

/**
 * Regression coverage for the cross-provider fallback query ladder: when the
 * first (artist + decorated title) search finds nothing playable elsewhere,
 * the resolver must retry with decoration-stripped forms instead of giving
 * up, and must stop at the first query that yields a ranked candidate.
 */
@RunWith(RobolectricTestRunner::class)
class CrossProviderTrackFallbackTest {

    private fun item(
        id: String,
        title: String,
        artist: String,
        duration: Int = 0,
        provider: String = "JioSaavn",
        streamUrl: String = ""
    ) = SearchResultItem(
        id = id,
        title = title,
        artist = artist,
        album = "",
        durationSeconds = duration,
        coverUrl = "",
        provider = provider,
        streamUrl = streamUrl
    )

    @Before
    fun setUp() {
        CrossProviderTrackFallback.clearCacheForTesting()
    }

    @Test
    fun `falls back through query ladder when decorated-title search misses`() = runBlocking {
        val target = item("saavn_1", "Midnight City (Official Video)", "M83", 243)
        val youtubeCandidate = item(
            id = "yt_1",
            title = "Midnight City",
            artist = "M83",
            duration = 244,
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://example.com/audio.m4a"
        )
        val queries = Collections.synchronizedList(mutableListOf<String>())

        val result = CrossProviderTrackFallback.findAlternateSource(
            item = target,
            enabledIds = setOf("ytmusic-spotiflac"),
            isOffline = false,
            verifyReachable = false,
            searchOverride = { query, _ ->
                queries.add(query)
                if (query == "midnight city") listOf(youtubeCandidate) else emptyList()
            }
        )

        assertNotNull("fallback must find the song via a later ladder query", result)
        assertEquals("yt_1", result?.item?.id)
        assertEquals(
            listOf(
                "M83 Midnight City (Official Video)",
                "M83 midnight city",
                "midnight city"
            ),
            queries.toList()
        )
    }

    @Test
    fun `stops at first query that yields a ranked candidate`() = runBlocking {
        val target = item("saavn_2", "Midnight City (Official Video)", "M83", 243)
        val youtubeCandidate = item(
            id = "yt_2",
            title = "Midnight City",
            artist = "M83",
            duration = 244,
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://example.com/audio.m4a"
        )
        val queries = Collections.synchronizedList(mutableListOf<String>())

        val result = CrossProviderTrackFallback.findAlternateSource(
            item = target,
            enabledIds = setOf("ytmusic-spotiflac"),
            isOffline = false,
            verifyReachable = false,
            searchOverride = { query, _ ->
                queries.add(query)
                listOf(youtubeCandidate)
            }
        )

        assertNotNull(result)
        assertEquals("yt_2", result?.item?.id)
        assertEquals(listOf("M83 Midnight City (Official Video)"), queries.toList())
    }
}
