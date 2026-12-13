package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toTrackIdentity
import com.anuj.obsidian.data.model.toTrackLocation
import com.anuj.obsidian.ui.components.QueueFilterHelper
import com.anuj.obsidian.ui.components.SleepTimerClockHelper
import com.anuj.obsidian.ui.components.SwipeQueueAction
import com.anuj.obsidian.ui.components.SwipeQueueActionMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianGestureAndQueueHelpersTest {

    private fun sampleEntry(
        entryId: String,
        id: Long,
        title: String,
        artist: String,
        album: String
    ): QueueEntry {
        val track = DownloadedTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            durationSeconds = 210,
            localFilePath = "/storage/emulated/0/Music/track_$id.flac",
            format = "FLAC",
            bitrateKbps = 960
        )
        return QueueEntry(
            entryId = entryId,
            trackIdentity = track.toTrackIdentity(),
            location = track.toTrackLocation(),
            track = track
        )
    }

    @Test
    fun rubberBandOffset_isLinearInsideThresholdAndDampedBeyond() {
        val threshold = 80f
        val maxTravel = 130f

        assertEquals(45f, SwipeQueueActionMath.rubberBandOffset(45f, threshold, maxTravel), 0.01f)
        assertEquals(-80f, SwipeQueueActionMath.rubberBandOffset(-80f, threshold, maxTravel), 0.01f)

        val overRight = SwipeQueueActionMath.rubberBandOffset(300f, threshold, maxTravel)
        assertTrue("Expected rubber-band overdrag > threshold", overRight > threshold)
        assertTrue("Expected rubber-band overdrag <= maxTravel", overRight <= maxTravel)

        val overLeft = SwipeQueueActionMath.rubberBandOffset(-300f, threshold, maxTravel)
        assertTrue("Expected negative rubber-band overdrag < -threshold", overLeft < -threshold)
        assertTrue("Expected negative rubber-band overdrag >= -maxTravel", overLeft >= -maxTravel)
    }

    @Test
    fun resolveSwipeAction_triggersPlayNextRightAndAddToQueueLeft() {
        val threshold = 74f

        assertEquals(
            SwipeQueueAction.NONE,
            SwipeQueueActionMath.resolveSwipeAction(50f, threshold)
        )
        assertEquals(
            SwipeQueueAction.PLAY_NEXT,
            SwipeQueueActionMath.resolveSwipeAction(80f, threshold)
        )
        assertEquals(
            SwipeQueueAction.ADD_TO_QUEUE,
            SwipeQueueActionMath.resolveSwipeAction(-80f, threshold)
        )
        assertEquals(
            SwipeQueueAction.NONE,
            SwipeQueueActionMath.resolveSwipeAction(100f, threshold, allowRightPlayNext = false)
        )
    }

    @Test
    fun queueFilterHelper_preservesOriginalIndicesAndSupportsMultiTokenSearch() {
        val entries = listOf(
            sampleEntry("e0", 1L, "Midnight City", "M83", "Hurry Up"),
            sampleEntry("e1", 2L, "Blinding Lights", "The Weeknd", "After Hours"),
            sampleEntry("e2", 3L, "Starboy", "The Weeknd", "Starboy"),
            sampleEntry("e3", 4L, "Snowman", "Sia", "Everyday Is Christmas")
        )

        val weekndAfter = QueueFilterHelper.filterIndexed(entries, "weeknd after")
        assertEquals(1, weekndAfter.size)
        assertEquals(1, weekndAfter[0].originalIndex)
        assertEquals("Blinding Lights", weekndAfter[0].entry.track.title)

        val siaMatches = QueueFilterHelper.filterIndexed(entries, "SIA")
        assertEquals(1, siaMatches.size)
        assertEquals(3, siaMatches[0].originalIndex)

        val blankMatches = QueueFilterHelper.filterIndexed(entries, "   ")
        assertEquals(4, blankMatches.size)
        assertEquals(listOf(0, 1, 2, 3), blankMatches.map { it.originalIndex })
    }

    @Test
    fun sleepTimerClockHelper_formatsValidFutureTimeAndHandlesZero() {
        assertEquals("", SleepTimerClockHelper.formatEstimatedStopTime(0, 1_700_000_000_000L, is24Hour = true))
        assertEquals("", SleepTimerClockHelper.formatEstimatedStopTime(-1, 1_700_000_000_000L, is24Hour = true))
        val formatted = SleepTimerClockHelper.formatEstimatedStopTime(30, 1_700_000_000_000L, is24Hour = true)
        assertTrue("Expected formatted stop time prefix", formatted.startsWith("Stops ~"))
        assertTrue("Expected HH:mm colon format", formatted.contains(":"))
    }
}
