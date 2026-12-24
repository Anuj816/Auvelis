package com.anuj.obsidian

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.unified.CrossProviderMatchScoring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Focused coverage for the pure cross-provider matching rule used when a playlist entry's
 * native provider is dead and the same song must be found elsewhere.
 */
class CrossProviderMatchScoringTest {

    private fun item(
        id: String,
        title: String,
        artist: String,
        duration: Int = 0,
        provider: String = "JioSaavn",
        album: String = ""
    ) = SearchResultItem(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = duration,
        coverUrl = "",
        provider = provider
    )

    @Test
    fun `selects the same song from another provider`() {
        val target = item("yt_abc", "Midnight City", "M83", 243, "YouTube (yt-dlp)")
        val candidates = listOf(
            item("saavn_1", "Midnight City", "M83", 244, "JioSaavn")
        )

        assertEquals("saavn_1", CrossProviderMatchScoring.selectBestCandidate(target, candidates)?.id)
    }

    @Test
    fun `rejects a different song`() {
        val target = item("yt_abc", "Midnight City", "M83", 243, "YouTube (yt-dlp)")
        val candidates = listOf(
            item("saavn_2", "Ocean Drive", "Duke Dumont", 243, "JioSaavn")
        )

        assertNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }

    @Test
    fun `rejects the same title from a different artist`() {
        val target = item("yt_abc", "Intro", "Alpha", 90, "YouTube (yt-dlp)")
        val candidates = listOf(item("saavn_3", "Intro", "Beta", 90, "JioSaavn"))

        assertNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }

    @Test
    fun `tolerates featuring credits in the candidate title`() {
        val target = item("yt_def", "Blinding Lights", "The Weeknd", 200, "YouTube (yt-dlp)")
        val candidates = listOf(
            item("saavn_4", "Blinding Lights (feat. Ariana Grande)", "The Weeknd", 201, "JioSaavn")
        )

        assertNotNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }

    @Test
    fun `tolerates remaster suffixes on either side`() {
        val target = item("yt_ghi", "Heroes", "David Bowie", 371, "YouTube (yt-dlp)")
        val candidates = listOf(
            item("saavn_5", "Heroes - Remastered 2017", "David Bowie", 371, "JioSaavn")
        )

        assertNotNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))

        val remasteredTarget = item("saavn_6", "Heroes (2017 Remaster)", "David Bowie", 371)
        val cleanCandidate = listOf(item("yt_ghi", "Heroes", "David Bowie", 371, "YouTube (yt-dlp)"))
        assertNotNull(CrossProviderMatchScoring.selectBestCandidate(remasteredTarget, cleanCandidate))
    }

    @Test
    fun `prefers the exact artist over a fuzzy one`() {
        val target = item("yt_jkl", "Save Your Tears", "The Weeknd", 215, "YouTube (yt-dlp)")
        val fuzzy = item("saavn_7", "Save Your Tears", "The Weekn", 215, "JioSaavn")
        val exact = item("saavn_8", "Save Your Tears", "The Weeknd", 215, "JioSaavn")

        assertEquals(
            "saavn_8",
            CrossProviderMatchScoring.selectBestCandidate(target, listOf(fuzzy, exact))?.id
        )
        assertEquals(
            listOf("saavn_8", "saavn_7"),
            CrossProviderMatchScoring.rankCandidates(target, listOf(fuzzy, exact)).map { it.item.id }
        )
    }

    @Test
    fun `rejects a live version when the original is requested`() {
        val target = item("yt_mno", "Yellow", "Coldplay", 266, "YouTube (yt-dlp)")
        val candidates = listOf(item("saavn_9", "Yellow (Live)", "Coldplay", 270, "JioSaavn"))

        assertNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }

    @Test
    fun `rejects a candidate whose duration is far off`() {
        val target = item("yt_pqr", "Yellow", "Coldplay", 266, "YouTube (yt-dlp)")
        val candidates = listOf(item("saavn_10", "Yellow", "Coldplay", 480, "JioSaavn"))

        assertNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }

    @Test
    fun `unknown target artist matches on title alone`() {
        val target = item("yt_stu", "Yellow", "Unknown Artist", 266, "YouTube (yt-dlp)")
        val candidates = listOf(item("saavn_11", "Yellow", "Coldplay", 267, "JioSaavn"))

        assertNotNull(CrossProviderMatchScoring.selectBestCandidate(target, candidates))
    }
}
