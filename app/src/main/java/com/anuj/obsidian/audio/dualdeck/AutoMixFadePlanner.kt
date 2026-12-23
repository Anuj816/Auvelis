package com.anuj.obsidian.audio.dualdeck

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure, Android-free decision logic for one tick of a Dual-Deck AutoMix overlap.
 *
 * The crossfade is only allowed to advance as far as the incoming deck has actually
 * rendered audio, so a stalled/rebuffering incoming deck can never let the outgoing
 * deck fade into silence ahead of it.
 */
enum class AutoMixTickPhase {
    /** Incoming deck is not rendering yet: keep the outgoing deck at full gain. */
    WAITING,
    /** Both decks are audible; gains follow the equal-power curve. */
    FADING,
    /** Incoming deck owns the output: the outgoing deck may now be stopped. */
    PROMOTE,
    /** The overlap cannot finish without silence: hand back to the gapless advance. */
    FALLBACK
}

data class AutoMixTickPlan(
    val phase: AutoMixTickPhase,
    val progress: Float,
    val outgoingGain: Float,
    val incomingGain: Float
)

object AutoMixFadePlanner {
    /** Progress at which the outgoing gain is low enough to hand the output over. */
    const val PROMOTE_PROGRESS = 0.985f

    /** Below this overlap there is no room for a real crossfade; use the gapless path. */
    const val MIN_OVERLAP_MS = 1500L

    /** Track tail where the overlap must be finished one way or the other. */
    const val END_GUARD_MS = 200L

    /**
     * Clamps a requested overlap window to the remaining track tail.
     * @return the usable window in ms, or 0 when the remaining tail is too short to mix.
     */
    fun resolveOverlapWindowMs(configuredWindowMs: Long, remainingMs: Long): Long {
        if (configuredWindowMs <= 0L || remainingMs <= 0L) return 0L
        val window = minOf(configuredWindowMs, remainingMs)
        return if (window < MIN_OVERLAP_MS) 0L else window
    }

    /**
     * Constant-power cos/sin crossfade curve so acoustic energy stays balanced during overlap.
     * @return Pair(outgoingGain, incomingGain)
     */
    fun equalPowerGains(
        progress: Float,
        outgoingBaseGain: Float = 1f,
        incomingBaseGain: Float = 1f
    ): Pair<Float, Float> {
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val angle = p * (PI.toFloat() / 2f)
        val outGain = (cos(angle) * outgoingBaseGain.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        val inGain = (sin(angle) * incomingBaseGain.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        return outGain to inGain
    }

    /**
     * Plans the next overlap tick.
     *
     * @param outgoingElapsedMs media time elapsed on the outgoing deck since the mix began.
     * @param incomingRenderedMs media time the incoming deck has actually rendered since the mix began.
     * @param windowMs the overlap window chosen by [resolveOverlapWindowMs] (or beat-aligned window).
     * @param remainingMs media time left on the outgoing track.
     * @param incomingPlaying whether the incoming deck is currently rendering.
     */
    fun planTick(
        outgoingElapsedMs: Long,
        incomingRenderedMs: Long,
        windowMs: Long,
        remainingMs: Long,
        incomingPlaying: Boolean,
        outgoingBaseGain: Float = 1f,
        incomingBaseGain: Float = 1f
    ): AutoMixTickPlan {
        val window = windowMs.coerceAtLeast(1L)
        val timeProgress = (outgoingElapsedMs.coerceAtLeast(0L).toFloat() / window).coerceIn(0f, 1f)
        val renderedProgress = (incomingRenderedMs.coerceAtLeast(0L).toFloat() / window).coerceIn(0f, 1f)
        // min() is monotonic: the fade never runs ahead of the incoming deck and never
        // rewinds when that deck stalls.
        val progress = minOf(timeProgress, renderedProgress)
        val (outGain, inGain) = equalPowerGains(progress, outgoingBaseGain, incomingBaseGain)

        val phase = when {
            incomingPlaying && progress >= PROMOTE_PROGRESS -> AutoMixTickPhase.PROMOTE
            remainingMs <= END_GUARD_MS && incomingPlaying -> AutoMixTickPhase.PROMOTE
            remainingMs <= END_GUARD_MS -> AutoMixTickPhase.FALLBACK
            !incomingPlaying && progress <= 0f -> AutoMixTickPhase.WAITING
            else -> AutoMixTickPhase.FADING
        }

        return AutoMixTickPlan(
            phase = phase,
            progress = progress,
            outgoingGain = if (phase == AutoMixTickPhase.PROMOTE) 0f else outGain,
            incomingGain = if (phase == AutoMixTickPhase.PROMOTE) {
                incomingBaseGain.coerceIn(0f, 1f)
            } else {
                inGain
            }
        )
    }
}
