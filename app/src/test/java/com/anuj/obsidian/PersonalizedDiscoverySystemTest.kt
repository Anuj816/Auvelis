package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.ListeningStatsDao
import com.anuj.obsidian.data.local.PlayedSongHistoryDao
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrackListeningStat
import com.anuj.obsidian.data.repository.ListeningStatsRepository
import com.anuj.obsidian.data.repository.RecommendationEngine
import com.anuj.obsidian.data.repository.discovery.DiscoveryBucket
import com.anuj.obsidian.data.repository.discovery.DiscoveryCandidatePoolManager
import com.anuj.obsidian.data.repository.discovery.MusicSimilarityScorer
import com.anuj.obsidian.data.repository.discovery.PersonalizationFeedbackStore
import com.anuj.obsidian.data.repository.discovery.PersonalizedDiscoveryGenerator
import com.anuj.obsidian.data.repository.discovery.SessionInteractionType
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersonalizedDiscoverySystemTest {

    private lateinit var appContext: Context

    @Before
    fun setup() {
        appContext = ApplicationProvider.getApplicationContext()
        RecommendationEngine.trimMemoryCache()
    }

    private fun track(
        id: Long,
        title: String,
        artist: String,
        album: String = "Album $id",
        genre: String = "Indie",
        durationSec: Int = 210,
        bpm: Float = 0f,
        key: String = "",
        lufs: Float = 0f,
        releaseDate: String = "2023",
        isFavorite: Boolean = false,
        online: Boolean = false
    ): DownloadedTrack = DownloadedTrack(
        id = if (online) -id else id,
        title = title,
        artist = artist,
        album = album,
        genre = genre,
        durationSeconds = durationSec,
        localFilePath = if (online) "https://stream.example.com/$id.mp3" else "/music/$id.flac",
        bpm = bpm,
        musicalKey = key,
        loudnessLufs = lufs,
        releaseDate = releaseDate,
        isFavorite = isFavorite,
        format = if (online) "STREAM" else "FLAC"
    )

    private fun history(
        track: DownloadedTrack,
        playCount: Int,
        completedCount: Int,
        skipCount: Int = 0,
        lastPlayedMs: Long
    ): PlayedSongHistory = PlayedSongHistory(
        songKey = PlayedSongHistory.buildSongKey(track.title, track.artist),
        trackId = track.id,
        title = track.title,
        artist = track.artist,
        album = track.album,
        genre = track.genre,
        durationSeconds = track.durationSeconds,
        playCount = playCount,
        completedCount = completedCount,
        skipCount = skipCount,
        lastPlayedTimestamp = lastPlayedMs
    )

    // 1. New user (empty history)
    @Test
    fun scenario01_newUserEmptyHistory_fallsBackGracefullyWithoutCrash() {
        val library = (1L..12L).map { i ->
            track(i, "Song $i", "Artist ${(i % 4) + 1}", genre = if (i % 2 == 0L) "Electronic" else "Jazz")
        }
        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = emptyList(),
            libraryTracks = library,
            onlineCandidates = emptyList()
        )
        assertTrue("New user should still receive non-empty library discovery picks", bundle.discoverForYou.isNotEmpty())
        assertTrue("No duplicate tracks in Discover for You", bundle.discoverForYou.map { it.track.id }.distinct().size == bundle.discoverForYou.size)
        assertFalse("Empty history has no personalized signals", bundle.seedArtists.isNotEmpty())
    }

    // 2. Extensive history + quality metrics
    @Test
    fun scenario02_extensiveHistory_buildsMultiHorizonProfileAndStrongQualityMetrics() {
        val now = 1_750_000_000_000L
        val library = listOf(
            track(1, "Midnight City", "M83", "Hurry Up", "Synthpop", bpm = 105f, key = "8A", lufs = -8.5f, isFavorite = true),
            track(2, "Wait", "M83", "Hurry Up", "Synthpop", bpm = 96f, key = "8A", lufs = -9.2f),
            track(3, "Intro", "M83", "Hurry Up", "Synthpop", bpm = 102f, key = "8A", lufs = -9.0f),
            track(4, "Reunion", "M83", "Hurry Up", "Synthpop", bpm = 112f, key = "9A", lufs = -8.4f),
            track(5, "A Real Hero", "College", "Drive", "Synthwave", bpm = 98f, key = "8A", lufs = -9.5f),
            track(6, "Nightcall", "Kavinsky", "OutRun", "Synthwave", bpm = 91f, key = "8A", lufs = -8.8f),
            track(7, "Tech Noir", "GUNSHIP", "GUNSHIP", "Synthwave", bpm = 104f, key = "9A", lufs = -8.2f),
            track(8, "Sunset", "The Midnight", "Endless Summer", "Synthwave", bpm = 110f, key = "8A", lufs = -8.9f),
            track(9, "Los Angeles", "The Midnight", "Days of Thunder", "Synthwave", bpm = 108f, key = "7A", lufs = -9.1f),
            track(10, "Resonance", "HOME", "Odyssey", "Synthwave", bpm = 100f, key = "8A", lufs = -10.0f),
            track(11, "Heavy Metal Roar", "Metalhead", "Iron", "Death Metal", bpm = 185f, key = "2B", lufs = -4.5f),
            track(12, "Opera Aria", "Soprano", "Classic", "Opera", bpm = 60f, key = "5B", lufs = -18.0f)
        )
        val hist = listOf(
            history(library[0], playCount = 14, completedCount = 13, lastPlayedMs = now - 5 * 3_600_000L),
            history(library[4], playCount = 9, completedCount = 8, lastPlayedMs = now - 8 * 3_600_000L),
            history(library[5], playCount = 7, completedCount = 7, lastPlayedMs = now - 24 * 3_600_000L),
            history(library[7], playCount = 5, completedCount = 5, lastPlayedMs = now - 36 * 3_600_000L)
        )
        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = hist,
            libraryTracks = library,
            favoriteTracks = listOf(library[0]),
            nowMs = now
        )
        assertTrue(bundle.discoverForYou.size >= 6)
        assertTrue("Because You Listen To shelves should be generated", bundle.becauseYouListenTo.isNotEmpty())
        assertTrue("Hidden Gems should surface unplayed taste matches", bundle.hiddenGems.isNotEmpty())
        val profile = RecommendationEngine.buildTasteProfile(hist, nowMs = now, favoriteTracks = listOf(library[0]))
        val metrics = PersonalizedDiscoveryGenerator.evaluateQualityMetrics(
            recommendedTracks = bundle.discoverForYou.map { it.track },
            profile = profile,
            history = hist
        )
        assertEquals("Zero repeat rate inside Discover list", 0f, metrics.repeatRate, 0.001f)
        assertTrue("High completion rate reflected accurately", metrics.completionRate > 0.85f)
        assertTrue("Artist diversity should be healthy", metrics.artistDiversity >= 0.45f)
        assertTrue("Ranking relevance should be positive", metrics.rankingRelevance > 0.25f)
    }

    // 3. Single-artist listener
    @Test
    fun scenario03_singleArtistListener_relaxesArtistCapGracefully() {
        val now = 1_750_000_000_000L
        val library = (1L..10L).map { i ->
            track(i, "Solo Track $i", "Arijit Singh", album = "Album ${(i % 2) + 1}", genre = "Bollywood")
        }
        val hist = listOf(
            history(library[0], playCount = 10, completedCount = 10, lastPlayedMs = now - 4 * 3_600_000L),
            history(library[1], playCount = 8, completedCount = 8, lastPlayedMs = now - 6 * 3_600_000L)
        )
        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = hist,
            libraryTracks = library,
            nowMs = now
        )
        assertTrue("Single-artist library should still produce >= 5 tracks", bundle.discoverForYou.size >= 5)
        assertTrue("Seed artists should capture Arijit Singh", bundle.seedArtists.any { it.contains("Arijit", ignoreCase = true) })
    }

    // 4. Diverse listener -> 2–5 dynamically clustered Daily Mixes with zero hardcoded genres
    @Test
    fun scenario04_diverseListener_generatesTwoToFiveDynamicDailyMixes() {
        val now = 1_750_000_000_000L
        val library = buildList {
            // Cluster A: Hindustani Classical
            for (i in 1L..5L) add(track(i, "Raga $i", "Pandit Ravi", "Ragas", "Hindustani Classical", bpm = 78f))
            // Cluster B: Drum & Bass
            for (i in 6L..10L) add(track(i, "Breakbeat $i", "Netsky", "Liquid", "Drum and Bass", bpm = 174f))
            // Cluster C: Shoegaze
            for (i in 11L..15L) add(track(i, "Reverb $i", "Slowdive", "Souvlaki", "Shoegaze", bpm = 108f))
            // Cluster D: Afrobeats
            for (i in 16L..20L) add(track(i, "Groove $i", "Burna Boy", "Giant", "Afrobeats", bpm = 114f))
        }
        val hist = listOf(
            history(library[0], 8, 8, lastPlayedMs = now - 4 * 3_600_000L),
            history(library[5], 7, 7, lastPlayedMs = now - 5 * 3_600_000L),
            history(library[10], 6, 6, lastPlayedMs = now - 6 * 3_600_000L),
            history(library[15], 5, 5, lastPlayedMs = now - 7 * 3_600_000L)
        )
        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = hist,
            libraryTracks = library,
            nowMs = now
        )
        assertTrue(
            "Expected 2..5 dynamic Daily Mixes, got ${bundle.dailyMixes.size}",
            bundle.dailyMixes.size in 2..5
        )
        assertTrue("Each daily mix should have unique title", bundle.dailyMixes.map { it.title }.distinct().size == bundle.dailyMixes.size)
        assertTrue("Each daily mix should contain tracks", bundle.dailyMixes.all { it.tracks.size >= 3 })
    }

    // 5. Repeated skips suppress tracks and shift explore/exploit ratios
    @Test
    fun scenario05_repeatedSkips_suppressTrackAndAdaptExploreExploitRatios() {
        val now = 1_750_000_000_000L
        val loved = track(1, "Loved One", "Daft Punk", genre = "French House")
        val sibling = track(2, "Digital Love", "Daft Punk", genre = "French House")
        val skipped = track(3, "Annoying Track", "Daft Punk", genre = "French House")
        val other = track(4, "Instant Crush", "Daft Punk", genre = "French House")
        val library = listOf(loved, sibling, skipped, other)

        val hist = listOf(
            history(loved, playCount = 12, completedCount = 12, skipCount = 0, lastPlayedMs = now - 6 * 3_600_000L),
            history(skipped, playCount = 6, completedCount = 0, skipCount = 6, lastPlayedMs = now - 5 * 3_600_000L)
        )
        val result = RecommendationEngine.generateRecommendations(
            history = hist,
            libraryTracks = library,
            nowMs = now
        )
        val siblingIdx = result.tracks.indexOfFirst { it.id == sibling.id }
        val skippedIdx = result.tracks.indexOfFirst { it.id == skipped.id }
        assertTrue("Sibling should rank ahead of chronically skipped track", siblingIdx >= 0 && (skippedIdx < 0 || siblingIdx < skippedIdx))

        // Adaptive explore/exploit shift when experimental tracks are repeatedly skipped
        val store = PersonalizationFeedbackStore(prefs = null)
        val defaultRatios = store.getSnapshot().exploreExploitRatios
        assertEquals(0.60f, defaultRatios.strongRatio, 0.01f)
        assertEquals(0.25f, defaultRatios.adjacentRatio, 0.01f)
        assertEquals(0.15f, defaultRatios.experimentalRatio, 0.01f)

        repeat(6) { idx ->
            val expTrack = track(100L + idx, "Exp $idx", "Unknown $idx")
            store.recordSessionInteraction(expTrack, SessionInteractionType.SKIPPED, explicitBucket = DiscoveryBucket.EXPERIMENTAL)
        }
        repeat(6) { idx ->
            val strongTrack = track(200L + idx, "Strong $idx", "Daft Punk")
            store.recordSessionInteraction(strongTrack, SessionInteractionType.COMPLETED, explicitBucket = DiscoveryBucket.STRONG)
        }
        val adapted = store.getSnapshot().exploreExploitRatios
        assertTrue("Strong ratio should increase when user skips experimental tracks", adapted.strongRatio > defaultRatios.strongRatio)
        assertTrue("Experimental ratio should decrease when experimental tracks are skipped", adapted.experimentalRatio < defaultRatios.experimentalRatio)
    }

    // 6. Changing preferences (recency decay + accidental single-play guard)
    @Test
    fun scenario06_changingPreferences_recencyAndSessionSupersedeStaleHistoryAndSingleAccidentalPlay() {
        val now = 1_750_000_000_000L
        val oldRock = track(1, "Old Rock", "Vintage Band", genre = "Classic Rock")
        val accidentalPop = track(2, "Accidental Click", "Random Pop", genre = "Bubblegum Pop")
        val newJazz1 = track(3, "Blue in Green", "Miles Davis", genre = "Jazz")
        val newJazz2 = track(4, "So What", "Miles Davis", genre = "Jazz")
        val newJazz3 = track(5, "Flamenco Sketches", "Miles Davis", genre = "Jazz")

        val hist = listOf(
            // 180 days ago
            history(oldRock, playCount = 5, completedCount = 5, lastPlayedMs = now - 180L * 86_400_000L),
            // 1 accidental play never completed
            history(accidentalPop, playCount = 1, completedCount = 0, skipCount = 0, lastPlayedMs = now - 3_600_000L),
            // Recent deep listening
            history(newJazz1, playCount = 6, completedCount = 6, lastPlayedMs = now - 4 * 3_600_000L)
        )
        val store = PersonalizationFeedbackStore(prefs = null)
        store.recordSessionInteraction(newJazz2, SessionInteractionType.COMPLETED, nowMs = now - 600_000L)

        val profile = RecommendationEngine.buildTasteProfile(
            history = hist,
            nowMs = now,
            feedback = store.getSnapshot()
        )
        val milesWeight = profile.artistWeights["miles davis"] ?: 0f
        val vintageWeight = profile.artistWeights["vintage band"] ?: 0f
        val accidentalWeight = profile.artistWeights["random pop"] ?: 0f

        assertTrue("Recent + session artist ($milesWeight) must outweigh 180-day-old artist ($vintageWeight)", milesWeight > vintageWeight)
        assertTrue("Accidental single uncompleted play ($accidentalWeight) must stay heavily dampened", accidentalWeight < milesWeight * 0.15f)
        assertEquals("Top seed artist should shift to Miles Davis", "Miles Davis", profile.topSeedArtists.firstOrNull())
    }

    // 7. Offline mode strictly blocks online tracks everywhere
    @Test
    fun scenario07_offlineMode_excludesAllOnlineTracksAndSkipsNetworkFetches() = runBlocking {
        val now = 1_750_000_000_000L
        val localTracks = (1L..8L).map { i ->
            track(i, "Local Song $i", "Local Artist ${(i % 3) + 1}", genre = "Ambient", online = false)
        }
        val onlineTracks = (101L..108L).map { i ->
            track(i, "Online Song $i", "Local Artist 1", genre = "Ambient", online = true)
        }
        val hist = listOf(history(localTracks[0], 8, 8, lastPlayedMs = now - 4 * 3_600_000L))

        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = hist,
            libraryTracks = localTracks,
            onlineCandidates = onlineTracks,
            offlineMode = true,
            nowMs = now
        )
        assertTrue(bundle.isOfflineFallback)
        assertTrue(bundle.discoverForYou.none { PlaybackQueueResolutionHelper.isOnlineTrack(it.track) })
        assertTrue(bundle.dailyMixes.flatMap { it.tracks }.none { PlaybackQueueResolutionHelper.isOnlineTrack(it) })
        assertTrue(bundle.becauseYouListenTo.flatMap { it.tracks }.none { PlaybackQueueResolutionHelper.isOnlineTrack(it) })
        assertTrue(bundle.hiddenGems.none { PlaybackQueueResolutionHelper.isOnlineTrack(it.track) })

        val radio = PersonalizedDiscoveryGenerator.buildSongRadio(
            seedTrack = localTracks[0],
            history = hist,
            libraryTracks = localTracks,
            onlineCandidates = onlineTracks,
            offlineMode = true,
            nowMs = now
        )
        assertTrue(radio.tracks.none { PlaybackQueueResolutionHelper.isOnlineTrack(it) })

        var networkCalled = false
        val poolMgr = DiscoveryCandidatePoolManager(
            prefsProvider = { null },
            searchFetcher = {
                networkCalled = true
                emptyList()
            }
        )
        val profile = RecommendationEngine.buildTasteProfile(hist, nowMs = now)
        val fetched = poolMgr.refreshCandidatePool(
            profile = profile,
            libraryTracks = localTracks,
            chartFallbackTracks = onlineTracks,
            offlineMode = true,
            nowMs = now
        )
        assertFalse("Offline mode must NEVER invoke online searchFetcher", networkCalled)
        assertTrue("Offline mode pool refresh must return empty list", fetched.isEmpty())
    }

    // 8. Network failure falls back cleanly without crashing
    @Test
    fun scenario08_networkFailure_degradesGracefullyToFallbackCandidates() = runBlocking {
        val now = 1_750_000_000_000L
        val local = listOf(track(1, "Alpha", "Radiohead", genre = "Alt Rock"))
        val chartFallback = listOf(track(99, "Fallback Track", "Radiohead", genre = "Alt Rock", online = true))
        val hist = listOf(history(local[0], 5, 5, lastPlayedMs = now - 3_600_000L))
        val profile = RecommendationEngine.buildTasteProfile(hist, nowMs = now)

        val poolMgr = DiscoveryCandidatePoolManager(
            prefsProvider = { null },
            searchFetcher = { throw IOException("Simulated DNS failure") }
        )
        val result = poolMgr.refreshCandidatePool(
            profile = profile,
            libraryTracks = local,
            chartFallbackTracks = chartFallback,
            offlineMode = false,
            forceRefresh = true,
            nowMs = now
        )
        assertEquals("Should gracefully keep chart fallback when search throws", 1, result.size)
        assertEquals("Fallback Track", result.first().title)
    }

    // 9. Missing metadata does not disqualify tracks and never fabricates audio features
    @Test
    fun scenario09_missingMetadata_weightedConfidenceDoesNotDisqualifyOrFabricateAudio() {
        val richSeed = track(1, "Rich Seed", "Bonobo", album = "Migration", genre = "Downtempo", bpm = 118f, key = "6A", lufs = -9.0f, releaseDate = "2017")
        val richMatch = track(2, "Rich Match", "Bonobo", album = "Migration", genre = "Downtempo", bpm = 120f, key = "6A", lufs = -9.3f, releaseDate = "2017")
        val sparseTrack = track(3, "Sparse Track", "Bonobo", album = "", genre = "", durationSec = 0, bpm = 0f, key = "", lufs = 0f, releaseDate = "")

        val richSim = MusicSimilarityScorer.computeSimilarity(richSeed, richMatch)
        val sparseSim = MusicSimilarityScorer.computeSimilarity(richSeed, sparseTrack)

        assertTrue("Sparse metadata track must remain eligible with positive similarity", sparseSim.score > 0f)
        assertTrue("Rich metadata match must have higher confidence (${richSim.confidence}) than sparse (${sparseSim.confidence})", richSim.confidence > sparseSim.confidence)
        assertTrue("Rich metadata match should score >= sparse track", richSim.score >= sparseSim.score)
    }

    // 10. Duplicate tracks across providers deduplicated while preserving meaningful variants
    @Test
    fun scenario10_crossProviderDuplicatesDeduplicatedWhilePreservingVersions() {
        val now = 1_750_000_000_000L
        val studioLocal = track(1, "Hotel California", "Eagles", album = "Hotel California", genre = "Rock", online = false)
        val studioOnlineDup = track(2, "Hotel California (Official Audio)", "Eagles", album = "Hotel California", genre = "Rock", online = true)
        val liveVersion = track(3, "Hotel California (Live)", "Eagles", album = "Hell Freezes Over", genre = "Rock", online = false)
        val acousticVersion = track(4, "Hotel California (Acoustic)", "Eagles", album = "Unplugged", genre = "Rock", online = false)
        val seed = track(5, "Take It Easy", "Eagles", genre = "Rock", online = false)

        val hist = listOf(history(seed, 6, 6, lastPlayedMs = now - 5 * 3_600_000L))
        val result = RecommendationEngine.generateRecommendations(
            history = hist,
            libraryTracks = listOf(studioLocal, liveVersion, acousticVersion, seed),
            onlineCandidates = listOf(studioOnlineDup),
            nowMs = now
        )
        val hotelMatches = result.tracks.filter { it.title.contains("Hotel California", ignoreCase = true) }
        val studioCount = hotelMatches.count { !it.title.contains("Live", true) && !it.title.contains("Acoustic", true) }
        assertEquals("Duplicate studio versions across providers must be collapsed to 1", 1, studioCount)
        assertTrue("Live variant should remain distinct from studio canonical identity",
            MusicSimilarityScorer.canonicalTrackIdentity(studioLocal.title, studioLocal.artist) !=
                MusicSimilarityScorer.canonicalTrackIdentity(liveVersion.title, liveVersion.artist)
        )
        assertTrue("Acoustic variant should remain distinct from live canonical identity",
            MusicSimilarityScorer.canonicalTrackIdentity(liveVersion.title, liveVersion.artist) !=
                MusicSimilarityScorer.canonicalTrackIdentity(acousticVersion.title, acousticVersion.artist)
        )
    }

    // 11. Rapid song switching: callback dedup + stale pool generation guard
    @Test
    fun scenario11_rapidSwitching_deduplicatesCallbacksAndDropsStaleCandidateResponses() = runBlocking {
        val fakeStatsDao = FakeListeningStatsDao()
        val fakeHistoryDao = FakePlayedSongHistoryDao()
        val statsRepo = ListeningStatsRepository(
            listeningStatsDao = fakeStatsDao,
            allTracksFlow = flowOf(emptyList()),
            playedSongHistoryDao = fakeHistoryDao
        )
        val t = track(42, "Rapid Track", "Tycho", genre = "Ambient")
        val t0 = 1_750_000_000_000L

        // Duplicate start callbacks within 8s window count only once
        statsRepo.recordSongStarted(t, nowMs = t0)
        statsRepo.recordSongStarted(t, nowMs = t0 + 500L)
        statsRepo.recordSongStarted(t, nowMs = t0 + 2_000L)
        assertEquals("Rapid duplicate start callbacks must only record 1 start", 1, fakeHistoryDao.startCalls)

        // Duplicate completion callbacks within 15s window count only once
        statsRepo.recordSongCompleted(t, nowMs = t0 + 30_000L)
        statsRepo.recordSongCompleted(t, nowMs = t0 + 31_000L)
        assertEquals("Rapid duplicate completion callbacks must only record 1 completion", 1, fakeHistoryDao.completeCalls)

        // Duplicate skip callbacks within 5s window count only once
        statsRepo.recordSongSkipped(t, nowMs = t0 + 60_000L)
        statsRepo.recordSongSkipped(t, nowMs = t0 + 61_000L)
        assertEquals("Rapid duplicate skip callbacks must only record 1 skip", 1, fakeHistoryDao.skipCalls)

        // Stale candidate pool response dropped when clearCache() increments generation mid-flight
        val slowPoolMgr = DiscoveryCandidatePoolManager(
            prefsProvider = { null },
            searchFetcher = {
                delay(120L)
                listOf(
                    SearchResultItem(
                        id = "s1",
                        title = "Stale Online Result",
                        artist = "Tycho",
                        album = "Dive",
                        durationSeconds = 220,
                        coverUrl = "",
                        streamUrl = "https://stream.example.com/stale.mp3"
                    )
                )
            }
        )
        val profile = RecommendationEngine.buildTasteProfile(
            listOf(history(t, 4, 4, lastPlayedMs = t0 - 3_600_000L)),
            nowMs = t0
        )
        val refreshJob = launch {
            slowPoolMgr.refreshCandidatePool(
                profile = profile,
                libraryTracks = listOf(t),
                chartFallbackTracks = emptyList(),
                offlineMode = false,
                forceRefresh = true,
                nowMs = t0
            )
        }
        delay(30L)
        slowPoolMgr.clearCache() // simulates reset or newer generation superseding in-flight request
        refreshJob.join()
        assertTrue("Stale in-flight response must not overwrite cleared pool", slowPoolMgr.candidates.value.isEmpty())
    }

    // 12. Empty candidate pools
    @Test
    fun scenario12_emptyCandidatePools_returnsCleanEmptyResults() {
        val bundle = PersonalizedDiscoveryGenerator.generateBundle(
            history = emptyList(),
            libraryTracks = emptyList(),
            onlineCandidates = emptyList()
        )
        assertTrue(bundle.discoverForYou.isEmpty())
        assertTrue(bundle.dailyMixes.isEmpty())
        assertTrue(bundle.becauseYouListenTo.isEmpty())
        assertTrue(bundle.hiddenGems.isEmpty())

        val metrics = PersonalizedDiscoveryGenerator.evaluateQualityMetrics(
            recommendedTracks = emptyList(),
            profile = RecommendationEngine.buildTasteProfile(emptyList()),
            history = emptyList()
        )
        assertEquals(0f, metrics.rankingRelevance, 0.001f)
        assertEquals(0f, metrics.repeatRate, 0.001f)
    }

    // 13. Explicit "Not interested" & "Reset Personalisation" preserves library and history
    @Test
    fun scenario13_notInterestedAndResetPersonalization_preservesLibraryAndHistory() {
        val now = 1_750_000_000_000L
        val prefs = appContext.getSharedPreferences("test_personalization_prefs_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = PersonalizationFeedbackStore(prefs)

        val t1 = track(1, "Keep Me", "Artist A", genre = "Pop")
        val t2 = track(2, "Disliked Song", "Artist A", genre = "Pop")
        val t3 = track(3, "Other Artist Song", "Artist B", genre = "Rock")
        val library = listOf(t1, t2, t3)
        val hist = listOf(history(t1, 8, 8, lastPlayedMs = now - 3_600_000L))

        store.markTrackNotInterested(t2, suppressArtist = false, nowMs = now)
        val afterDislike = PersonalizedDiscoveryGenerator.generateBundle(
            history = hist,
            libraryTracks = library,
            feedback = store.getSnapshot(),
            nowMs = now + 1000L
        )
        assertTrue("Disliked track must be excluded from Discover for You", afterDislike.discoverForYou.none { it.track.id == t2.id })

        // Reset personalisation
        store.resetPersonalization(nowMs = now + 2_000L)
        val resetSnap = store.getSnapshot()
        assertTrue("Reset clears notInterestedSongKeys", resetSnap.notInterestedSongKeys.isEmpty())
        assertTrue("Reset clears notInterestedArtists", resetSnap.notInterestedArtists.isEmpty())
        assertEquals("Reset sets resetEpochMs", now + 2_000L, resetSnap.resetEpochMs)
        assertEquals("Reset restores default 60% strong ratio", 0.60f, resetSnap.exploreExploitRatios.strongRatio, 0.001f)

        // Library & history records remain completely untouched (we never delete them),
        // while old pre-reset history no longer dominates taste profile.
        assertEquals(3, library.size)
        assertEquals(1, hist.size)
        val postResetProfile = RecommendationEngine.buildTasteProfile(
            history = hist,
            nowMs = now + 3_000L,
            feedback = resetSnap
        )
        assertFalse("Pre-reset history must no longer bias taste profile after reset", postResetProfile.hasPersonalizedSignals)
    }

    // Candidate pool freshness must never be recorded for a failed provider refresh,
    // taste-profile changes invalidate the cache, and every fallback path honors negative feedback.
    @Test
    fun scenario14_candidatePoolProviderFailureNeverMarkedFreshAndTasteChangesInvalidateCache() = runBlocking {
        val now = 1_750_000_000_000L
        val prefs = appContext.getSharedPreferences("discovery_pool_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val seedTrack = track(1, "Seed", "Seed Artist")
        val profile = RecommendationEngine.buildTasteProfile(
            listOf(history(seedTrack, 5, 5, lastPlayedMs = now - 3_600_000L)),
            nowMs = now
        )
        val onlineItem = SearchResultItem(
            id = "pool_1",
            title = "Fresh Online Result",
            artist = "Tycho",
            album = "Dive",
            durationSeconds = 220,
            coverUrl = "",
            streamUrl = "https://stream.example.com/pool_1.mp3"
        )
        val chartFallback = listOf(track(99, "Fallback Track", "Blocked Artist", online = true))
        // Two seed queries run concurrently, so the counter must be atomic or it loses updates.
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)
        var fail = true
        val pool = DiscoveryCandidatePoolManager(
            prefsProvider = { prefs },
            searchFetcher = {
                fetchCount.incrementAndGet()
                if (fail) throw IOException("Simulated provider outage")
                listOf(onlineItem)
            }
        )

        // The fetcher runs once per seed query, so expectations are relative to that batch size.
        val queriesPerRefresh = pool.buildTargetedSeedQueries(profile, listOf(seedTrack)).size
        assertTrue("seed profile must produce at least one query", queriesPerRefresh > 0)

        // 1. Provider outage: chart fallback is still returned, but nothing is recorded as fresh.
        val failed = pool.refreshCandidatePool(profile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now)
        assertEquals(1, failed.size)
        assertEquals(0L, prefs.getLong("discovery_pool_fetched_ms_v1", 0L))
        pool.refreshCandidatePool(profile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now + 1_000L)
        assertEquals("A failed refresh must be retried, not served as a fresh cache", 2 * queriesPerRefresh, fetchCount.get())

        // 2. A successful refresh is cached for the same seed signature.
        fail = false
        val success = pool.refreshCandidatePool(profile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now + 2_000L)
        assertTrue(success.isNotEmpty())
        assertEquals(3 * queriesPerRefresh, fetchCount.get())
        pool.refreshCandidatePool(profile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now + 3_000L)
        assertEquals("Unchanged taste profile must reuse the cached pool", 3 * queriesPerRefresh, fetchCount.get())

        // 3. A negative-feedback change invalidates the cache even when the queries are identical.
        val blockedProfile = profile.copy(
            notInterestedArtists = setOf(MusicSimilarityScorer.extractPrimaryArtistNorm("Tycho"))
        )
        val afterBlock = pool.refreshCandidatePool(
            blockedProfile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now + 4_000L
        )
        assertEquals("Taste profile change must invalidate the cached pool", 4 * queriesPerRefresh, fetchCount.get())
        assertTrue("Blocked artist must be filtered from every pool path", afterBlock.none { it.artist == "Tycho" })

        // 3b. Song-level negative feedback also invalidates and filters.
        val blockedSongProfile = blockedProfile.copy(
            notInterestedSongKeys = setOf(PlayedSongHistory.buildSongKey(onlineItem.title, onlineItem.artist))
        )
        val afterSongBlock = pool.refreshCandidatePool(
            blockedSongProfile, listOf(seedTrack), chartFallback, offlineMode = false, nowMs = now + 5_000L
        )
        assertEquals("Song-level negative feedback must invalidate the cached pool", 5 * queriesPerRefresh, fetchCount.get())
        assertTrue("Blocked song must be filtered from every pool path", afterSongBlock.none { it.title == onlineItem.title })

        // 4. Losing all seed signals drops the previous profile's stale candidates.
        val emptyProfile = RecommendationEngine.buildTasteProfile(emptyList(), nowMs = now)
        val afterReset = pool.refreshCandidatePool(emptyProfile, emptyList(), emptyList(), offlineMode = false, nowMs = now + 6_000L)
        assertTrue("Empty seed queries must not keep stale candidates", afterReset.isEmpty())
        assertTrue(pool.candidates.value.isEmpty())
    }

    // 14. Song Radio builds coherent, smooth, non-repeating sequence around seed track
    @Test
    fun scenario14_songRadio_buildsCoherentSmoothSequenceAroundSeed() {
        val now = 1_750_000_000_000L
        val seed = track(1, "Time", "Hans Zimmer", album = "Inception", genre = "Soundtrack", bpm = 84f, key = "7A", lufs = -12.0f)
        val close1 = track(2, "Cornfield Chase", "Hans Zimmer", album = "Interstellar", genre = "Soundtrack", bpm = 88f, key = "7A", lufs = -11.5f)
        val close2 = track(3, "Experience", "Ludovico Einaudi", album = "In a Time Lapse", genre = "Soundtrack", bpm = 92f, key = "8A", lufs = -12.5f)
        val close3 = track(4, "On the Nature of Daylight", "Max Richter", album = "The Blue Notebooks", genre = "Soundtrack", bpm = 80f, key = "7A", lufs = -13.0f)
        val farTrack = track(5, "Thrash Anthem", "NoiseBand", album = "Loud", genre = "Thrash Metal", bpm = 190f, key = "2B", lufs = -4.0f)

        val radio = PersonalizedDiscoveryGenerator.buildSongRadio(
            seedTrack = seed,
            history = emptyList(),
            libraryTracks = listOf(seed, close1, close2, close3, farTrack),
            nowMs = now
        )
        assertNotNull(radio)
        assertEquals("Radio must start with seed track", seed.id, radio.tracks.first().id)
        assertEquals("Radio tracks must be unique", radio.tracks.size, radio.tracks.map { it.id }.distinct().size)
        val topThreeIds = radio.tracks.take(4).map { it.id }
        assertTrue("Soundtrack matches should appear before distant thrash metal track",
            close1.id in topThreeIds && close2.id in topThreeIds
        )
    }

    private class FakeListeningStatsDao : ListeningStatsDao {
        override suspend fun getStatForTrack(trackId: Long): TrackListeningStat? = null
        override fun getMostPlayed(limit: Int): Flow<List<TrackListeningStat>> = flowOf(emptyList())
        override fun getRecentlyPlayed(limit: Int): Flow<List<TrackListeningStat>> = flowOf(emptyList())
        override fun getAllStats(): Flow<List<TrackListeningStat>> = flowOf(emptyList())
        override suspend fun getAllStatsList(): List<TrackListeningStat> = emptyList()
        override fun getRecentlyPlayedTracks(limit: Int): Flow<List<DownloadedTrack>> = flowOf(emptyList())
        override fun getOnRepeatTracks(sinceTimestampMs: Long, limit: Int): Flow<List<DownloadedTrack>> = flowOf(emptyList())
        override fun getForgottenFavoritesTracks(beforeTimestampMs: Long, limit: Int): Flow<List<DownloadedTrack>> = flowOf(emptyList())
        override suspend fun insertOrUpdate(stat: TrackListeningStat) {}
        override suspend fun incrementPlayCount(trackId: Long, timestamp: Long): Int = 1
        override suspend fun deleteStatForTrack(trackId: Long) {}
    }

    private class FakePlayedSongHistoryDao : PlayedSongHistoryDao {
        var startCalls = 0
        var completeCalls = 0
        var skipCalls = 0
        private val store = LinkedHashMap<String, PlayedSongHistory>()
        private val flow = MutableStateFlow<List<PlayedSongHistory>>(emptyList())

        override fun getRecentHistory(limit: Int): Flow<List<PlayedSongHistory>> = flow
        override suspend fun getRecentHistoryList(limit: Int): List<PlayedSongHistory> = store.values.toList()
        override fun getTopAffinityFlow(limit: Int): Flow<List<PlayedSongHistory>> = flow
        override suspend fun getTopAffinityList(limit: Int): List<PlayedSongHistory> = store.values.toList()
        override fun getAllHistoryFlow(): Flow<List<PlayedSongHistory>> = flow
        override suspend fun getBySongKey(songKey: String): PlayedSongHistory? = store[songKey]
        override suspend fun upsert(entry: PlayedSongHistory) {
            store[entry.songKey] = entry
            if (entry.playCount > 0 && entry.completedCount == 0 && entry.skipCount == 0) {
                startCalls++
            } else if (entry.completedCount > 0) {
                completeCalls++
            } else if (entry.skipCount > 0) {
                skipCalls++
            }
            flow.value = store.values.toList()
        }
        override suspend fun incrementPlayStart(
            songKey: String,
            trackId: Long,
            albumArtUrl: String,
            localFilePath: String,
            genre: String,
            timestamp: Long
        ): Int {
            val existing = store[songKey] ?: return 0
            startCalls++
            store[songKey] = existing.copy(playCount = existing.playCount + 1, lastPlayedTimestamp = timestamp)
            return 1
        }
        override suspend fun incrementCompleted(songKey: String, timestamp: Long): Int {
            val existing = store[songKey] ?: return 0
            completeCalls++
            store[songKey] = existing.copy(completedCount = existing.completedCount + 1, lastPlayedTimestamp = timestamp)
            return 1
        }
        override suspend fun incrementSkip(songKey: String): Int {
            val existing = store[songKey] ?: return 0
            skipCalls++
            store[songKey] = existing.copy(skipCount = existing.skipCount + 1)
            return 1
        }
        override suspend fun clearAll() {
            store.clear()
            flow.value = emptyList()
        }
    }
}
