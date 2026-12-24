package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.DownloadedTrackIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadedTrackMatcherTest {

    private fun track(id: Long, title: String, artist: String) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        durationSeconds = 180,
        localFilePath = "/music/$id.flac"
    )

    @Test
    fun `exact title and artist still matches`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Midnight City", "M83")))
        assertEquals(1L, index.find("Midnight City", "M83")?.id)
    }

    @Test
    fun `decorated online titles match installed songs`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Midnight City", "M83")))
        assertNotNull(index.find("Midnight City (feat. Someone)", "M83"))
        assertNotNull(index.find("Midnight City - Remastered 2011", "M83"))
        assertNotNull(index.find("Midnight City [Official Video]", "M83"))
    }

    @Test
    fun `artist formatting differences match`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Song", "Artist One & Artist Two")))
        assertNotNull(index.find("Song", "Artist One, Artist Two"))
    }

    @Test
    fun `same title from a different artist does not match`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Intro", "Alpha")))
        assertNull(index.find("Intro", "Beta"))
    }

    @Test
    fun `unknown artist falls back to title only`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Song", "Alpha")))
        assertNotNull(index.find("Song", "Unknown Artist"))
    }

    @Test
    fun `real title words are not stripped as decoration`() {
        val index = DownloadedTrackIndex(listOf(track(1, "Breathe", "Pink Floyd")))
        assertNull(index.find("Breathe (In the Air)", "Pink Floyd"))
    }
}
