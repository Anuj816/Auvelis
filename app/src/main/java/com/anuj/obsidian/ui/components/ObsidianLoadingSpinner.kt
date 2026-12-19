package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.hardwareAccelerated
import com.anuj.obsidian.ui.theme.ObsidianTheme
import androidx.compose.runtime.remember
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.anuj.obsidian.ui.theme.LocalMornyeTokens

/**
 * High-performance hardware-accelerated loading spinner powered by [rememberInfiniteTransition].
 * Reads animated State only during the draw phase, caches [Stroke] instances across frames,
 * and pauses automatically when backgrounded or under reduced-motion budgets.
 */
@Composable
fun ObsidianLoadingSpinner(
    modifier: Modifier = Modifier,
    color: Color = LocalMornyeTokens.current.accent,
    strokeWidth: Dp = 2.5.dp,
    trackColor: Color = color.copy(alpha = 0.18f),
    size: Dp = 24.dp
) {
    val isReducedMotion by remember {
        DevicePerformanceManager.budgetFlow
            .map { it.isReducedMotion }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = DevicePerformanceManager.currentBudget.isReducedMotion)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val shouldAnimate = !isReducedMotion &&
        !com.anuj.obsidian.ui.animation.LocalReducedMotion.current &&
        lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    val infiniteTransition = if (shouldAnimate) {
        rememberInfiniteTransition(label = "obsidian_infinite_spinner")
    } else {
        null
    }

    val rotationAngleState = infiniteTransition?.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Continuous.SpinnerRotationSpec,
        label = "spinner_rotation"
    )

    val sweepAngleState = infiniteTransition?.animateFloat(
        initialValue = 45f,
        targetValue = 280f,
        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Continuous.SpinnerSweepSpec,
        label = "spinner_sweep"
    )

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Spacer(
            modifier = Modifier
                .size(size)
                .progressSemantics()
                .hardwareAccelerated()
                .drawWithCache {
                    val strokePx = strokeWidth.toPx()
                    val diameter = this.size.minDimension
                    val radius = (diameter - strokePx) / 2f
                    val center = Offset(this.size.width / 2f, this.size.height / 2f)
                    val arcTopLeft = Offset(center.x - radius, center.y - radius)
                    val arcSize = Size(radius * 2f, radius * 2f)
                    val trackStroke = Stroke(width = strokePx)
                    val arcStroke = Stroke(width = strokePx, cap = StrokeCap.Round)
                    val drawTrack = trackColor != Color.Transparent && trackColor.alpha > 0f

                    onDrawBehind {
                        if (drawTrack) {
                            drawCircle(
                                color = trackColor,
                                radius = radius,
                                center = center,
                                style = trackStroke
                            )
                        }

                        drawArc(
                            color = color,
                            startAngle = rotationAngleState?.value ?: -90f,
                            sweepAngle = sweepAngleState?.value ?: 240f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = arcStroke
                        )
                    }
                }
        )
    }
}
