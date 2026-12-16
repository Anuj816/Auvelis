package com.anuj.obsidian

import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.player.SmartShuffleAlgorithms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that Auvelis shuffle is 100% uniformly random across all tracks — never biased
 * toward large-catalog/famous English artists, same-artist/same-genre clusters, alphabetical
 * ordering, play history, or online recommendation tracks during shuffled autoplay.
 */
class PureRandomShuffleTest {

    private fun makeTrack(
        id: Long,
        title: String,
        artist: String,
        genre: String = "Various",
        album: String = "Album $id"
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        genre = genre,
        durationSeconds = 210,
        localFilePath = "/storage/emulated/0/Music/track_$id.flac"
    )

    @Test
    fun `SHUFFLE_ALL gives uniform probability to single-track non-English artists vs large English catalog`() {
        // 1 anchor track + 20 tracks by a famous English artist + 20 single-track non-English artists.
        // Previously, balanceEntriesWithArtistPriorityQueue scored buckets by `remaining` count, so
        // the 20-track English artist ALWAYS won the next-song slot (~100% of the time!).
        // With 100% uniform Fisher-Yates shuffle, each group has an exact 50% (20/40) expectation.
        val anchor = makeTrack(1L, "Starter Song", "Starter Artist", genre = "Pop")
        val famousEnglishTracks = (2L..21L).map { id ->
            makeTrack(id, "English Hit $id", "Famous English Star", genre = "Pop", album = "Greatest Hits")
        }
        val regionalIndieTracks = (22L..41L).map { id ->
            makeTrack(id, "गीत $id / 曲 $id", "Indie Artist $id", genre = "Regional $id", album = "Single $id")
        }
        val catalog = listOf(anchor) + famousEnglishTracks + regionalIndieTracks

        val sm = ShuffleManager()
        // Record regional tracks as recently played too — pure shuffle must still treat every track equally.
        regionalIndieTracks.forEach { sm.recordTrackPlayed(it) }

        val trials = 1_000
        var famousNextCount = 0
        var regionalNextCount = 0
        val distinctNextIds = HashSet<Long>()

        repeat(trials) {
            sm.setPlaybackContext(
                context = PlaybackContext(tracks = catalog),
                startIndex = 0,
                shuffle = true,
                shuffleMode = AdvancedShuffleMode.SHUFFLE_ALL,
                forceReshuffle = true
            )
            val shuffled = sm.getShuffledList()
            assertEquals(catalog.size, shuffled.size)
            assertEquals(anchor.id, shuffled.first().id)

            val nextTrack = shuffled[1]
            distinctNextIds.add(nextTrack.id)
            if (nextTrack.id in 2L..21L) famousNextCount++ else regionalNextCount++
        }

        // Expected = 500 each (std dev ~15.8). Wide 380..620 band (~7.5 sigma) eliminates flake
        // while catching any catalog-size, popularity, language, or recency bias immediately.
        assertTrue(
            "Expected ~50% famous English next picks under uniform shuffle, got $famousNextCount/$trials",
            famousNextCount in 380..620
        )
        assertTrue(
            "Expected ~50% regional indie next picks under uniform shuffle, got $regionalNextCount/$trials",
            regionalNextCount in 380..620
        )
        assertTrue(
            "Expected uniform shuffle to reach nearly all 40 remaining tracks as next song, saw ${distinctNextIds.size}",
            distinctNextIds.size >= 36
        )
    }

    @Test
    fun `ShuffleMode ALL pure random matches uniform distribution without history or artist bias`() {
        val anchor = makeTrack(100L, "Now Playing", "Pop Star", genre = "English Pop")
        val sameArtistPop = (101L..110L).map { id ->
            makeTrack(id, "Hit $id", "Pop Star", genre = "English Pop")
        }
        val diverseTracks = (111L..120L).map { id ->
            makeTrack(id, "Track $id", "Unique Artist $id", genre = "Folk $id")
        }
        val catalog = listOf(anchor) + sameArtistPop + diverseTracks

        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = catalog), startIndex = 0, shuffle = false)

        val trials = 600
        var sameArtistNext = 0
        var diverseNext = 0
        repeat(trials) {
            sm.setShuffleMode(ShuffleMode.ALL, anchor)
            val next = sm.getShuffledList()[1]
            if (next.id in 101L..110L) sameArtistNext++ else diverseNext++
        }

        // Both halves have 10 tracks -> expected 300 each (band 220..380)
        assertTrue("Expected ~50% same-artist picks, got $sameArtistNext/$trials", sameArtistNext in 220..380)
        assertTrue("Expected ~50% diverse-artist picks, got $diverseNext/$trials", diverseNext in 220..380)
    }

    @Test
    fun `shuffled autoplay never injects famous online recommendation ahead of library and never clusters by genre or artist`() {
        val current = makeTrack(1L, "English Song", "Famous Artist", genre = "English Pop")
        val sameGenreEnglish = (2L..11L).map { id ->
            makeTrack(id, "English Track $id", "Famous Artist", genre = "English Pop")
        }
        val otherLanguages = (12L..21L).map { id ->
            makeTrack(id, "Regional Song $id", "Other Artist $id", genre = "Classical $id")
        }
        val library = listOf(current) + sameGenreEnglish + otherLanguages
        val famousOnlineRecommendation = makeTrack(
            id = 9_999L,
            title = "Global Top 50 Mega Hit",
            artist = "Chart Megastar",
            genre = "English Pop"
        ).copy(localFilePath = "https://stream.example.com/9999.mp3")

        val trials = 600
        var sameGenreFirst = 0
        var otherLanguageFirst = 0
        repeat(trials) {
            val candidates = PlaybackQueueResolutionHelper.buildAutoplayCandidates(
                library = library,
                currentTrack = current,
                isShuffled = true,
                shuffleSeed = SmartShuffleAlgorithms.nextSecureSeed(),
                recentTrackIds = emptySet(),
                recommendedTrack = famousOnlineRecommendation
            )
            assertEquals(library.size - 1, candidates.size)
            assertFalse(
                "Shuffled autoplay must never inject online famous recommendation ahead of library tracks",
                candidates.any { it.id == famousOnlineRecommendation.id }
            )
            val first = candidates.first()
            if (first.id in 2L..11L) sameGenreFirst++ else otherLanguageFirst++
        }

        // 10 same-genre English tracks vs 10 other-language tracks -> expected ~300 each (band 220..380)
        assertTrue(
            "Shuffled autoplay must not cluster same-artist/same-genre English tracks first (got $sameGenreFirst/$trials)",
            sameGenreFirst in 220..380
        )
        assertTrue(
            "Shuffled autoplay must pick other-language tracks uniformly (got $otherLanguageFirst/$trials)",
            otherLanguageFirst in 220..380
        )
    }

    @Test
    fun `reshuffle rotates autoplay shuffle seed with fresh CSPRNG entropy`() {
        val tracks = (1L..10L).map { id -> makeTrack(id, "Song $id", "Artist $id") }
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = true)

        val seeds = HashSet<Long>()
        seeds.add(sm.getAutoplayShuffleSeed())
        repeat(10) {
            sm.reshuffle(tracks[0])
            seeds.add(sm.getAutoplayShuffleSeed())
        }
        assertEquals("Every reshuffle must rotate to a fresh CSPRNG autoplay seed", 11, seeds.size)
    }
}
