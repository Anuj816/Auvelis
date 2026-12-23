package com.anuj.obsidian.audio.dualdeck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the Dual-Deck AutoMix overlap planner (no Android/Robolectric needed).
 */
class AutoMixFadePlannerTest {

    @Test
    fun `equal power gains preserve energy and meet symmetrically at the midpoint`() {
        val steps = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (p in steps) {
            val (out, inc) = AutoMixFadePlanner.equalPowerGains(p)
            assertEquals("energy invariant broken at p=$p", 1.0f, out * out + inc * inc, 0.001f)
        }
        val (midOut, midIn) = AutoMixFadePlanner.equalPowerGains(0.5f)
        assertEquals(0.7071f, midOut, 0.001f)
        assertEquals(0.7071f, midIn, 0.001f)

        val (startOut, startIn) = AutoMixFadePlanner.equalPowerGains(0f)
        assertEquals(1f, startOut, 0.001f)
        assertEquals(0f, startIn, 0.001f)

        // Non-finite progress must never produce a NaN gain.
        val (nanOut, nanIn) = AutoMixFadePlanner.equalPowerGains(Float.NaN)
        assertEquals(1f, nanOut, 0.001f)
        assertEquals(0f, nanIn, 0.001f)
    }

    @Test
    fun `fade never runs ahead of what the incoming deck has rendered`() {
        // Outgoing is 4s into a 6s window, but the incoming deck only rendered 1.5s:
        // progress is pinned to the incoming deck so the outgoing cannot fade to silence.
        val stalled = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 4_000L,
            incomingRenderedMs = 1_500L,
            windowMs = 6_000L,
            remainingMs = 2_000L,
            incomingPlaying = true
        )
        assertEquals(0.25f, stalled.progress, 0.001f)
        assertEquals(0.9239f, stalled.outgoingGain, 0.001f)
        assertEquals(0.3827f, stalled.incomingGain, 0.001f)
        assertEquals(AutoMixTickPhase.FADING, stalled.phase)

        // Once the incoming catches up, progress resumes from the rendered position.
        val resumed = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 4_000L,
            incomingRenderedMs = 3_000L,
            windowMs = 6_000L,
            remainingMs = 2_000L,
            incomingPlaying = true
        )
        assertEquals(0.5f, resumed.progress, 0.001f)
        assertTrue("fade must not rewind", resumed.progress >= stalled.progress)
    }

    @Test
    fun `waits while incoming is silent and falls back at the track tail`() {
        val waiting = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 3_000L,
            incomingRenderedMs = 0L,
            windowMs = 6_000L,
            remainingMs = 3_000L,
            incomingPlaying = false
        )
        assertEquals(AutoMixTickPhase.WAITING, waiting.phase)
        assertEquals(1f, waiting.outgoingGain, 0.001f)
        assertEquals(0f, waiting.incomingGain, 0.001f)

        val fallback = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 5_900L,
            incomingRenderedMs = 0L,
            windowMs = 6_000L,
            remainingMs = 100L,
            incomingPlaying = false
        )
        assertEquals(AutoMixTickPhase.FALLBACK, fallback.phase)
        assertEquals(
            "fallback must leave the outgoing deck audible instead of cutting to silence",
            1f,
            fallback.outgoingGain,
            0.001f
        )
    }

    @Test
    fun `promotes only when the incoming deck renders and the curve is complete`() {
        val almostDone = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 5_950L,
            incomingRenderedMs = 5_950L,
            windowMs = 6_000L,
            remainingMs = 50L,
            incomingPlaying = true
        )
        assertEquals(AutoMixTickPhase.PROMOTE, almostDone.phase)
        assertEquals(0f, almostDone.outgoingGain, 0.001f)
        assertEquals(1f, almostDone.incomingGain, 0.001f)

        // At the very end the handoff wins even if the fade is behind, as long as the
        // incoming deck is actually playing.
        val endGuard = AutoMixFadePlanner.planTick(
            outgoingElapsedMs = 2_000L,
            incomingRenderedMs = 2_000L,
            windowMs = 6_000L,
            remainingMs = 120L,
            incomingPlaying = true
        )
        assertEquals(AutoMixTickPhase.PROMOTE, endGuard.phase)
    }

    @Test
    fun `overlap window clamps to the remaining tail and refuses too-short tails`() {
        assertEquals(6_000L, AutoMixFadePlanner.resolveOverlapWindowMs(6_000L, 20_000L))
        assertEquals(3_000L, AutoMixFadePlanner.resolveOverlapWindowMs(6_000L, 3_000L))
        assertEquals(
            "a tail shorter than the minimum overlap must use the gapless path",
            0L,
            AutoMixFadePlanner.resolveOverlapWindowMs(6_000L, AutoMixFadePlanner.MIN_OVERLAP_MS - 1L)
        )
        assertEquals(0L, AutoMixFadePlanner.resolveOverlapWindowMs(6_000L, 0L))
        assertEquals(0L, AutoMixFadePlanner.resolveOverlapWindowMs(0L, 10_000L))
    }
}
