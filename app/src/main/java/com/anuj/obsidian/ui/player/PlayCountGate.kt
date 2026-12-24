package com.anuj.obsidian.ui.player

/**
 * Decides when one play instance has been listened to enough to count exactly once.
 *
 * A play counts when BOTH are true for the current instance:
 *  - the position reached 90% of the track duration, and
 *  - at least 50% of the duration was actually listened (position deltas while playing,
 *    so a seek-to-end or a pause earns no credit).
 *
 * A track that ends also counts when at least 15s (or half of the reached position) was
 * listened, which covers tracks whose metadata duration is longer than the real audio while
 * still refusing a seek straight to the end.
 *
 * Each instance counts at most once. A repeat wraps the position back to the start, which
 * starts a new instance and lets every repeat count once. Pause/resume keeps the accumulated
 * listening because the position does not jump.
 */
internal class PlayCountGate(
    private val positionFractionNum: Long = 90L,
    private val heardFractionNum: Long = 50L,
    private val fractionDen: Long = 100L,
    private val completionMinMs: Long = 15_000L,
    private val maxCreditPerSampleMs: Long = 3_000L
) {

    data class CountedPlay(val trackId: Long, val startedAtMs: Long)

    private var currentTrackId: Long = Long.MIN_VALUE
    private var lastPositionMs: Long = 0L
    private var maxPositionMs: Long = 0L
    private var listenedMs: Long = 0L
    private var durationMs: Long = 0L
    private var startedAtMs: Long = 0L
    private var counted: Boolean = false

    @Synchronized
    fun onSample(
        trackId: Long,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isSettlingSeek: Boolean,
        playbackEnded: Boolean,
        nowMs: Long
    ): CountedPlay? {
        val pos = positionMs.coerceAtLeast(0L)
        if (trackId != currentTrackId) {
            reset(trackId, pos, nowMs)
            if (durationMs > 0L) this.durationMs = durationMs
            return null
        }
        if (durationMs > 0L) this.durationMs = durationMs
        val dur = this.durationMs

        if (pos < lastPositionMs) {
            val jumpedBack = lastPositionMs - pos
            val looksLikeRepeatWrap = dur > 0L && lastPositionMs * 4L >= dur * 3L && pos * 8L <= dur
            if (looksLikeRepeatWrap) {
                reset(trackId, pos, nowMs)
                if (durationMs > 0L) this.durationMs = durationMs
                return null
            }
            // A seek back re-credits nothing: remove the region that will be heard again.
            listenedMs = (listenedMs - jumpedBack).coerceAtLeast(0L)
        } else if (isPlaying && !isSettlingSeek) {
            val delta = pos - lastPositionMs
            if (delta <= maxCreditPerSampleMs) {
                listenedMs += delta
            }
            // A forward seek (delta above the cap) earns no credit.
        }

        maxPositionMs = if (pos > maxPositionMs) pos else maxPositionMs
        lastPositionMs = pos

        if (counted) return null
        if (dur > 0L) {
            val reachedPosition = maxPositionMs * fractionDen >= dur * positionFractionNum
            val heardEnough = listenedMs * fractionDen >= dur * heardFractionNum
            if (reachedPosition && heardEnough) {
                counted = true
                return CountedPlay(trackId, startedAtMs)
            }
        }
        if (playbackEnded) {
            val completionFloor = maxOf(completionMinMs, maxPositionMs * heardFractionNum / fractionDen)
            if (listenedMs >= completionFloor) {
                counted = true
                return CountedPlay(trackId, startedAtMs)
            }
        }
        return null
    }

    /** Re-arms the current instance when the caller could not persist the counted play. */
    @Synchronized
    fun onPersistFailed(play: CountedPlay) {
        if (counted && currentTrackId == play.trackId && startedAtMs == play.startedAtMs) {
            counted = false
        }
    }

    private fun reset(trackId: Long, positionMs: Long, nowMs: Long) {
        currentTrackId = trackId
        lastPositionMs = positionMs
        maxPositionMs = positionMs
        listenedMs = 0L
        durationMs = 0L
        startedAtMs = nowMs
        counted = false
    }
}
