package com.anuj.obsidian.ui.components

import com.anuj.obsidian.data.model.QueueEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sign

enum class SwipeQueueAction {
    NONE,
    PLAY_NEXT,
    ADD_TO_QUEUE
}

/**
 * Pure gesture math for Obsidian swipe-to-queue and swipe-to-remove track rows.
 * Uses a smooth asymptotic rubber-band curve past [thresholdPx] so drags feel weighted
 * and responsive at 60–120Hz without ever overshooting off-screen.
 */
object SwipeQueueActionMath {
    fun rubberBandOffset(rawOffsetPx: Float, thresholdPx: Float, maxTravelPx: Float): Float {
        if (rawOffsetPx == 0f || maxTravelPx <= 0f) return 0f
        val magnitude = abs(rawOffsetPx)
        val safeThreshold = thresholdPx.coerceAtLeast(1f)
        val damped = if (magnitude <= safeThreshold) {
            magnitude
        } else {
            val excess = magnitude - safeThreshold
            val headroom = (maxTravelPx - safeThreshold).coerceAtLeast(1f)
            safeThreshold + headroom * (1f - (headroom / (headroom + excess * 0.55f)))
        }
        return damped.coerceAtMost(maxTravelPx) * sign(rawOffsetPx)
    }

    fun resolveSwipeAction(
        offsetPx: Float,
        thresholdPx: Float,
        allowRightPlayNext: Boolean = true,
        allowLeftAddToQueue: Boolean = true
    ): SwipeQueueAction {
        if (thresholdPx <= 0f) return SwipeQueueAction.NONE
        return when {
            allowRightPlayNext && offsetPx >= thresholdPx -> SwipeQueueAction.PLAY_NEXT
            allowLeftAddToQueue && offsetPx <= -thresholdPx -> SwipeQueueAction.ADD_TO_QUEUE
            else -> SwipeQueueAction.NONE
        }
    }

    fun swipeProgress(offsetPx: Float, thresholdPx: Float): Float {
        if (thresholdPx <= 0f) return 0f
        return (abs(offsetPx) / thresholdPx).coerceIn(0f, 1.25f)
    }
}

data class IndexedQueueEntry(
    val originalIndex: Int,
    val entry: QueueEntry
)

/**
 * Zero-lag in-queue search helper preserving original queue indices so tapping any
 * filtered result jumps to the exact track in the live queue.
 */
object QueueFilterHelper {
    private fun matchesAllTokens(track: com.anuj.obsidian.data.model.DownloadedTrack, tokens: List<String>): Boolean {
        for (j in tokens.indices) {
            val token = tokens[j]
            if (!track.title.contains(token, ignoreCase = true) &&
                !track.artist.contains(token, ignoreCase = true) &&
                !track.album.contains(token, ignoreCase = true)
            ) {
                return false
            }
        }
        return true
    }

    fun filterIndexed(entries: List<QueueEntry>, rawQuery: String): List<IndexedQueueEntry> {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            return entries.mapIndexed { idx, entry -> IndexedQueueEntry(idx, entry) }
        }
        val tokens = trimmed.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) {
            return entries.mapIndexed { idx, entry -> IndexedQueueEntry(idx, entry) }
        }
        val result = ArrayList<IndexedQueueEntry>(minOf(entries.size, 64))
        for (i in entries.indices) {
            val entry = entries[i]
            if (matchesAllTokens(entry.track, tokens)) {
                result.add(IndexedQueueEntry(i, entry))
            }
        }
        return result
    }

    fun countMatches(entries: List<QueueEntry>, rawQuery: String): Int {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return entries.size
        val tokens = trimmed.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return entries.size
        var count = 0
        for (i in entries.indices) {
            if (matchesAllTokens(entries[i].track, tokens)) count++
        }
        return count
    }
}

/**
 * Formats an estimated wall-clock stop time for the sleep timer modal (e.g. "Stops ~11:42 PM").
 */
object SleepTimerClockHelper {
    private val fmt12 = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    }
    private val fmt24 = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }

    fun formatEstimatedStopTime(
        minutes: Int,
        nowEpochMs: Long = System.currentTimeMillis(),
        is24Hour: Boolean = false
    ): String {
        if (minutes <= 0) return ""
        val targetMs = nowEpochMs + (minutes.toLong() * 60_000L)
        val formatter = if (is24Hour) fmt24.get() else fmt12.get()
        val formatted = formatter?.format(Date(targetMs)).orEmpty()
        return if (formatted.isNotBlank()) "Stops ~$formatted" else ""
    }
}
