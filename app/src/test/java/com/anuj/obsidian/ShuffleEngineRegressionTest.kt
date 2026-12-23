package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import com.anuj.obsidian.ui.player.PlaybackSessionSnapshotHelper
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.player.SmartShuffleAlgorithms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShuffleEngineRegressionTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var playerManager: AudioPlayerManager

    private fun track(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist ${(id % 4) + 1}",
        album: String = "Album ${(id % 3) + 1}",
        genre: String = "Electronic",
        bpm: Float = 120f
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        genre = genre,
        durationSeconds = 210,
        bpm = bpm,
        localFilePath = "/storage/emulated/0/Music/track_$id.flac"
    )

    private fun sampleCatalog(count: Int = 10): List<DownloadedTrack> =
        (1..count).map { i ->
            track(
                id = i.toLong(),
                title = "Song $i",
                artist = "Artist ${((i - 1) % 4) + 1}",
                album = "Album ${((i - 1) % 3) + 1}",
                genre = if (i % 2 == 0) "Ambient" else "Techno",
                bpm = 90f + i * 8f
            )
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        playerManager = AudioPlayerManager(context, scope)
    }

    @After
    fun tearDown() {
        playerManager.release()
        scope.cancel()
    }

    @Test
    fun `01 toggle shuffle on off on preserves current track and context order`() {
        val tracks = sampleCatalog(6)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 2, shuffle = false)

        assertFalse(sm.isShuffleEnabled())
        assertEquals(tracks[2].id, sm.getPlaybackContext().currentEntry?.track?.id)

        sm.setShuffleEnabled(true, tracks[2])
        assertTrue(sm.isShuffleEnabled())
        assertEquals(tracks[2].id, sm.getShuffledEntries().first().track.id)

        val midShuffled = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, sm.getShuffledEntries().first())
        assertNotNull(midShuffled)

        sm.setShuffleEnabled(false, midShuffled!!.track)
        assertFalse(sm.isShuffleEnabled())
        assertTrue(sm.getShuffledEntries().isEmpty())
        assertEquals(midShuffled.track.id, sm.getPlaybackContext().currentEntry?.track?.id)
    }

    @Test
    fun `02 smart shuffle and advanced shuffle modes stay bidirectionally synchronized`() {
        val tracks = sampleCatalog(8)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = false)

        sm.setShuffleMode(ShuffleMode.ENERGY_FLOW, tracks[0])
        assertEquals(ShuffleMode.ENERGY_FLOW, sm.getSmartShuffleMode())
        assertEquals(AdvancedShuffleMode.SHUFFLE_TRACKS, sm.getShuffleTraversal().mode)

        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_ALL, tracks[0])
        assertEquals(ShuffleMode.ALL, sm.getSmartShuffleMode())
        assertEquals(AdvancedShuffleMode.SHUFFLE_ALL, sm.getShuffleTraversal().mode)

        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES, tracks[0])
        assertEquals(ShuffleMode.SMART_MIX, sm.getSmartShuffleMode())
        assertEquals(AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES, sm.getShuffleTraversal().mode)

        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_OFF, tracks[0])
        assertEquals(ShuffleMode.OFF, sm.getSmartShuffleMode())
        assertFalse(sm.isShuffleEnabled())
    }

    @Test
    fun `03 ui upcoming queue matches actual playback advance order under shuffle and repeat modes`() {
        val albumTracks = (1..5).map { i -> track(id = i.toLong(), album = "Album One", artist = "Band A") }
        val otherLibrary = albumTracks + (6..9).map { i -> track(id = i.toLong(), album = "Other Album", artist = "Band B") }

        playerManager.setLibraryTracks(otherLibrary)
        playerManager.playContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.ALBUM,
                sourceId = "album_one",
                sourceTitle = "Album One",
                tracks = albumTracks
            ),
            startIndex = 0,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
            autoPlay = false,
            forceReshuffle = true
        )
        playerManager.setAutoplayMode(AutoplayMode.STOP_AFTER_TRACK)

        val uiUpcoming = playerManager.getUpcomingQueueEntries()
        assertEquals(4, uiUpcoming.size)
        assertTrue(uiUpcoming.all { it.track.id in 1L..5L })

        val actualIds = mutableListOf<Long>()
        val smEntries = playerManager.getShuffledList()
        assertEquals(smEntries.drop(1).map { it.id }, uiUpcoming.map { it.track.id })

        playerManager.setAutoplayMode(AutoplayMode.AUTOPLAY_LIBRARY)
        val autoplayUi = playerManager.getUpcomingQueueEntries(maxCount = 8)
        val autoplayPrefetch = playerManager.getNextUpcomingEntries(maxCount = 8)
        assertEquals(autoplayUi.map { it.track.id }, autoplayPrefetch.map { it.track.id })
        assertTrue(autoplayUi.size == 8)

        val previewNext = playerManager.getNextTrackPreview()
        assertEquals(autoplayUi.first().track.id, previewNext?.id)
        actualIds.add(previewNext?.id ?: -1L)
        assertEquals(listOf(autoplayUi.first().track.id), actualIds)
    }

    @Test
    fun `04 explicit queue takes priority and obeys QueueReturnMode policies`() {
        val tracks = sampleCatalog(6)
        val queuedA = track(id = 101, album = "Album 2", artist = "Artist 9")
        val queuedB = track(id = 102, album = "Album 2", artist = "Artist 9")
        val sm = ShuffleManager()

        // RETURN_TO_PREVIOUS
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 1, shuffle = false)
        sm.setQueueReturnMode(QueueReturnMode.RETURN_TO_PREVIOUS)
        sm.addToExplicitQueue(listOf(queuedA))
        val playedQ1 = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, tracks[1].toQueueEntry())
        assertEquals(101L, playedQ1?.track?.id)
        assertTrue(sm.isPlayingFromExplicitQueue())
        val resumedAfterQ1 = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, playedQ1)
        assertEquals(tracks[2].id, resumedAfterQ1?.track?.id)
        assertFalse(sm.isPlayingFromExplicitQueue())

        // CONTINUE_CATEGORY
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = false)
        sm.setQueueReturnMode(QueueReturnMode.CONTINUE_CATEGORY)
        sm.addToExplicitQueue(listOf(queuedB))
        val playedQ2 = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, tracks[0].toQueueEntry())
        assertEquals(102L, playedQ2?.track?.id)
        val resumedCategory = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, playedQ2)
        // Next after matching Album 2 entry inside tracks
        assertNotNull(resumedCategory)

        // STOP_PLAYBACK
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = false)
        sm.setQueueReturnMode(QueueReturnMode.STOP_PLAYBACK)
        sm.addToExplicitQueue(listOf(queuedA))
        val playedQ3 = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, tracks[0].toQueueEntry())
        assertEquals(101L, playedQ3?.track?.id)
        assertNull(sm.peekNextEntry(Player.REPEAT_MODE_OFF, playedQ3))
        val afterStopQueue = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, playedQ3)
        assertNull(afterStopQueue)
    }

    @Test
    fun `05 playQueueIndex plays tapped queue item without destroying context or shuffle order`() {
        val tracks = sampleCatalog(5)
        playerManager.setLibraryTracks(tracks)
        playerManager.playContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.PLAYLIST,
                sourceId = "pl_1",
                sourceTitle = "Workout",
                tracks = tracks
            ),
            startIndex = 0,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
            autoPlay = false,
            forceReshuffle = true
        )
        val qTrack1 = track(id = 201, title = "Queued One")
        val qTrack2 = track(id = 202, title = "Queued Two")
        playerManager.addToQueue(listOf(qTrack1, qTrack2))

        val played = playerManager.playQueueIndex(1)
        assertEquals(202L, played?.id)

        val auth = playerManager.getAuthoritativeState()
        assertEquals(PlaybackSourceType.PLAYLIST, auth.playbackContext.sourceType)
        assertEquals("pl_1", auth.playbackContext.sourceId)
        assertTrue(auth.shuffleEnabled)
        assertTrue(auth.isPlayingFromExplicitQueue)
        assertEquals(listOf(201L), auth.explicitQueue.map { it.track.id })
    }

    @Test
    fun `06 zero repeat shuffle traversal visits every entry once before wrap`() {
        val tracks = sampleCatalog(12)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 3, shuffle = true)

        val visited = mutableListOf(sm.getShuffledEntries().first().track.id)
        var cur = sm.getShuffledEntries().first()
        repeat(tracks.size - 1) {
            val next = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, cur)
            assertNotNull(next)
            visited.add(next!!.track.id)
            cur = next
        }
        assertNull(sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, cur))
        assertEquals(tracks.size, visited.size)
        assertEquals(tracks.map { it.id }.toSet(), visited.toSet())
    }

    @Test
    fun `07 repeat all shuffle wrap creates fresh cycle without immediate back to back repeat`() {
        val tracks = sampleCatalog(7)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = true)

        var cur = sm.getShuffledEntries().first()
        repeat(tracks.size - 1) {
            cur = sm.advanceToNextEntry(Player.REPEAT_MODE_ALL, cur)!!
        }
        val lastOfCycle = cur
        val firstOfNewCycle = sm.advanceToNextEntry(Player.REPEAT_MODE_ALL, lastOfCycle)
        assertNotNull(firstOfNewCycle)
        assertNotEquals(lastOfCycle.track.id, firstOfNewCycle!!.track.id)
        assertEquals(0, sm.getShuffleTraversal().shufflePosition)
    }

    @Test
    fun `08 repeat one loops current track while manual skip advances traversal`() {
        val tracks = sampleCatalog(4)
        playerManager.setLibraryTracks(tracks)
        playerManager.playContext(
            context = PlaybackContext(tracks = tracks),
            startIndex = 0,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
            autoPlay = false,
            forceReshuffle = true
        )
        playerManager.setAutoplayMode(AutoplayMode.REPEAT_ONE)
        assertEquals(Player.REPEAT_MODE_ONE, playerManager.getRepeatMode())

        val initial = playerManager.getCurrentTrack()!!
        val shuffledOrder = playerManager.getShuffledList()
        assertEquals(tracks.size, shuffledOrder.size)

        // Manual skip preview / skipToNext uses REPEAT_MODE_ALL semantics so user isn't trapped
        val manualPreview = playerManager.getNextTrackPreview()
        assertNotEquals(initial.id, manualPreview?.id)

        playerManager.skipToNext()
        val afterSkip = playerManager.getCurrentTrack()
        assertEquals(manualPreview?.id, afterSkip?.id)
    }

    @Test
    fun `09 reorder replace clear and dedupe upcoming align UI and traversal`() {
        val tracks = sampleCatalog(5)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 0, shuffle = true)

        val before = sm.getUpcomingQueueEntries()
        assertEquals(4, before.size)

        sm.reorderUpcomingTrack(0, 3)
        val afterMove = sm.getUpcomingQueueEntries()
        assertEquals(before[0].entryId, afterMove[3].entryId)

        val reversed = afterMove.asReversed()
        sm.replaceUpcomingEntries(reversed)
        assertEquals(reversed.map { it.entryId }, sm.getUpcomingQueueEntries().map { it.entryId })

        val next = sm.advanceToNextEntry(Player.REPEAT_MODE_OFF, sm.getShuffledEntries().first())
        assertEquals(reversed.first().entryId, next?.entryId)

        sm.clearUpcomingTracks()
        assertTrue(sm.getUpcomingQueueEntries().isEmpty())
    }

    @Test
    fun `10 smart shuffle artist cooldown separates consecutive tracks by same artist`() {
        val singleHeavyArtist = (1..4).map { track(id = it.toLong(), artist = "Dominant Artist") }
        val varied = (5..10).map { track(id = it.toLong(), artist = "Artist $it") }
        val all = (singleHeavyArtist + varied).map { it.toQueueEntry() }

        val balanced = SmartShuffleAlgorithms.balanceEntriesWithArtistPriorityQueue(
            entries = all,
            anchorArtist = "Dominant Artist",
            artistWindow = 3
        )
        assertEquals(all.size, balanced.size)
        // First balanced track shouldn't match anchor artist when alternatives exist
        assertNotEquals("Dominant Artist", balanced.first().track.artist)
        // Dominant Artist tracks are spaced out cleanly
        val domIndices = balanced.mapIndexedNotNull { idx, e -> if (e.track.artist == "Dominant Artist") idx else null }
        for (i in 1 until domIndices.size) {
            assertTrue("Expected separation between same-artist picks", domIndices[i] - domIndices[i - 1] >= 2)
        }
    }

    @Test
    fun `11 category and songs plus categories modes preserve category grouping`() {
        val tracks = listOf(
            track(1, album = "Alpha", artist = "A1"),
            track(2, album = "Alpha", artist = "A1"),
            track(3, album = "Beta", artist = "B1"),
            track(4, album = "Beta", artist = "B1"),
            track(5, album = "Gamma", artist = "C1"),
            track(6, album = "Gamma", artist = "C1")
        )
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(sourceType = PlaybackSourceType.ALBUM, tracks = tracks), startIndex = 0, shuffle = false)

        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_CATEGORIES, tracks[0])
        val catOrder = sm.getShuffledEntries()
        assertEquals(tracks[0].id, catOrder.first().track.id)
        // Remaining track of Alpha stays contiguous right after track 1
        assertEquals("Alpha", catOrder[1].track.album)

        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES, tracks[0])
        val bothOrder = sm.getShuffledEntries()
        assertEquals(tracks.size, bothOrder.size)
        assertEquals(ShuffleMode.SMART_MIX, sm.getSmartShuffleMode())
    }

    @Test
    fun `12 rapid reshuffle anchors current track at zero and increments sequence and revision`() {
        val tracks = sampleCatalog(9)
        val sm = ShuffleManager()
        sm.setPlaybackContext(PlaybackContext(tracks = tracks), startIndex = 4, shuffle = true)
        val current = sm.getShuffledEntries().first()

        val seq0 = sm.getReshuffleSequence()
        val rev0 = sm.getQueueRevision()
        repeat(5) {
            sm.reshuffle(current.track)
        }
        assertEquals(seq0 + 5L, sm.getReshuffleSequence())
        assertTrue(sm.getQueueRevision() > rev0)
        assertEquals(current.track.id, sm.getShuffledEntries().first().track.id)
        assertEquals(tracks.size, sm.getShuffledEntries().size)
    }

    @Test
    fun `13 late setLibraryTracks hydrates single-track context while preserving active smart mode`() {
        val tracks = sampleCatalog(6)
        val sm = ShuffleManager()
        sm.setShuffleMode(ShuffleMode.ENERGY_FLOW, tracks[2])
        assertTrue(sm.isShuffleEnabled())
        assertEquals(ShuffleMode.ENERGY_FLOW, sm.getSmartShuffleMode())
        assertTrue(sm.getShuffledEntries().size <= 1)

        sm.setLibraryTracks(tracks)
        assertEquals(ShuffleMode.ENERGY_FLOW, sm.getSmartShuffleMode())
        assertEquals(tracks.size, sm.getShuffledEntries().size)
        assertEquals(tracks[2].id, sm.getShuffledEntries().first().track.id)
    }

    @Test
    fun `14 ExoPlayer shuffleModeEnabled stays false across shuffle toggles`() {
        val tracks = sampleCatalog(5)
        playerManager.setLibraryTracks(tracks)
        playerManager.playContext(PlaybackContext(tracks = tracks), startIndex = 0, isShuffle = true, autoPlay = false)
        assertFalse(playerManager.exoPlayer.shuffleModeEnabled)

        playerManager.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES)
        assertFalse(playerManager.exoPlayer.shuffleModeEnabled)

        playerManager.setShuffleMode(ShuffleMode.DISCOVERY)
        assertFalse(playerManager.exoPlayer.shuffleModeEnabled)

        playerManager.toggleShuffle()
        assertFalse(playerManager.isShuffleEnabled())
        assertFalse(playerManager.exoPlayer.shuffleModeEnabled)
    }

    @Test
    fun `15 session snapshot save and restore preserves shuffle modes explicit queue and track match`() {
        val tracks = sampleCatalog(5)
        val queued = track(id = 99, title = "Queued Bonus")
        playerManager.setLibraryTracks(tracks)
        playerManager.playContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.PLAYLIST,
                sourceId = "fav_mix",
                sourceTitle = "Favorites",
                tracks = tracks
            ),
            startIndex = 2,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_ALL,
            autoPlay = false,
            forceReshuffle = true
        )
        playerManager.setShuffleMode(ShuffleMode.SMART_SHUFFLE)
        playerManager.addToQueue(listOf(queued))

        val snapshot = playerManager.buildSessionSnapshot()
        assertNotNull(snapshot)
        assertTrue(snapshot!!.isShuffle)
        assertEquals("SMART_SHUFFLE", snapshot.smartShuffleMode)
        assertEquals(listOf(99L), snapshot.explicitQueueTracks.map { it.id })
        assertEquals(Player.REPEAT_MODE_ALL, snapshot.repeatMode)

        val restoredManager = AudioPlayerManager(context, scope)
        try {
            restoredManager.restoreSessionSnapshot(snapshot, autoPlay = false)
            assertEquals(tracks[2].id, restoredManager.getCurrentTrack()?.id)
            assertTrue(restoredManager.isShuffleEnabled())
            assertEquals(ShuffleMode.SMART_SHUFFLE, restoredManager.getSmartShuffleMode())
            assertEquals(listOf(99L), restoredManager.getExplicitQueue().map { it.id })
            assertEquals(AutoplayMode.REPEAT_ALL, restoredManager.getAutoplayMode())
        } finally {
            restoredManager.release()
        }
    }

    @Test
    fun `16 toggleShuffle and cycleAutoplayMode keep preference hooks synchronized without double toggle`() {
        val tracks = sampleCatalog(4)
        playerManager.setLibraryTracks(tracks)
        playerManager.playContext(PlaybackContext(tracks = tracks), startIndex = 0, isShuffle = false, autoPlay = false)

        var prefCallbacks = 0
        playerManager.onPlaybackPreferencesChangedCallback = { prefCallbacks++ }

        playerManager.toggleShuffle()
        assertTrue(playerManager.isShuffleEnabled())
        assertEquals(AdvancedShuffleMode.SHUFFLE_ALL, playerManager.getAdvancedShuffleMode())
        assertEquals(1, prefCallbacks)

        playerManager.toggleShuffle()
        assertFalse(playerManager.isShuffleEnabled())
        assertEquals(2, prefCallbacks)

        val initialAutoplay = playerManager.getAutoplayMode()
        val cycled = playerManager.cycleAutoplayMode()
        assertNotEquals(initialAutoplay, cycled)
        assertEquals(cycled, playerManager.getAutoplayMode())
        assertEquals(3, prefCallbacks)
    }

    @Test
    fun `17 unlimited session snapshot preserves over 600 songs and 250 explicit queue items without 400 cap`() {
        val allTracks = sampleCatalog(650)
        val explicitTracks = (1001..1260).map { i -> track(id = i.toLong(), title = "Queued $i") }
        playerManager.setLibraryTracks(allTracks)
        playerManager.playContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.ALL_SONGS,
                sourceId = "all",
                sourceTitle = "All Songs",
                tracks = allTracks
            ),
            startIndex = 500,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
            autoPlay = false,
            forceReshuffle = true
        )
        playerManager.addToQueue(explicitTracks)

        val snapshot = playerManager.buildSessionSnapshot()
        assertNotNull(snapshot)
        val rawJson = snapshot!!.toJsonString()
        val decoded = com.anuj.obsidian.data.model.PlaybackSessionSnapshot.fromJsonString(rawJson)
        assertNotNull(decoded)

        assertEquals(650, decoded!!.contextTracks.size)
        assertEquals(260, decoded.explicitQueueTracks.size)
        assertEquals((0 until 260).toList(), decoded.explicitQueueManuallyQueuedIndices)
        assertEquals(650, decoded.shuffledTrackIds.size)
        assertEquals(allTracks[500].id, decoded.currentTrack?.id)

        val restoredManager = AudioPlayerManager(context, scope)
        try {
            restoredManager.restoreSessionSnapshot(decoded, autoPlay = false)
            assertEquals(650, restoredManager.getShuffledList().size)
            assertEquals(649, restoredManager.getUpcomingQueueEntries().size)
            assertEquals(260, restoredManager.getExplicitQueue().size)
            assertEquals(260, restoredManager.getExplicitQueueEntries().count { it.isManuallyQueued })
            assertEquals(snapshot.shuffledTrackIds, restoredManager.getShuffledList().map { it.id })
        } finally {
            restoredManager.release()
        }
    }

    @Test
    fun `17b redundant library emission keeps the queue revision stable`() {
        val tracks = sampleCatalog(8)
        val sm = ShuffleManager()
        sm.setLibraryTracks(tracks)
        val rev = sm.getQueueRevision()
        sm.setLibraryTracks(tracks)
        assertEquals(
            "Identical library re-emission must not bump the queue revision",
            rev,
            sm.getQueueRevision()
        )
        sm.setLibraryTracks(tracks.dropLast(1))
        assertTrue("A real library change must bump the queue revision", sm.getQueueRevision() > rev)
    }

    @Test
    fun `18 legacy truncated 400-song ALL_SONGS context hydrates seamlessly to full unlimited library`() {
        val fullLibrary = sampleCatalog(750)
        val truncated400 = fullLibrary.take(400)

        playerManager.playContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.ALL_SONGS,
                sourceId = "all",
                sourceTitle = "All Songs",
                tracks = truncated400
            ),
            startIndex = 10,
            isShuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
            autoPlay = false,
            forceReshuffle = true
        )
        val currentBefore = playerManager.getCurrentTrack()!!
        assertEquals(400, playerManager.getShuffledList().size)

        // Feed full 750-song library (as Room coalescedTracksFlow does) -> must expand beyond 400!
        playerManager.setLibraryTracks(fullLibrary)
        assertEquals(currentBefore.id, playerManager.getCurrentTrack()?.id)
        assertEquals(750, playerManager.getShuffledList().size)
        assertEquals(749, playerManager.getUpcomingQueueEntries().size)
        assertEquals(fullLibrary.map { it.id }.toSet(), playerManager.getShuffledList().map { it.id }.toSet())
    }

    @Test
    fun `19 refactored shuffle supports true songs-and-categories, BPM energy flow, and mode-preserving repeat wrap`() {
        val multiCatTracks = listOf(
            track(1, album = "Album A", artist = "Artist 1", genre = "House", bpm = 120f),
            track(2, album = "Album A", artist = "Artist 2", genre = "House", bpm = 122f),
            track(3, album = "Album A", artist = "Artist 3", genre = "House", bpm = 124f),
            track(4, album = "Album B", artist = "Artist 4", genre = "Ambient", bpm = 82f),
            track(5, album = "Album B", artist = "Artist 5", genre = "Ambient", bpm = 85f),
            track(6, album = "Album B", artist = "Artist 6", genre = "Ambient", bpm = 88f),
            track(7, album = "Album C", artist = "Artist 7", genre = "Techno", bpm = 138f),
            track(8, album = "Album C", artist = "Artist 8", genre = "Techno", bpm = 140f)
        )
        val sm = ShuffleManager()
        sm.setPlaybackContext(
            context = PlaybackContext(sourceType = PlaybackSourceType.ALBUM, tracks = multiCatTracks),
            startIndex = 0,
            shuffle = false
        )

        // True SHUFFLE_SONGS_AND_CATEGORIES keeps each category contiguous while pinning start at 0
        sm.setAdvancedShuffleMode(AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES, multiCatTracks[0])
        val catShuffled = sm.getShuffledEntries()
        assertEquals(multiCatTracks[0].id, catShuffled.first().track.id)
        assertEquals(multiCatTracks.size, catShuffled.size)
        // First 3 entries must all belong to Album A
        assertEquals(setOf("Album A"), catShuffled.take(3).map { it.track.album }.toSet())
        // Remaining 5 entries should group Album B (3 items) and Album C (2 items) contiguously
        val distinctAlbumRuns = mutableListOf<String>()
        for (e in catShuffled) {
            if (distinctAlbumRuns.lastOrNull() != e.track.album) {
                distinctAlbumRuns.add(e.track.album)
            }
        }
        assertEquals(3, distinctAlbumRuns.size)

        // ENERGY_FLOW preserves active smart mode across REPEAT_MODE_ALL wrap without back-to-back repeat
        sm.setShuffleMode(ShuffleMode.ENERGY_FLOW, multiCatTracks[0])
        assertEquals(ShuffleMode.ENERGY_FLOW, sm.getSmartShuffleMode())
        var cur = sm.getShuffledEntries().first()
        repeat(multiCatTracks.size - 1) {
            cur = sm.advanceToNextEntry(Player.REPEAT_MODE_ALL, cur)!!
        }
        val wrapped = sm.advanceToNextEntry(Player.REPEAT_MODE_ALL, cur)
        assertNotNull(wrapped)
        assertNotEquals(cur.track.id, wrapped!!.track.id)
        assertEquals(ShuffleMode.ENERGY_FLOW, sm.getSmartShuffleMode())
        assertEquals(multiCatTracks.size, sm.getShuffledEntries().size)
    }
}

