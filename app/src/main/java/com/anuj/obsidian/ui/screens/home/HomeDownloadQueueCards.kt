package com.anuj.obsidian.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.util.formatFixed

@Composable
internal fun HomeDownloadQueueSection(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    // Slice to (taskId,status) pairs: per-task progress ticks (250ms) no longer
    // recompose the whole section; each card leaf collects its own task, and the
    // sync summary collects its own computed slice. The root only re-renders when
    // membership or a status changes.
    val taskStateFlow = remember(viewModel) {
        viewModel.downloadTasks.map { tasks -> tasks.map { it.taskId to it.status } }.distinctUntilChanged()
    }
    val taskStates by taskStateFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeCountFlow = remember(viewModel) {
        viewModel.activeTasks.map { it.size }.distinctUntilChanged()
    }
    val activeCount by activeCountFlow.collectAsStateWithLifecycle(initialValue = 0)

    if (taskStates.isEmpty()) return

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Text(
                    text = "DOWNLOAD QUEUE ($activeCount active)",
                    color = appColors.textMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (activeCount > 1) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = appColors.secondary.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = "PARALLEL",
                            color = appColors.secondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (taskStates.any { it.second == DownloadStatus.FAILED }) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(ObsidianShapes.Dp8)
                            .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp8)
                            .clickable { viewModel.retryAllFailedDownloads() }
                            .padding(horizontal = 6.dp)
                            .testTag("retry_all_failed_btn")
                    ) {
                        Text(
                            text = "Retry Failed",
                            color = appColors.secondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (taskStates.any { it.second == DownloadStatus.COMPLETED || it.second == DownloadStatus.COMPLETED_WITHOUT_TAGS }) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(ObsidianShapes.Dp8)
                            .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp8)
                            .clickable { viewModel.clearCompletedDownloads() }
                            .padding(horizontal = 6.dp)
                            .testTag("clear_completed_btn")
                    ) {
                        Text(
                            text = "Clear Done",
                            color = appColors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        BatchNodeSyncSummaryLeaf(viewModel = viewModel, appColors = appColors)

        val batchRefreshKey = remember(
            taskStates.size,
            taskStates.firstOrNull()?.first,
            taskStates.lastOrNull()?.first
        ) {
            "dl_batch_${taskStates.size}_${taskStates.firstOrNull()?.first ?: 0L}_${taskStates.lastOrNull()?.first ?: 0L}"
        }

        if (taskStates.size >= 2) {
            val taskPairs = remember(taskStates) { taskStates.chunked(2) }
            taskPairs.forEachIndexed { pairIndex, pair ->
                key(pair.joinToString("_") { it.first.toString() }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            DownloadTaskCardLeaf(
                                viewModel = viewModel,
                                taskId = pair[0].first,
                                index = pairIndex * 2,
                                refreshKey = batchRefreshKey
                            )
                        }
                        if (pair.size > 1) {
                            Box(modifier = Modifier.weight(1f)) {
                                DownloadTaskCardLeaf(
                                    viewModel = viewModel,
                                    taskId = pair[1].first,
                                    index = pairIndex * 2 + 1,
                                    refreshKey = batchRefreshKey
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            taskStates.forEachIndexed { index, state ->
                key(state.first) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        DownloadTaskCardLeaf(
                            viewModel = viewModel,
                            taskId = state.first,
                            index = index,
                            refreshKey = batchRefreshKey
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCardLeaf(
    viewModel: ObsidianViewModel,
    taskId: Long,
    index: Int,
    refreshKey: String
) {
    val taskFlow = remember(viewModel, taskId) {
        viewModel.downloadTasks.map { tasks -> tasks.firstOrNull { it.taskId == taskId } }.distinctUntilChanged()
    }
    val task by taskFlow.collectAsStateWithLifecycle(initialValue = null)
    val currentTask = task ?: return
    DownloadTaskCard(
        task = currentTask,
        onCancel = { viewModel.cancelDownload(taskId) },
        onRetryTag = { viewModel.retryTagging(it) },
        onRetryFailed = { viewModel.retryDownload(it) },
        modifier = Modifier.staggeredListItemEnter(
            index = index,
            maxAnimatedIndex = 8,
            refreshKey = refreshKey
        )
    )
}

@Composable
private fun BatchNodeSyncSummaryLeaf(viewModel: ObsidianViewModel, appColors: AppThemePalette) {
    val summaryFlow = remember(viewModel) {
        viewModel.downloadTasks.map { computeBatchNodeSyncSummary(it) }.distinctUntilChanged()
    }
    val summary by summaryFlow.collectAsStateWithLifecycle(
        initialValue = computeBatchNodeSyncSummary(emptyList())
    )
    BatchDownloadNodeSyncIndicator(summary = summary, appColors = appColors)
}

enum class DecentralizedNodeSyncPhase {
    IDLE,
    HANDSHAKING_NODES,
    SYNCING_STREAM,
    FINALIZING_METADATA,
    ALL_NODES_SYNCED,
    DEGRADED_NODE_RETRY
}

@Immutable
data class BatchNodeSyncSummary(
    val phase: DecentralizedNodeSyncPhase,
    val connectedNodeCount: Int,
    val activeStreamCount: Int,
    val completedCount: Int,
    val totalCount: Int,
    val aggregateProgress: Float,
    val aggregateSpeedKbps: Float,
    val statusHeadline: String,
    val isPulsing: Boolean,
    val failedCount: Int = 0,
    val isPartialSuccess: Boolean = false
)

internal fun computeBatchNodeSyncSummary(tasks: List<DownloadTask>): BatchNodeSyncSummary {
    if (tasks.isEmpty()) {
        return BatchNodeSyncSummary(
            phase = DecentralizedNodeSyncPhase.IDLE,
            connectedNodeCount = 0,
            activeStreamCount = 0,
            completedCount = 0,
            totalCount = 0,
            aggregateProgress = 0f,
            aggregateSpeedKbps = 0f,
            statusHeadline = "DECENTRALIZED NODE MESH • IDLE",
            isPulsing = false,
            failedCount = 0,
            isPartialSuccess = false
        )
    }

    var completedCount = 0
    var failedCount = 0
    var connectingCount = 0
    var streamingCount = 0
    var embeddingCount = 0
    var activeCount = 0
    var speedSumKbps = 0f
    var progressSum = 0f
    var nonCancelledCount = 0
    var firstFailureCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNKNOWN
    val distinctNodes = HashSet<String>(tasks.size.coerceAtLeast(4))

    for (task in tasks) {
        val providerNode = task.provider.trim().lowercase()
        if (providerNode.isNotBlank()) {
            distinctNodes.add(providerNode)
        }
        when (task.status) {
            DownloadStatus.COMPLETED,
            DownloadStatus.COMPLETED_WITHOUT_TAGS -> {
                completedCount++
                nonCancelledCount++
                progressSum += 1f
            }
            DownloadStatus.EMBEDDING_TAGS -> {
                embeddingCount++
                activeCount++
                nonCancelledCount++
                speedSumKbps += task.speedKbps.coerceAtLeast(0f)
                progressSum += maxOf(task.progress.coerceIn(0f, 1f), 0.94f)
            }
            DownloadStatus.DOWNLOADING_STREAM -> {
                streamingCount++
                activeCount++
                nonCancelledCount++
                speedSumKbps += task.speedKbps.coerceAtLeast(0f)
                progressSum += task.progress.coerceIn(0.08f, 0.98f)
            }
            DownloadStatus.CONNECTING_PROVIDER -> {
                connectingCount++
                activeCount++
                nonCancelledCount++
                progressSum += maxOf(task.progress.coerceIn(0f, 1f), 0.14f)
            }
            DownloadStatus.FETCHING_METADATA -> {
                connectingCount++
                activeCount++
                nonCancelledCount++
                progressSum += maxOf(task.progress.coerceIn(0f, 1f), 0.09f)
            }
            DownloadStatus.QUEUED -> {
                connectingCount++
                activeCount++
                nonCancelledCount++
                progressSum += 0.04f
            }
            DownloadStatus.FAILED -> {
                failedCount++
                nonCancelledCount++
                progressSum += task.progress.coerceIn(0f, 1f)
                if (firstFailureCategory == com.anuj.obsidian.data.remote.unified.DownloadErrorCategory.UNKNOWN) {
                    firstFailureCategory = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
                        .classifyFromMessage(task.errorMessage)
                }
            }
            DownloadStatus.CANCELLED -> Unit
        }
    }

    val effectiveTotal = nonCancelledCount.coerceAtLeast(1)
    val aggregateProgress = (progressSum / effectiveTotal.toFloat()).coerceIn(0f, 1f)
    val connectedNodeCount = when {
        distinctNodes.isNotEmpty() -> maxOf(distinctNodes.size, activeCount.coerceAtMost(4))
        activeCount > 0 -> activeCount.coerceIn(1, 4)
        completedCount > 0 -> 1
        else -> 0
    }

    val phase = when {
        streamingCount > 0 -> DecentralizedNodeSyncPhase.SYNCING_STREAM
        embeddingCount > 0 -> DecentralizedNodeSyncPhase.FINALIZING_METADATA
        connectingCount > 0 -> DecentralizedNodeSyncPhase.HANDSHAKING_NODES
        failedCount > 0 -> DecentralizedNodeSyncPhase.DEGRADED_NODE_RETRY
        else -> DecentralizedNodeSyncPhase.ALL_NODES_SYNCED
    }

    val isPulsing = phase == DecentralizedNodeSyncPhase.HANDSHAKING_NODES ||
        phase == DecentralizedNodeSyncPhase.SYNCING_STREAM ||
        phase == DecentralizedNodeSyncPhase.FINALIZING_METADATA

    val isPartialSuccess = failedCount > 0 && completedCount > 0
    val failureLabel = firstFailureCategory.shortBannerLabel

    val statusHeadline = when (phase) {
        DecentralizedNodeSyncPhase.HANDSHAKING_NODES ->
            "NODE MESH • HANDSHAKING $connectedNodeCount DECENTRALIZED ${if (connectedNodeCount == 1) "NODE" else "NODES"}"
        DecentralizedNodeSyncPhase.SYNCING_STREAM ->
            "NODE MESH • LIVE SYNC ($connectedNodeCount ${if (connectedNodeCount == 1) "NODE" else "NODES"} • $activeCount STREAMING)"
        DecentralizedNodeSyncPhase.FINALIZING_METADATA ->
            "NODE MESH • VERIFYING LOSSLESS BLOCKS & TAGS"
        DecentralizedNodeSyncPhase.ALL_NODES_SYNCED ->
            "NODE MESH • $completedCount/$effectiveTotal DECENTRALIZED STREAMS SYNCED"
        DecentralizedNodeSyncPhase.DEGRADED_NODE_RETRY ->
            if (isPartialSuccess) {
                "NODE MESH • PARTIAL SYNC • $failureLabel ($failedCount FAILED • $completedCount SYNCED)"
            } else {
                "NODE MESH • $failureLabel ($failedCount FAILED • 0 SYNCED)"
            }
        DecentralizedNodeSyncPhase.IDLE ->
            "NODE MESH • IDLE"
    }

    return BatchNodeSyncSummary(
        phase = phase,
        connectedNodeCount = connectedNodeCount,
        activeStreamCount = activeCount,
        completedCount = completedCount,
        totalCount = effectiveTotal,
        aggregateProgress = aggregateProgress,
        aggregateSpeedKbps = speedSumKbps,
        statusHeadline = statusHeadline,
        isPulsing = isPulsing,
        failedCount = failedCount,
        isPartialSuccess = isPartialSuccess
    )
}

@Composable
internal fun Modifier.decentralizedNodePulseOverlay(
    isPulsing: Boolean,
    pulseColor: Color,
    progressProvider: () -> Float
): Modifier {
    if (!isPulsing || isObsidianReducedMotion()) return this
    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current
        .lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    if (!lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return this
    val infiniteTransition = rememberInfiniteTransition(label = "decentralized_node_bar_pulse")
    val pulseAlphaState = infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 760, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "node_pulse_alpha"
    )
    val pulseSweepState = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1280, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "node_pulse_sweep"
    )
    return this
        .graphicsLayer {
            val glow = pulseAlphaState.value
            alpha = (0.86f + 0.14f * glow).coerceIn(0.84f, 1f)
        }
        .drawWithContent {
            drawContent()
            val currentProgress = progressProvider().coerceIn(0.06f, 1f)
            val activeWidth = (size.width * currentProgress).coerceAtLeast(12.dp.toPx())
            val glowAlpha = pulseAlphaState.value
            val sweepFrac = pulseSweepState.value
            val bandWidth = (activeWidth * 0.34f).coerceIn(16.dp.toPx(), 88.dp.toPx())
            val bandCenter = -bandWidth * 0.5f + (activeWidth + bandWidth) * sweepFrac
            val bandStart = (bandCenter - bandWidth * 0.5f).coerceIn(0f, activeWidth)
            val bandEnd = (bandCenter + bandWidth * 0.5f).coerceIn(bandStart, activeWidth)

            if (bandEnd > bandStart) {
                val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                drawRoundRect(
                    color = pulseColor,
                    topLeft = Offset(bandStart, 0f),
                    size = Size(bandEnd - bandStart, size.height),
                    cornerRadius = corner,
                    alpha = (0.34f * glowAlpha).coerceIn(0f, 0.45f)
                )
            }
        }
}

@Composable
internal fun BatchDownloadNodeSyncIndicator(
    summary: BatchNodeSyncSummary,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    if (summary.phase == DecentralizedNodeSyncPhase.IDLE) return

    val isReducedMotion = isObsidianReducedMotion()
    val accentColor = when (summary.phase) {
        DecentralizedNodeSyncPhase.ALL_NODES_SYNCED -> appColors.primary
        DecentralizedNodeSyncPhase.DEGRADED_NODE_RETRY -> Color(0xFFFFA726)
        DecentralizedNodeSyncPhase.HANDSHAKING_NODES -> appColors.secondary
        DecentralizedNodeSyncPhase.SYNCING_STREAM -> appColors.secondary
        DecentralizedNodeSyncPhase.FINALIZING_METADATA -> appColors.primaryLight
        DecentralizedNodeSyncPhase.IDLE -> appColors.secondary
    }

    val animatedBatchProgressState = if (isReducedMotion) {
        rememberUpdatedState(summary.aggregateProgress)
    } else {
        animateFloatAsState(
            targetValue = summary.aggregateProgress,
            animationSpec = MotionSpec.SpringProgress,
            label = "batch_node_sync_progress"
        )
    }

    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current
        .lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val beaconPulseState = if (
        summary.isPulsing &&
        !isReducedMotion &&
        lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    ) {
        val infiniteTransition = rememberInfiniteTransition(label = "node_beacon_pulse")
        infiniteTransition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 760, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "node_beacon_alpha"
        )
    } else {
        rememberUpdatedState(1f)
    }

    Surface(
        shape = HomeGlassShape14,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        modifier = modifier
            .fillMaxWidth()
            .testTag("batch_download_node_sync_indicator")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .drawBehind {
                                val pulse = beaconPulseState.value
                                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                                if (summary.isPulsing) {
                                    drawCircle(
                                        color = accentColor.copy(alpha = (0.36f * pulse).coerceIn(0.08f, 0.42f)),
                                        radius = (size.minDimension * 0.5f) * (0.75f + 0.35f * pulse),
                                        center = center
                                    )
                                }
                                drawCircle(
                                    color = accentColor,
                                    radius = size.minDimension * 0.28f,
                                    center = center
                                )
                            }
                    )
                    Text(
                        text = summary.statusHeadline,
                        color = appColors.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                val telemetryBadge = remember(
                    summary.phase,
                    summary.aggregateSpeedKbps,
                    summary.aggregateProgress
                ) {
                    val pct = (summary.aggregateProgress * 100f).toInt().coerceIn(0, 100)
                    if (summary.aggregateSpeedKbps > 0f && summary.isPulsing) {
                        "${formatFixed(summary.aggregateSpeedKbps / 1024f, 1)} MB/s • $pct%"
                    } else {
                        "$pct%"
                    }
                }

                Text(
                    text = telemetryBadge,
                    color = accentColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }

            LinearProgressIndicator(
                progress = { animatedBatchProgressState.value },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(ObsidianShapes.Dp2)
                    .decentralizedNodePulseOverlay(
                        isPulsing = summary.isPulsing && !isReducedMotion,
                        pulseColor = accentColor,
                        progressProvider = { animatedBatchProgressState.value }
                    )
                    .testTag("batch_download_node_sync_progress"),
                color = accentColor,
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
        }
    }
}
