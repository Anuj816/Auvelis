package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.player.PrefetchStatus
import com.anuj.obsidian.ui.player.PrefetchTrackState
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val PrefetchChipShape = ObsidianShapes.Dp6
private val PrefetchBlueBg = Color(0xFF00B0FF).copy(alpha = 0.16f)
private val PrefetchBlueText = Color(0xFF40C4FF)

internal fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "0:00"
    val mins = seconds / 60
    val secs = seconds % 60
    return if (secs < 10) "$mins:0$secs" else "$mins:$secs"
}

internal fun formatQueueDuration(totalSeconds: Int): String {
    if (totalSeconds <= 0) return "0 min"
    val hours = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    return if (hours > 0) {
        "${hours}h ${mins}m"
    } else {
        "${mins}m"
    }
}

@Composable
internal fun PrefetchBadgeChip(prefetchState: PrefetchTrackState) {
    val appColors = ObsidianTheme.colors
    val (label, bgColor, textColor) = when (prefetchState.status) {
        PrefetchStatus.READY_CACHED, PrefetchStatus.READY_LOCAL -> Triple(
            "CACHED #${prefetchState.queueOrder}",
            appColors.primary.copy(alpha = 0.16f),
            appColors.primary
        )
        PrefetchStatus.PREFETCHING -> {
            val pct = (prefetchState.progress * 100).toInt().coerceIn(1, 99)
            Triple(
                "PREFETCH $pct%",
                PrefetchBlueBg,
                PrefetchBlueText
            )
        }
        PrefetchStatus.QUEUED -> Triple(
            "QUEUED #${prefetchState.queueOrder}",
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            appColors.textSecondary
        )
        PrefetchStatus.FAILED -> return
    }

    Surface(
        color = bgColor,
        shape = PrefetchChipShape
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
internal fun QueueHeaderMetaSubtitle(
    viewModel: ObsidianViewModel,
    currentTrack: DownloadedTrack?,
    queueTracks: List<com.anuj.obsidian.data.model.QueueEntry>,
    upcomingTracks: List<com.anuj.obsidian.data.model.QueueEntry>,
    totalQueueDuration: Int,
    playbackSpeed: Float,
    isPlaying: Boolean,
    is24HourClock: Boolean,
    accentColor: Color
) {
    // Slice to the two counts actually rendered: the raw map emits per prefetch
    // progress tick and recomposed this leaf even when nothing visible changed.
    val prefetchCounts by viewModel.prefetchStatusFlow
        .map { states ->
            var ready = 0
            for (st in states.values) {
                if (st.status == PrefetchStatus.READY_CACHED || st.status == PrefetchStatus.READY_LOCAL) ready++
            }
            states.size to ready
        }
        .distinctUntilChanged()
        .collectAsStateWithLifecycle(initialValue = 0 to 0)
    var finishClockTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(currentTrack?.id, queueTracks.size, upcomingTracks.size, playbackSpeed, isPlaying) {
        finishClockTickMs = System.currentTimeMillis()
        while (isPlaying && currentTrack != null) {
            kotlinx.coroutines.delay(15_000L)
            finishClockTickMs = System.currentTimeMillis()
        }
    }

    val estimatedFinishLabel = remember(
        currentTrack?.id,
        queueTracks.size,
        upcomingTracks.size,
        totalQueueDuration,
        playbackSpeed,
        finishClockTickMs,
        is24HourClock
    ) {
        val posMs = (viewModel.currentPositionSeconds.value * 1000f).toLong().coerceAtLeast(0L)
        val remainingMs = com.anuj.obsidian.ui.player.QueueSessionHelper.computeRemainingPlaybackMs(
            currentTrack = currentTrack,
            currentPositionMs = posMs,
            queueEntries = queueTracks,
            upcomingEntries = upcomingTracks,
            playbackSpeed = playbackSpeed
        )
        com.anuj.obsidian.ui.player.QueueSessionHelper.formatFinishClockTime(
            remainingMs = remainingMs,
            nowEpochMs = finishClockTickMs,
            is24Hour = is24HourClock
        )
    }

    val totalCount = queueTracks.size + upcomingTracks.size + (if (currentTrack != null) 1 else 0)
    val readyNextCount = prefetchCounts.second
    val targetNextCount = prefetchCounts.first
    val endsSuffix = if (estimatedFinishLabel.isNotBlank()) " • ${estimatedFinishLabel.uppercase()}" else ""

    Text(
        text = if (totalCount > 0) {
            val prefetchSuffix = if (targetNextCount > 0) " • CACHE $readyNextCount/$targetNextCount" else ""
            "$totalCount TRACKS • ${formatQueueDuration(totalQueueDuration).uppercase()}$endsSuffix$prefetchSuffix"
        } else {
            "QUEUE EMPTY"
        },
        color = accentColor,
        fontFamily = ObsidianTheme.monoFont,
        fontSize = DesignTokens.Type.micro,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
