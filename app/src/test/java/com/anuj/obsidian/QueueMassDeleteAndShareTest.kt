package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.util.TrackShareHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class QueueMassDeleteAndShareTest {

    private fun makeTrack(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
        localPath: String = "/storage/emulated/0/Music/track_$id.mp3"
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        durationSeconds = 210,
        localFilePath = localPath
    )

    @Test
    fun shuffleManager_batchDeletesExplicitUpcomingShuffleAndDynamicAutoplayEntries() {
        val manager = ShuffleManager()
        val tracks = (1L..6L).map { makeTrack(it) }
        val contextEntries = tracks.map { it.toQueueEntry() }
        manager.setPlaybackContext(
            context = PlaybackContext(
                sourceType = PlaybackSourceType.ALL_SONGS,
                entries = contextEntries,
                contextPosition = 0
            ),
            startIndex = 0,
            shuffle = true,
            shuffleMode = AdvancedShuffleMode.SHUFFLE_ALL
        )

        val q1 = makeTrack(101L, "Queued 1")
        val q2 = makeTrack(102L, "Queued 2")
        val addedQueueEntries = manager.addToExplicitQueue(listOf(q1, q2))

        val upcomingBefore = manager.getUpcomingQueueEntries()
        assertTrue(upcomingBefore.size >= 2)
        val firstUpcoming = upcomingBefore[0]
        val secondUpcoming = upcomingBefore[1]

        // Include the currently playing entry ID too — ShuffleManager must NEVER delete the active track
        val activeEntryId = manager.getShuffledEntries().first().entryId
        val dynamicAutoplayTrack = makeTrack(201L, "Dynamic Autoplay")
        val dynamicEntry = dynamicAutoplayTrack.toQueueEntry().copy(entryId = "dyn_autoplay_201")

        val idsToRemove = setOf(
            addedQueueEntries[0].entryId,
            firstUpcoming.entryId,
            secondUpcoming.entryId,
            activeEntryId,
            dynamicEntry.entryId
        )
        val removedCount = manager.removeQueueEntriesByIds(
            entryIds = idsToRemove,
            fallbackTrackByEntryId = mapOf(dynamicEntry.entryId to dynamicAutoplayTrack)
        )

        // 4 upcoming/queued items + dynamic autoplay removed; activeEntryId untouched!
        assertEquals(4, removedCount)
        assertEquals(listOf(addedQueueEntries[1].entryId), manager.getExplicitQueueEntries().map { it.entryId })
        val remainingUpcomingIds = manager.getUpcomingQueueEntries().map { it.entryId }.toSet()
        assertFalse(firstUpcoming.entryId in remainingUpcomingIds)
        assertFalse(secondUpcoming.entryId in remainingUpcomingIds)
        assertTrue(activeEntryId in manager.getShuffledEntries().map { it.entryId })

        assertTrue(manager.isTrackExcludedFromAutoplay(dynamicAutoplayTrack))
        manager.clearExcludedAutoplayTracks()
        assertFalse(manager.isTrackExcludedFromAutoplay(dynamicAutoplayTrack))
    }

    @Test
    fun trackShareHelper_buildsFileProviderAndMultipleAudioAndTextIntents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = File(context.cacheDir, "share_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val flacFile = File(cacheDir, "lossless.flac").apply { writeBytes(ByteArray(512) { 7 }) }
            val mp3File = File(cacheDir, "standard.mp3").apply { writeBytes(ByteArray(512) { 3 }) }

            val flacTrack = makeTrack(1L, "Lossless", "Artist A", flacFile.absolutePath)
            val mp3Track = makeTrack(2L, "Standard", "Artist B", mp3File.absolutePath)

            // 1. Single local audio file -> ACTION_SEND with FileProvider content URI & audio/flac
            val singleIntent = TrackShareHelper.buildShareIntent(context, listOf(flacTrack))
            assertNotNull(singleIntent)
            assertEquals(Intent.ACTION_SEND, singleIntent!!.action)
            assertEquals("audio/flac", singleIntent.type)
            val singleStreamUri = singleIntent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            assertNotNull(singleStreamUri)
            assertEquals("content", singleStreamUri!!.scheme)
            assertTrue((singleIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

            // 2. Multiple local audio files -> ACTION_SEND_MULTIPLE with 2 URIs & audio/*
            val multiIntent = TrackShareHelper.buildShareIntent(context, listOf(flacTrack, mp3Track))
            assertNotNull(multiIntent)
            assertEquals(Intent.ACTION_SEND_MULTIPLE, multiIntent!!.action)
            assertEquals("audio/*", multiIntent.type)
            val multiUris = multiIntent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            assertEquals(2, multiUris?.size)
            assertEquals(2, multiIntent.clipData?.itemCount)

            // 3. SAF content:// URI passthrough
            val safTrack = makeTrack(3L, "SAF", "Artist C", "content://media/external/audio/media/99")
            val safIntent = TrackShareHelper.buildShareIntent(context, listOf(safTrack))
            assertEquals(Intent.ACTION_SEND, safIntent?.action)
            assertEquals(
                Uri.parse("content://media/external/audio/media/99"),
                safIntent?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            )

            // 4. Online-only / stream URL track -> text/plain fallback with clean metadata only (no raw URL leak)
            val onlineTrack = makeTrack(4L, "Skyline", "Synth", localPath = "https://youtu.be/abc123XYZ?token=secret123")
            val onlineIntent = TrackShareHelper.buildShareIntent(context, listOf(onlineTrack))
            assertEquals(Intent.ACTION_SEND, onlineIntent?.action)
            assertEquals("text/plain", onlineIntent?.type)
            val textBody = onlineIntent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            assertTrue(textBody.contains("Skyline"))
            assertTrue(textBody.contains("Synth"))
            assertFalse(textBody.contains("https://"))
            assertFalse(textBody.contains("secret123"))
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
