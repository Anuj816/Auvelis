package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.sin

@Composable
fun WaveformVisualizer(
    progressFraction: Float,
    isPlaying: Boolean,
    onSeekFraction: (Float) -> Unit,
    activeColor: Color = Color(0xFF00E5FF),
    inactiveColor: Color = Color(0xFF2C303B),
    playedBarColor: Color = Color(0xFF00E5FF),
    accentGold: Color = Color(0xFFFFD700),
    barCount: Int = 45,
    height: Dp = 64.dp,
    modifier: Modifier = Modifier
) {
    val latestProgress by rememberUpdatedState(progressFraction)
    WaveformVisualizer(
        progressProvider = { latestProgress },
        isPlaying = isPlaying,
        onSeekFraction = onSeekFraction,
        activeColor = activeColor,
        inactiveColor = inactiveColor,
        playedBarColor = playedBarColor,
        accentGold = accentGold,
        barCount = barCount,
        height = height,
        modifier = modifier
    )
}

@Composable
fun WaveformVisualizer(
    progressProvider: () -> Float,
    isPlaying: Boolean,
    onSeekFraction: (Float) -> Unit,
    activeColor: Color = Color(0xFF00E5FF),
    inactiveColor: Color = Color(0xFF2C303B),
    playedBarColor: Color = Color(0xFF00E5FF),
    accentGold: Color = Color(0xFFFFD700),
    barCount: Int = 45,
    height: Dp = 64.dp,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val latestOnSeekFraction by rememberUpdatedState(onSeekFraction)
    val latestProgressProvider by rememberUpdatedState(progressProvider)

    val budgetCanAnimate by remember {
        DevicePerformanceManager.budgetFlow
            .map {
                !it.isReducedMotion &&
                    !it.isListScrolling &&
                    it.tier != DevicePerformanceTier.POTATO &&
                    it.effectivePerformanceMode != "disabled"
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion &&
                !it.isListScrolling &&
                it.tier != DevicePerformanceTier.POTATO &&
                it.effectivePerformanceMode != "disabled"
        }
    )
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val isAppForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val animEnabled = isPlaying && isAppForeground && budgetCanAnimate && !isReducedMotion

    // Single consolidated infinite phase driver (eliminates redundant second infinite animation clock)
    val phaseState = if (animEnabled) {
        rememberInfiniteTransition(label = "waveform_anim").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * Math.PI).toFloat(),
            animationSpec = ObsidianMotion.Continuous.SlowSpinSpec,
            label = "phase"
        )
    } else {
        null
    }

    val safeBarCount = barCount.coerceAtLeast(1)
    val baseHeights = remember(safeBarCount) {
        FloatArray(safeBarCount) { index ->
            val norm = index.toFloat() / safeBarCount
            (sin(norm * 14.0) * 0.35 + sin(norm * 6.5) * 0.45 + 0.55).toFloat().coerceIn(0.18f, 1.0f)
        }
    }

    val activeBrush = remember(playedBarColor, activeColor, accentGold) {
        val topColor = if (playedBarColor != activeColor) playedBarColor else activeColor
        Brush.verticalGradient(colors = listOf(topColor, accentGold))
    }
    val inactiveBrush = remember(inactiveColor) {
        Brush.verticalGradient(colors = listOf(inactiveColor, inactiveColor.copy(alpha = 0.5f)))
    }
    val scrubPreviewFraction = remember { androidx.compose.runtime.mutableFloatStateOf(-1f) }

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds()
            .pointerInput(safeBarCount) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val widthF = size.width.toFloat()
                    if (widthF <= 0f || !down.position.x.isFinite()) return@awaitEachGesture
                    val downFrac = (down.position.x / widthF).coerceIn(0f, 1f)
                    val touchSlop = viewConfiguration.touchSlop
                    var draggedHorizontally = false
                    var cancelled = false
                    var lastX = down.position.x

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            break
                        }
                        val dx = kotlin.math.abs(change.position.x - down.position.x)
                        val dy = kotlin.math.abs(change.position.y - down.position.y)
                        if (!draggedHorizontally) {
                            if (dy > touchSlop && dy > dx * 1.2f) {
                                cancelled = true
                                break
                            }
                            if (dx > touchSlop) {
                                draggedHorizontally = true
                            }
                        }
                        if (draggedHorizontally && change.position.x.isFinite()) {
                            change.consume()
                            lastX = change.position.x
                            scrubPreviewFraction.floatValue = (lastX / widthF).coerceIn(0f, 1f)
                        }
                    }

                    if (!cancelled) {
                        val targetFraction = if (draggedHorizontally) {
                            (lastX / widthF).coerceIn(0f, 1f)
                        } else {
                            downFrac
                        }
                        latestOnSeekFraction(targetFraction)
                    }
                    scrubPreviewFraction.floatValue = -1f
                }
            }
            .drawWithCache {
                val widthPx = size.width
                val heightPx = size.height
                val safeCount = minOf(safeBarCount, baseHeights.size)
                val spacingPx = 3.dp.toPx()
                val barWidthPx = if (safeCount > 0) {
                    ((widthPx - (safeCount - 1) * spacingPx) / safeCount).coerceAtLeast(2.dp.toPx())
                } else 2.dp.toPx()
                val stepPx = barWidthPx + spacingPx
                val corner = CornerRadius(barWidthPx * 0.5f, barWidthPx * 0.5f)
                val glowRadiusPx = 24.dp.toPx().coerceAtMost(heightPx * 0.5f)
                val centerY = heightPx * 0.5f

                // Precompute X coordinates and normalized fractions once per layout size
                val barXPositions = FloatArray(safeCount) { i -> i * stepPx }
                val barFractions = FloatArray(safeCount) { i -> i.toFloat() / safeCount }
                val staticBarHeights = FloatArray(safeCount) { i -> heightPx * baseHeights[i] }
                val staticBarTops = FloatArray(safeCount) { i -> (heightPx - staticBarHeights[i]) * 0.5f }

                onDrawBehind {
                    if (safeCount <= 0 || widthPx <= 0f || heightPx <= 0f) return@onDrawBehind
                    val liveScrub = scrubPreviewFraction.floatValue
                    val progress = if (liveScrub >= 0f) {
                        liveScrub
                    } else {
                        latestProgressProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                    }
                    val motionPaused = DevicePerformanceManager.isListScrollingActive ||
                        DevicePerformanceManager.isSheetAnimatingActive
                    val effectiveAnim = animEnabled && !motionPaused
                    val phase = if (effectiveAnim) (phaseState?.value ?: 0f) else 0f
                    val pulseGlow = if (effectiveAnim) 0.65f + 0.25f * sin(phase) else 0.5f

                    if (isPlaying || liveScrub >= 0f) {
                        val progressX = (widthPx * progress).coerceIn(glowRadiusPx * 0.25f, (widthPx - glowRadiusPx * 0.25f).coerceAtLeast(0f))
                        drawCircle(
                            color = activeColor,
                            alpha = 0.25f * pulseGlow,
                            radius = glowRadiusPx,
                            center = Offset(progressX, centerY)
                        )
                    }

                    for (i in 0 until safeCount) {
                        val barHeight: Float
                        val y: Float
                        if (effectiveAnim) {
                            val wave = sin(phase + i * 0.22f) * 0.24f
                            val dynamicFactor = (baseHeights[i] + wave).coerceIn(0.15f, 1.0f)
                            barHeight = heightPx * dynamicFactor
                            y = (heightPx - barHeight) * 0.5f
                        } else {
                            barHeight = staticBarHeights[i]
                            y = staticBarTops[i]
                        }

                        val isPlayed = barFractions[i] <= progress
                        drawRoundRect(
                            brush = if (isPlayed) activeBrush else inactiveBrush,
                            topLeft = Offset(barXPositions[i], y),
                            size = Size(barWidthPx, barHeight),
                            cornerRadius = corner
                        )
                    }
                }
            }
    )
}
