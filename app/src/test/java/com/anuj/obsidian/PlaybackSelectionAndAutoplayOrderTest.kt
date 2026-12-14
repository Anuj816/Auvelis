package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Regression tests for the "different song plays while clicked metadata is shown" bug:
 * the clicked track must always be the one that starts playback, even when the list it
 * was launched from no longer contains it.
 */
class PlaybackSelectionAndAutoplayOrderTest {

    private fun track(
        id: Long,
        title: String,
        artist: String,
        genre: String = "Various",
        durationSeconds: Int = 210,
        path: String = "/storage/emulated/0/Music/track_$id.flac"
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        genre = genre,
        durationSeconds = durationSeconds,
        localFilePath = path
    )

    @Test
    fun `clicked track missing from list is prepended at index zero`() {
        val clicked = track(5, "Clicked", "Artist")
        val list = listOf(track(1, "One", "A"), track(2, "Two", "B"))

        val (ordered, startIndex) = PlaybackQueueResolutionHelper.ensureTrackInList(clicked, list)

        assertEquals(0, startIndex)
        assertSame(clicked, ordered.first())
        assertEquals(3, ordered.size)
    }

    @Test
    fun `clicked track already in list keeps its own index`() {
        val clicked = track(5, "Clicked", "Artist")
        val list = listOf(track(1, "One", "A"), clicked, track(3, "Three", "C"))

        val (ordered, startIndex) = PlaybackQueueResolutionHelper.ensureTrackInList(clicked, list)

        assertEquals(1, startIndex)
        assertSame(clicked, ordered[startIndex])
        assertEquals(3, ordered.size)
    }

    @Test
    fun `clicked track with refreshed title still matches by row id`() {
        val clicked = track(7, "Typo Fixed Title", "Artist")
        val list = listOf(track(1, "One", "A"), track(7, "Typo Fxied Title", "Artist"))

        val (_, startIndex) = PlaybackQueueResolutionHelper.ensureTrackInList(clicked, list)

        assertEquals(1, startIndex)
    }

    @Test
    fun `same title and artist with a different duration is treated as another recording`() {
        val clicked = track(0, "Song", "Artist", durationSeconds = 210, path = "")
        val liveCut = track(0, "Song", "Artist", durationSeconds = 300, path = "")

        val (ordered, startIndex) = PlaybackQueueResolutionHelper.ensureTrackInList(clicked, listOf(liveCut))

        assertEquals(0, startIndex)
        assertSame(clicked, ordered.first())
        assertEquals(2, ordered.size)
    }

    @Test
    fun `autoplay interleaves same artist genre and discovery buckets`() {
        val seed = track(100, "Seed", "Seed Artist", genre = "Rock")
        val sameArtist = listOf(
            track(1, "A1", "Seed Artist"),
            track(2, "A2", "Seed Artist")
        )
        val sameGenre = listOf(
            track(3, "G1", "Other", genre = "Rock"),
            track(4, "G2", "Other 2", genre = "Rock")
        )
        val other = listOf(track(9, "O1", "Different", genre = "Jazz"))

        val result = PlaybackQueueResolutionHelper.buildAutoplayCandidates(
            library = sameArtist + sameGenre + other,
            currentTrack = seed,
            isShuffled = false,
            shuffleSeed = 1L,
            recentTrackIds = emptySet(),
            recommendedTrack = null
        )

        assertEquals(listOf("A1", "G1", "O1", "A2", "G2"), result.map { it.title })
    }
}
