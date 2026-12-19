package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumGenreQueueTest {

    private fun track(id: Long, genre: String, album: String = "Album"): DownloadedTrack = DownloadedTrack(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = album,
        durationSeconds = 120,
        genre = genre
    )

    @Test
    fun `album tracks stay first and same genre tracks are appended once`() {
        val album = listOf(track(1L, "Rock"), track(2L, "Rock"))
        val library = album + listOf(
            track(3L, "rock"),
            track(4L, "Jazz"),
            track(2L, "Rock"),
            track(5L, "")
        )
        val queue = ViewModelLibraryFlows.buildAlbumGenreQueue(album, library)
        assertEquals(listOf(1L, 2L, 3L), queue.map { it.id })
    }

    @Test
    fun `album without genre plays only the album`() {
        val album = listOf(track(1L, ""), track(2L, "   "))
        val queue = ViewModelLibraryFlows.buildAlbumGenreQueue(album, album + track(3L, "Rock"))
        assertEquals(listOf(1L, 2L), queue.map { it.id })
    }

    @Test
    fun `empty album yields empty queue`() {
        assertEquals(
            emptyList<DownloadedTrack>(),
            ViewModelLibraryFlows.buildAlbumGenreQueue(emptyList(), listOf(track(1L, "Rock")))
        )
    }
}
