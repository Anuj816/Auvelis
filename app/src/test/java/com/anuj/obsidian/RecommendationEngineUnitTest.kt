package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.repository.RecommendationEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecommendationEngineUnitTest {

    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `playedSongHistory buildSongKey normalizes case and whitespace`() {
        val k1 = PlayedSongHistory.buildSongKey("  Blinding Lights ", "The Weeknd")
        val k2 = PlayedSongHistory.buildSongKey("blinding   lights", "the  weeknd ")
        assertEquals(k1, k2)
        assertEquals("blinding lights::the weeknd", k1)
    }

    @Test
    fun `playedSongHistory converts cleanly to and from DownloadedTrack`() {
        val onlineTrack = DownloadedTrack(
            id = -991234L,
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            durationSeconds = 243,
            format = "FLAC",
            albumArtUrl = "https://example.com/m83.jpg",
            localFilePath = "https://stream.example.com/m83.flac",
            genre = "Synthpop",
            providerSource = "Tidal"
        )
        val entry = PlayedSongHistory.fromTrack(onlineTrack, timestamp = 1_700_000_000_000L)
        val restored = entry.toDownloadedTrack()

        assertEquals(onlineTrack.id, restored.id)
        assertEquals("Midnight City", restored.title)
        assertEquals("M83", restored.artist)
        assertEquals("Synthpop", restored.genre)
        assertEquals("https://stream.example.com/m83.flac", restored.localFilePath)
        assertEquals("https://example.com/m83.jpg", restored.albumArtUrl)
    }

    @Test
    fun `buildTasteProfile favors completed recent artists and generates Spotify-style subtitle`() {
        val now = 1_800_000_000_000L
        val twoHoursAgo = now - 2L * 3600L * 1000L
        val threeWeeksAgo = now - 21L * 24L * 3600L * 1000L

        val history = listOf(
            PlayedSongHistory(
                songKey = "starboy::the weeknd",
                trackId = 1L,
                title = "Starboy",
                artist = "The Weeknd feat. Daft Punk",
                genre = "Synthpop",
                playCount = 5,
                completedCount = 5,
                skipCount = 0,
                lastPlayedTimestamp = twoHoursAgo
            ),
            PlayedSongHistory(
                songKey = "around the world::daft punk",
                trackId = 2L,
                title = "Around the World",
                artist = "Daft Punk",
                genre = "Electronic",
                playCount = 4,
                completedCount = 4,
                skipCount = 0,
                lastPlayedTimestamp = twoHoursAgo
            ),
            PlayedSongHistory(
                songKey = "skipped track::random band",
                trackId = 3L,
                title = "Skipped Track",
                artist = "Random Band",
                genre = "Metal",
                playCount = 2,
                completedCount = 0,
                skipCount = 4,
                lastPlayedTimestamp = threeWeeksAgo
            )
        )

        val profile = RecommendationEngine.buildTasteProfile(history, nowMs = now)
        assertEquals("The Weeknd", profile.topSeedArtists.first())
        assertTrue(profile.topSeedArtists.contains("Daft Punk"))
        assertTrue(profile.recommendationSubtitle.startsWith("Inspired by "))
        assertTrue((profile.artistWeights["the weeknd"] ?: 0f) > (profile.artistWeights["random band"] ?: 0f))
    }

    @Test
    fun `generateRecommendations ranks affinity tracks first enforces diversity cap and excludes current track`() {
        val now = 1_800_000_000_000L
        val history = listOf(
            PlayedSongHistory(
                songKey = "seed::fred again..",
                trackId = 10L,
                title = "Delilah",
                artist = "Fred again..",
                genre = "Electronic",
                playCount = 6,
                completedCount = 6,
                skipCount = 0,
                lastPlayedTimestamp = now - 10L * 60L * 60L * 1000L
            ),
            PlayedSongHistory(
                songKey = "seed2::disclosure",
                trackId = 11L,
                title = "Latch",
                artist = "Disclosure",
                genre = "House",
                playCount = 3,
                completedCount = 3,
                skipCount = 0,
                lastPlayedTimestamp = now - 12L * 60L * 60L * 1000L
            )
        )

        val currentTrack = DownloadedTrack(
            id = 100L,
            title = "Current Song",
            artist = "Fred again..",
            album = "Actual Life",
            durationSeconds = 200,
            genre = "Electronic",
            localFilePath = "/music/current.flac"
        )

        val candidates = listOf(
            currentTrack,
            DownloadedTrack(id = 101L, title = "Fred Track 1", artist = "Fred again..", album = "Actual Life", durationSeconds = 210, genre = "Electronic", localFilePath = "/music/f1.flac"),
            DownloadedTrack(id = 102L, title = "Fred Track 2", artist = "Fred again..", album = "Actual Life", durationSeconds = 210, genre = "Electronic", localFilePath = "/music/f2.flac"),
            DownloadedTrack(id = 103L, title = "Fred Track 3", artist = "Fred again..", album = "Actual Life", durationSeconds = 210, genre = "Electronic", localFilePath = "/music/f3.flac"),
            DownloadedTrack(id = 104L, title = "Disclosure Hit", artist = "Disclosure", album = "Settle", durationSeconds = 220, genre = "House", localFilePath = "/music/d1.flac"),
            DownloadedTrack(id = 105L, title = "Unrelated Polka", artist = "Polka Crew", album = "Dance", durationSeconds = 180, genre = "Polka", localFilePath = "/music/p1.flac")
        )

        val result = RecommendationEngine.generateRecommendations(
            history = history,
            libraryTracks = candidates,
            currentlyPlaying = currentTrack,
            maxResults = 5,
            nowMs = now
        )

        assertFalse(result.tracks.any { it.id == currentTrack.id })
        // Top 3 slots should respect diversity cap of <= 2 per primary artist before picking Disclosure
        val top3Artists = result.tracks.take(3).map { it.artist }
        assertTrue(top3Artists.count { it == "Fred again.." } <= 2)
        assertTrue(top3Artists.contains("Disclosure"))
        // Unrelated track should rank behind Fred again.. and Disclosure tracks
        val disclosureIdx = result.tracks.indexOfFirst { it.id == 104L }
        val polkaIdx = result.tracks.indexOfFirst { it.id == 105L }
        assertTrue(disclosureIdx in 0 until polkaIdx)
    }

    @Test
    fun `pickNextAutoplayTrack returns highest ranked recommendation`() {
        val now = 1_800_000_000_000L
        val current = DownloadedTrack(
            id = 1L,
            title = "Playing Now",
            artist = "Nujabes",
            album = "Modal Soul",
            durationSeconds = 215,
            genre = "Jazz Hop",
            localFilePath = "/music/now.flac"
        )
        val rec1 = DownloadedTrack(
            id = 2L,
            title = "Feather",
            artist = "Nujabes",
            album = "Modal Soul",
            durationSeconds = 175,
            genre = "Jazz Hop",
            localFilePath = "https://stream.example.com/feather.mp3"
        )
        val next = RecommendationEngine.pickNextAutoplayTrack(
            currentTrack = current,
            cachedRecommendations = listOf(current, rec1),
            history = emptyList(),
            libraryTracks = listOf(current, rec1),
            nowMs = now
        )
        assertNotNull(next)
        assertEquals(rec1.id, next!!.id)
    }

    @Test
    fun `playedSongHistoryDao persists plays completions and skips in Room`() = runBlocking {
        val dao = database.playedSongHistoryDao()
        val track = DownloadedTrack(
            id = -4455L,
            title = "Genesis",
            artist = "Justice",
            album = "Cross",
            durationSeconds = 234,
            albumArtUrl = "https://img.example.com/justice.jpg",
            localFilePath = "https://cdn.example.com/genesis.flac",
            genre = "Electro",
            providerSource = "Tidal"
        )
        val songKey = PlayedSongHistory.buildSongKey(track.title, track.artist)

        dao.upsert(PlayedSongHistory.fromTrack(track, timestamp = 1000L))
        dao.incrementPlayStart(
            songKey = songKey,
            trackId = track.id,
            albumArtUrl = track.albumArtUrl,
            localFilePath = track.localFilePath,
            genre = track.genre,
            timestamp = 2000L
        )
        dao.incrementCompleted(songKey, timestamp = 3000L)
        dao.incrementSkip(songKey)

        val stored = dao.getBySongKey(songKey)
        assertNotNull(stored)
        assertEquals(2, stored!!.playCount)
        assertEquals(1, stored.completedCount)
        assertEquals(1, stored.skipCount)
        assertEquals(3000L, stored.lastPlayedTimestamp)

        val recent = dao.getRecentHistoryList(10)
        assertEquals(1, recent.size)
        assertEquals("Genesis", recent.first().title)

        val topAffinity = dao.getTopAffinityList(10)
        assertEquals(1, topAffinity.size)
        assertEquals("Genesis", topAffinity.first().title)
    }

    @Test
    fun `pickNextAutoplayTrack prevents A-B-A oscillation using recentSongKeys and cooldown`() {
        val now = 1_800_000_000_000L
        val trackA = DownloadedTrack(id = 1L, title = "Track A", artist = "Artist X", album = "Album 1", durationSeconds = 200, genre = "Indie", localFilePath = "/a.flac")
        val trackB = DownloadedTrack(id = 2L, title = "Track B", artist = "Artist X", album = "Album 1", durationSeconds = 205, genre = "Indie", localFilePath = "/b.flac")
        val trackC = DownloadedTrack(id = 3L, title = "Track C", artist = "Artist Y", album = "Album 2", durationSeconds = 210, genre = "Indie", localFilePath = "/c.flac")

        val history = listOf(
            PlayedSongHistory(songKey = PlayedSongHistory.buildSongKey("Track A", "Artist X"), trackId = 1L, title = "Track A", artist = "Artist X", genre = "Indie", playCount = 10, completedCount = 10, lastPlayedTimestamp = now - 5L * 60_000L),
            PlayedSongHistory(songKey = PlayedSongHistory.buildSongKey("Track B", "Artist X"), trackId = 2L, title = "Track B", artist = "Artist X", genre = "Indie", playCount = 9, completedCount = 9, lastPlayedTimestamp = now - 10L * 60_000L)
        )

        val picked = RecommendationEngine.pickNextAutoplayTrack(
            currentTrack = trackB,
            cachedRecommendations = listOf(trackA, trackB, trackC),
            history = history,
            libraryTracks = listOf(trackA, trackB, trackC),
            recentTrackIds = setOf(1L, 2L),
            recentSongKeys = setOf(PlayedSongHistory.buildSongKey("Track A", "Artist X"), PlayedSongHistory.buildSongKey("Track B", "Artist X")),
            nowMs = now
        )

        assertNotNull(picked)
        assertEquals(3L, picked!!.id)
    }

    @Test
    fun `generateRecommendations boosts active currentlyPlaying track-radio coherence and respects skip-ratio`() {
        val now = 1_800_000_000_000L
        val favoriteWithOneSkip = PlayedSongHistory(
            songKey = "everglow::coldplay",
            trackId = 10L,
            title = "Everglow",
            artist = "Coldplay",
            album = "A Head Full of Dreams",
            genre = "Alt Pop",
            durationSeconds = 250,
            playCount = 20,
            completedCount = 19,
            skipCount = 1,
            lastPlayedTimestamp = now - 3L * 24L * 3600_000L
        )
        val chronicSkipped = PlayedSongHistory(
            songKey = "noise::other artist",
            trackId = 11L,
            title = "Noise",
            artist = "Other Artist",
            album = "Misc",
            genre = "Alt Pop",
            durationSeconds = 250,
            playCount = 5,
            completedCount = 0,
            skipCount = 5,
            lastPlayedTimestamp = now - 3L * 24L * 3600_000L
        )

        val current = DownloadedTrack(
            id = 99L,
            title = "Fix You",
            artist = "Coldplay",
            album = "X&Y",
            durationSeconds = 255,
            genre = "Alt Pop",
            localFilePath = "/music/fix.flac"
        )

        val candidateMatched = DownloadedTrack(
            id = 10L,
            title = "Everglow",
            artist = "Coldplay",
            album = "A Head Full of Dreams",
            durationSeconds = 250,
            genre = "Alt Pop",
            localFilePath = "/music/everglow.flac"
        )
        val candidateChronicSkip = DownloadedTrack(
            id = 11L,
            title = "Noise",
            artist = "Other Artist",
            album = "Misc",
            durationSeconds = 250,
            genre = "Alt Pop",
            localFilePath = "/music/noise.flac"
        )
        val candidateRadioFresh = DownloadedTrack(
            id = 12L,
            title = "Yellow",
            artist = "Coldplay",
            album = "Parachutes",
            durationSeconds = 266,
            genre = "Alt Pop",
            localFilePath = "/music/yellow.flac"
        )

        val result = RecommendationEngine.generateRecommendations(
            history = listOf(favoriteWithOneSkip, chronicSkipped),
            libraryTracks = listOf(current, candidateMatched, candidateChronicSkip, candidateRadioFresh),
            currentlyPlaying = current,
            maxResults = 5,
            nowMs = now
        )

        // Diversity interleaves adjacent-bucket tracks between strong-bucket picks, so ranking is
        // verified on the underlying scores instead of raw list positions.
        val scoredById = result.scoredItems.associateBy { it.track.id }
        val chronic = scoredById[11L]
        val matched = scoredById[10L]
        val fresh = scoredById[12L]

        assertNotNull(fresh)
        assertNotNull(matched)
        assertNotNull(chronic)
        assertTrue(fresh!!.score > chronic!!.score)
        assertTrue(matched!!.score > chronic!!.score)
    }

    @Test
    fun `buildTasteProfile caches repeated identical calls and trimMemoryCache resets it`() {
        val now = 1_800_000_000_000L
        val history = listOf(
            PlayedSongHistory(
                songKey = PlayedSongHistory.buildSongKey("Time", "Pink Floyd"),
                title = "Time",
                artist = "Pink Floyd",
                album = "DSOTM",
                genre = "Prog Rock",
                durationSeconds = 413,
                playCount = 6,
                completedCount = 5,
                skipCount = 0,
                lastPlayedTimestamp = now - 3_600_000L
            )
        )
        RecommendationEngine.trimMemoryCache()
        val first = RecommendationEngine.buildTasteProfile(history, now)
        val second = RecommendationEngine.buildTasteProfile(history, now + 5_000L)
        assertTrue("Identical history within 60s window must reuse cached TasteProfile", first === second)

        RecommendationEngine.trimMemoryCache()
        val afterTrim = RecommendationEngine.buildTasteProfile(history, now + 5_000L)
        assertFalse("trimMemoryCache must release cached TasteProfile instance", first === afterTrim)
        assertEquals(first.topSeedArtists, afterTrim.topSeedArtists)
    }

    @Test
    fun `pickNextAutoplayTrack with excludeOnlineTracks skips online sources cleanly`() {
        val now = 1_800_000_000_000L
        val current = DownloadedTrack(
            id = 1L,
            title = "Offline Seed",
            artist = "Artist A",
            album = "Album A",
            durationSeconds = 200,
            localFilePath = "/storage/emulated/0/Music/seed.flac"
        )
        val onlineCandidate = DownloadedTrack(
            id = -900L,
            title = "Stream Only",
            artist = "Artist A",
            album = "Album A",
            durationSeconds = 210,
            localFilePath = "https://stream.example.com/song.m4a",
            providerSource = "YouTube"
        )
        val offlineCandidate = DownloadedTrack(
            id = 2L,
            title = "Local Followup",
            artist = "Artist A",
            album = "Album A",
            durationSeconds = 205,
            localFilePath = "/storage/emulated/0/Music/followup.flac"
        )

        val picked = RecommendationEngine.pickNextAutoplayTrack(
            currentTrack = current,
            cachedRecommendations = listOf(onlineCandidate),
            history = emptyList(),
            libraryTracks = listOf(current, onlineCandidate, offlineCandidate),
            nowMs = now,
            excludeOnlineTracks = true
        )
        assertNotNull(picked)
        assertEquals(offlineCandidate.id, picked!!.id)
    }
}
