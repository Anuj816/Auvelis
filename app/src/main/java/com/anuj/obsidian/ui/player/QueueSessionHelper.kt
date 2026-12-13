package com.anuj.obsidian.ui.player

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Immutable
data class QueueUndoSnapshot(
    val id: Long,
    val actionLabel: String,
    val explicitQueue: List<QueueEntry>,
    val upcomingQueue: List<QueueEntry>
)

object QueueSessionHelper {
    private val FORMAT_12H = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    }
    private val FORMAT_24H = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }

    /**
     * Computes remaining wall-clock milliseconds for the active track + queue + upcoming items,
     * scaled by playback speed cleanly without overflow.
     */
    fun computeRemainingPlaybackMs(
        currentTrack: DownloadedTrack?,
        currentPositionMs: Long,
        queueEntries: List<QueueEntry>,
        upcomingEntries: List<QueueEntry>,
        playbackSpeed: Float = 1.0f
    ): Long {
        val currentRemainingMs = if (currentTrack != null) {
            val totalMs = currentTrack.durationSeconds.coerceAtLeast(0).toLong() * 1000L
            (totalMs - currentPositionMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        } else {
            0L
        }

        var queuedDurationSec = 0L
        for (i in queueEntries.indices) {
            queuedDurationSec += queueEntries[i].track.durationSeconds.coerceAtLeast(0)
        }
        var upcomingDurationSec = 0L
        for (i in upcomingEntries.indices) {
            upcomingDurationSec += upcomingEntries[i].track.durationSeconds.coerceAtLeast(0)
        }

        val totalMediaMs = currentRemainingMs + (queuedDurationSec + upcomingDurationSec) * 1000L
        if (totalMediaMs <= 0L) return 0L

        val safeSpeed = playbackSpeed.coerceIn(0.25f, 3.0f)
        return (totalMediaMs.toDouble() / safeSpeed.toDouble()).toLong().coerceAtLeast(0L)
    }

    /**
     * Formats projected queue completion clock string ("Ends 6:42 PM" or "Ends 18:42").
     * Returns empty string when remaining duration is zero or invalid.
     */
    fun formatFinishClockTime(
        remainingMs: Long,
        nowEpochMs: Long = System.currentTimeMillis(),
        is24Hour: Boolean = false
    ): String {
        if (remainingMs <= 0L) return ""
        val targetDate = Date(nowEpochMs + remainingMs)
        val formatter = if (is24Hour) {
            FORMAT_24H.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())
        } else {
            FORMAT_12H.get() ?: SimpleDateFormat("h:mm a", Locale.getDefault())
        }
        return "Ends ${formatter.format(targetDate)}"
    }
}
