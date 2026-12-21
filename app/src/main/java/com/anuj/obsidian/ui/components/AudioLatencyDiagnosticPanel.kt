package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.diagnostics.AudioBottleneckFinding
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine
import com.anuj.obsidian.audio.diagnostics.AudioLatencySnapshot
import com.anuj.obsidian.audio.diagnostics.BottleneckSeverity
import com.anuj.obsidian.audio.diagnostics.BufferBenchmarkResult
import com.anuj.obsidian.audio.diagnostics.BufferProbeStatus
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.util.formatFixed

private val LatencyCardShape = ObsidianShapes.Dp14
private val LatencyPanelShape = ObsidianShapes.Dp12
private val LatencyTileShape = ObsidianShapes.Dp10
private val LatencyBadgeShape = ObsidianShapes.Dp8
private val LatencyStatusBadgeShape = ObsidianShapes.Dp6

private val BUFFER_FILTER_OPTIONS = listOf(
    null to "Full Hi-Res Sweep",
    2048 to "2048f Studio",
    4096 to "4096f Hi-Res",
    8192 to "8192f Deep",
    16384 to "16384f Stress"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioLatencyDiagnosticSheet(
    lowLatencyPipelineEnabled: Boolean = true,
    onDismiss: () -> Unit
) {
    val colors = ObsidianTheme.colors
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "NATIVE AUDIO LATENCY PROFILER",
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.9.sp
                        )
                        Text(
                            text = "AudioTrack HAL timing & hi-res buffer stress suite",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("btn_close_latency_sheet")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Audio Latency Profiler",
                        tint = colors.textSecondary
                    )
                }
            }

            AudioLatencyDiagnosticPanel(
                context = context,
                clipboardManager = clipboardManager,
                lowLatencyPipelineEnabled = lowLatencyPipelineEnabled
            )
        }
    }
}

@Composable
fun AudioLatencyDiagnosticPanel(
    context: Context,
    clipboardManager: ClipboardManager,
    lowLatencyPipelineEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()
    val colorScheme = MaterialTheme.colorScheme
    val selectedFilterChipContainer = remember(colors.primary) { colors.primary.copy(alpha = 0.16f) }
    val unselectedFilterChipContainer = remember(colorScheme) { colorScheme.surfaceContainerHigh.copy(alpha = 0.82f) }
    val selectedFilterChipBorder = remember(colors.primary) { colors.primary.copy(alpha = 0.30f) }
    val unselectedFilterChipBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
    val diagnosticState by AudioLatencyDiagnosticEngine.state.collectAsStateWithLifecycle()

    LaunchedEffect(lowLatencyPipelineEnabled) {
        AudioLatencyDiagnosticEngine.refreshSnapshot(context, lowLatencyPipelineEnabled)
    }

    val snapshot = diagnosticState.snapshot

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Live Output Latency Baseline Telemetry Grid
        LatencyTelemetrySummaryCard(snapshot = snapshot)

        // 2. Buffer Size Sweep Selector Chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "HIGH-RESOLUTION BUFFER TEST PROFILE",
                color = colors.textMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BUFFER_FILTER_OPTIONS.forEach { (frames, label) ->
                    val isSelected = diagnosticState.selectedFocusFrames == frames
                    val tagSuffix = frames?.toString() ?: "all"
                    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                    val chipContainerColor by animateColorAsState(
                        targetValue = if (isSelected) selectedFilterChipContainer else unselectedFilterChipContainer,
                        animationSpec = colorSpec,
                        label = "latency_filter_bg_$tagSuffix"
                    )
                    val chipBorderColor by animateColorAsState(
                        targetValue = if (isSelected) selectedFilterChipBorder else unselectedFilterChipBorder,
                        animationSpec = colorSpec,
                        label = "latency_filter_border_$tagSuffix"
                    )
                    val chipTextColor by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else colors.textPrimary,
                        animationSpec = colorSpec,
                        label = "latency_filter_text_$tagSuffix"
                    )
                    Surface(
                        shape = LatencyTileShape,
                        color = chipContainerColor,
                        border = BorderStroke(0.75.dp, chipBorderColor),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(LatencyTileShape)
                            .then(
                                if (diagnosticState.isRunning) {
                                    Modifier
                                } else {
                                    Modifier.pressSpring(scaleDown = 0.94f, shape = LatencyTileShape)
                                }
                            )
                            .semantics { selected = isSelected }
                            .clickable(enabled = !diagnosticState.isRunning) {
                                AudioLatencyDiagnosticEngine.selectFocusBufferFrames(frames)
                            }
                            .testTag("latency_filter_$tagSuffix")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = label,
                                color = chipTextColor,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // 3. Primary Run / Cancel / Refresh / Copy Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (diagnosticState.isRunning) {
                Button(
                    onClick = { AudioLatencyDiagnosticEngine.cancelDiagnostic() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ErrorRed.copy(alpha = 0.2f),
                        contentColor = ErrorRed
                    ),
                    shape = LatencyPanelShape,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .pressSpring(scaleDown = 0.94f, shape = LatencyPanelShape)
                        .testTag("btn_cancel_latency_diagnostic")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop Probe", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = {
                        AudioLatencyDiagnosticEngine.startDiagnostic(
                            context = context,
                            lowLatencyPipelineEnabled = lowLatencyPipelineEnabled,
                            focusBufferFrames = diagnosticState.selectedFocusFrames
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = computeContrastOnColor(colors.primary)
                    ),
                    shape = LatencyPanelShape,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .pressSpring(scaleDown = 0.94f, shape = LatencyPanelShape)
                        .testTag("btn_run_latency_diagnostic")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Measure Latency & Buffers", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }

            OutlinedButton(
                onClick = { AudioLatencyDiagnosticEngine.refreshSnapshot(context, lowLatencyPipelineEnabled) },
                enabled = !diagnosticState.isRunning,
                shape = LatencyPanelShape,
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .pressSpring(scaleDown = 0.94f, shape = LatencyPanelShape)
                    .testTag("btn_refresh_latency_snapshot")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refresh native baseline",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            OutlinedButton(
                onClick = {
                    val report = AudioLatencyDiagnosticEngine.formatDiagnosticReport(diagnosticState)
                    clipboardManager.setText(AnnotatedString(report))
                    Toast.makeText(context, "Audio latency report copied", Toast.LENGTH_SHORT).show()
                },
                shape = LatencyPanelShape,
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .pressSpring(scaleDown = 0.94f, shape = LatencyPanelShape)
                    .testTag("btn_copy_latency_report")
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy audio latency report",
                    tint = colors.secondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // 4. Live Probe Progress Bar
        AnimatedVisibility(
            visible = diagnosticState.isRunning,
            enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else MotionSpec.ExpandPanelEnter,
            exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else MotionSpec.ExpandPanelExit
        ) {
            Surface(
                shape = LatencyPanelShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.30f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = diagnosticState.currentProbeLabel.ifBlank { "Probing native audio HAL..." },
                            color = colors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(diagnosticState.progressFraction * 100).toInt()}%",
                            color = colors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    LinearProgressIndicator(
                        progress = { diagnosticState.progressFraction.coerceIn(0f, 1f) },
                        color = colors.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                }
            }
        }

        if (!diagnosticState.errorMessage.isNullOrBlank()) {
            Text(
                text = diagnosticState.errorMessage.orEmpty(),
                color = ErrorRed,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // 5. Buffer Benchmark Results
        if (diagnosticState.results.isNotEmpty()) {
            val maxLatencyMs = diagnosticState.results
                .maxOfOrNull { it.measuredOutputLatencyMs }
                ?.coerceAtLeast(30f) ?: 100f

            Text(
                text = "HIGH-RESOLUTION BUFFER BENCHMARK (${diagnosticState.results.size} PROFILES)",
                color = colors.textMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                diagnosticState.results.forEach { result ->
                    BufferBenchmarkResultRow(
                        result = result,
                        maxLatencyScaleMs = maxLatencyMs
                    )
                }
            }
        }

        // 6. Native Audio Layer Bottleneck Analysis
        if (diagnosticState.findings.isNotEmpty()) {
            Text(
                text = "NATIVE AUDIO BOTTLENECK DIAGNOSTICS",
                color = colors.textMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                diagnosticState.findings.forEach { finding ->
                    BottleneckFindingCard(finding = finding)
                }
            }
        }
    }
}

@Composable
private fun LatencyTelemetrySummaryCard(snapshot: AudioLatencySnapshot) {
    val colors = ObsidianTheme.colors
    Surface(
        shape = LatencyCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = snapshot.outputDeviceName,
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${snapshot.routeClassification.label} • ${snapshot.nativeSampleRateHz / 1000.0} kHz Native HAL",
                        color = colors.textSecondary,
                        fontSize = 11.sp
                    )
                }
                Surface(
                    shape = LatencyBadgeShape,
                    color = if (snapshot.observedUnderruns > 0) ErrorRed.copy(alpha = 0.16f) else colors.primary.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "UNDERRUNS: ${snapshot.observedUnderruns}",
                        color = if (snapshot.observedUnderruns > 0) ErrorRed else colors.primary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LatencyMetricTile(
                    label = "HAL PERIOD",
                    value = "${formatFixed(snapshot.halPeriodLatencyMs, 1)} ms",
                    sub = "${snapshot.halFramesPerBuffer} frames",
                    accentColor = colors.primary,
                    modifier = Modifier.weight(1f)
                )
                LatencyMetricTile(
                    label = "SYSTEM OUT",
                    value = snapshot.systemOutputLatencyMs?.let {
                        "${formatFixed(it, 0)} ms"
                    } ?: "Probe Req",
                    sub = "${snapshot.activeSinkSampleRateHz / 1000.0}k ${snapshot.activeSinkBitDepthLabel}",
                    accentColor = colors.secondary,
                    modifier = Modifier.weight(1f)
                )
                LatencyMetricTile(
                    label = "SINK QUEUE",
                    value = "${snapshot.configuredExoMinBufferMs} ms",
                    sub = "Max ${snapshot.configuredExoMaxBufferMs} ms",
                    accentColor = colors.goldAccent,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun LatencyMetricTile(
    label: String,
    value: String,
    sub: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    Surface(
        shape = LatencyTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                color = colors.textMuted,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp
            )
            Text(
                text = value,
                color = accentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
            Text(
                text = sub,
                color = colors.textSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BufferBenchmarkResultRow(
    result: BufferBenchmarkResult,
    maxLatencyScaleMs: Float
) {
    val colors = ObsidianTheme.colors
    val statusColor = when (result.status) {
        BufferProbeStatus.OPTIMAL -> colors.primary
        BufferProbeStatus.BOTTLENECK -> ErrorRed
        BufferProbeStatus.UNSUPPORTED -> WarningAmber
    }

    Surface(
        shape = LatencyPanelShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        border = BorderStroke(0.75.dp, statusColor.copy(alpha = 0.30f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("latency_result_${result.profileId}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = result.label,
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Surface(
                    shape = LatencyStatusBadgeShape,
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = result.status.label,
                        color = statusColor,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }

            if (result.status != BufferProbeStatus.UNSUPPORTED) {
                val barFraction = (result.measuredOutputLatencyMs / maxLatencyScaleMs).coerceIn(0.04f, 1f)
                val barTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .drawWithCache {
                            val cornerPx = 4.dp.toPx()
                            val cornerRadius = CornerRadius(cornerPx, cornerPx)
                            val fillBrush = Brush.horizontalGradient(
                                colors = listOf(statusColor.copy(alpha = 0.7f), statusColor)
                            )
                            val fillSize = Size(width = size.width * barFraction, height = size.height)
                            onDrawBehind {
                                drawRoundRect(
                                    color = barTrackColor,
                                    cornerRadius = cornerRadius,
                                    size = size
                                )
                                drawRoundRect(
                                    brush = fillBrush,
                                    cornerRadius = cornerRadius,
                                    topLeft = Offset.Zero,
                                    size = fillSize
                                )
                            }
                        }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Out ${formatFixed(result.measuredOutputLatencyMs, 1)} ms • Alloc ${result.allocatedBufferFrames}f (HAL min ${result.minHalBufferFrames}f)",
                        color = colors.textSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Underruns: ${result.underrunDelta}",
                        color = if (result.underrunDelta > 0) ErrorRed else colors.textMuted,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "Write Avg/Max ${formatFixed(result.avgWriteTimeMs, 2)}/${formatFixed(result.maxWriteTimeMs, 2)} ms vs ${formatFixed(result.realtimeDeadlineMs, 1)} ms deadline • DSP ${formatFixed(result.dspFrameBudgetMs, 2)} ms",
                    color = colors.textMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            if (!result.bottleneckNote.isNullOrBlank()) {
                Text(
                    text = result.bottleneckNote,
                    color = statusColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun BottleneckFindingCard(finding: AudioBottleneckFinding) {
    val colors = ObsidianTheme.colors
    val accent = when (finding.severity) {
        BottleneckSeverity.OPTIMAL -> colors.primary
        BottleneckSeverity.WARNING -> WarningAmber
        BottleneckSeverity.CRITICAL -> ErrorRed
    }
    val icon = when (finding.severity) {
        BottleneckSeverity.OPTIMAL -> Icons.Default.CheckCircle
        BottleneckSeverity.WARNING -> Icons.Default.WarningAmber
        BottleneckSeverity.CRITICAL -> Icons.Default.ErrorOutline
    }

    Surface(
        shape = LatencyPanelShape,
        color = accent.copy(alpha = 0.08f),
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.30f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("latency_finding_${finding.id}")
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = finding.severity.label,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = finding.title,
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = finding.detail,
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
                Text(
                    text = "Recommendation: ${finding.recommendation}",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 15.sp
                )
            }
        }
    }
}
