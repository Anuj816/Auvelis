package com.anuj.obsidian

import com.anuj.obsidian.data.repository.analyticsPlaysFor
import com.anuj.obsidian.ui.player.PlayCountGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure JVM tests for exactly-once play accounting.
 */
class PlayCountGateTest {

    private val gate = PlayCountGate()

    private fun sample(
        trackId: Long,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean = true,
        isSettlingSeek: Boolean = false,
        playbackEnded: Boolean = false,
        nowMs: Long = positionMs
    ): PlayCountGate.CountedPlay? = gate.onSample(
        trackId = trackId,
        positionMs = positionMs,
        durationMs = durationMs,
        isPlaying = isPlaying,
        isSettlingSeek = isSettlingSeek,
        playbackEnded = playbackEnded,
        nowMs = nowMs
    )

    /** Plays [fromMs]..[toMs] in 250ms steps and returns how many times a play was counted. */
    private fun playRange(
        trackId: Long,
        fromMs: Long,
        toMs: Long,
        durationMs: Long,
        stepMs: Long = 250L
    ): Int {
        var counted = 0
        var pos = fromMs
        while (pos <= toMs) {
            if (sample(trackId, pos, durationMs) != null) counted++
            pos += stepMs
        }
        return counted
    }

    @Test
    fun countsExactlyOnceAtNinetyPercent() {
        val counted = playRange(1L, 0L, 100_000L, 100_000L)
        assertEquals(1, counted)
    }

    @Test
    fun quickSkipDoesNotCount() {
        assertEquals(0, playRange(1L, 0L, 5_000L, 100_000L))
    }

    @Test
    fun pauseResumeKeepsProgressAndDoesNotDoubleCount() {
        assertEquals(0, playRange(1L, 0L, 60_000L, 100_000L))
        // Paused: position does not move and nothing is credited.
        repeat(5) { assertNull(sample(1L, 60_000L, 100_000L, isPlaying = false)) }
        assertEquals(1, playRange(1L, 60_250L, 100_000L, 100_000L))
        // Continuing past the end of the instance never re-counts it.
        assertEquals(0, playRange(1L, 100_000L, 100_000L, 100_000L))
    }

    @Test
    fun everyRepeatLoopCountsOnce() {
        assertEquals(1, playRange(1L, 0L, 100_000L, 100_000L))
        // Wrap back to the start: a new instance, the old one is not re-counted.
        assertNull(sample(1L, 0L, 100_000L, nowMs = 101_000L))
        assertEquals(1, playRange(1L, 250L, 100_000L, 100_000L))
    }

    @Test
    fun seekToEndDoesNotCount() {
        assertNull(sample(1L, 0L, 100_000L))
        assertNull(sample(1L, 99_000L, 100_000L))
        assertNull(sample(1L, 100_000L, 100_000L, isPlaying = false, playbackEnded = true))
    }

    @Test
    fun seekBackRemovesTheRegionThatWillBeHeardAgain() {
        assertEquals(0, playRange(1L, 0L, 80_000L, 100_000L))
        // Jump back to 20s: 60s of the already-credited region is un-heard.
        assertNull(sample(1L, 20_000L, 100_000L))
        assertEquals(0, playRange(1L, 20_250L, 60_000L, 100_000L))
        assertEquals(1, playRange(1L, 60_250L, 90_000L, 100_000L))
    }

    @Test
    fun restoredMidTrackSessionDoesNotInstantlyCount() {
        // App restored at 91%: position is high but almost nothing was heard this session.
        assertNull(sample(1L, 91_000L, 100_000L))
        assertEquals(0, playRange(1L, 91_250L, 100_000L, 100_000L))
    }

    @Test
    fun completionCountsWhenMetadataDurationIsTooLong() {
        // Real file ends at 150s but metadata claims 300s: completion at half of metadata.
        assertEquals(0, playRange(1L, 0L, 150_000L, 300_000L))
        val counted = sample(1L, 150_000L, 300_000L, isPlaying = false, playbackEnded = true)
        assertNotNull(counted)
    }

    @Test
    fun unknownDurationCountsOnlyOnCompletionAfterEnoughListening() {
        assertEquals(0, playRange(1L, 0L, 20_000L, 0L))
        val counted = sample(1L, 20_000L, 0L, isPlaying = false, playbackEnded = true)
        assertNotNull(counted)
    }

    @Test
    fun differentTrackStartsAFreshInstance() {
        assertEquals(0, playRange(1L, 0L, 50_000L, 100_000L))
        assertEquals(0, playRange(2L, 50_000L, 60_000L, 100_000L))
        assertEquals(1, playRange(2L, 60_250L, 100_000L, 100_000L))
    }

    @Test
    fun persistFailureReArmsTheSameInstance() {
        var last: PlayCountGate.CountedPlay? = null
        for (pos in 0L..90_000L step 250L) {
            sample(1L, pos, 100_000L)?.let { last = it }
        }
        assertNotNull(last)
        gate.onPersistFailed(last!!)
        // The same instance can be recorded again on the next sample.
        val retried = sample(1L, 90_250L, 100_000L)
        assertNotNull(retried)
        assertEquals(last!!.startedAtMs, retried!!.startedAtMs)
    }
    @Test
    fun analyticsPlaysCountCompletionsAndNonSkippedStarts() {
        assertEquals(1, analyticsPlaysFor(playCount = 1, completedCount = 0, skipCount = 0))
        assertEquals(2, analyticsPlaysFor(playCount = 5, completedCount = 1, skipCount = 3))
        assertEquals(0, analyticsPlaysFor(playCount = 3, completedCount = 0, skipCount = 3))
        assertEquals(2, analyticsPlaysFor(playCount = 0, completedCount = 2, skipCount = 0))
        assertEquals(3, analyticsPlaysFor(playCount = 4, completedCount = 2, skipCount = 1))
    }

}
