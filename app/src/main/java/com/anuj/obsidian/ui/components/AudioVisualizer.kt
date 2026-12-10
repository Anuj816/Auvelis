package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.sin

@Composable
fun AudioVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 32
) {
    val appColors = ObsidianTheme.colors
    val budgetCanAnimate by remember {
        DevicePerformanceManager.budgetFlow
            .map { !it.isReducedMotion && !it.isListScrolling && it.tier != DevicePerformanceTier.POTATO && it.effectivePerformanceMode != "disabled" }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion && !it.isListScrolling && it.tier != DevicePerformanceTier.POTATO && it.effectivePerformanceMode != "disabled"
        }
    )
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val animEnabled = isPlaying &&
        lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
        !com.anuj.obsidian.ui.animation.LocalReducedMotion.current &&
        budgetCanAnimate

    val phaseState = if (animEnabled) {
        val infiniteTransition = rememberInfiniteTransition(label = "VisualizerTransition")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 6.28318f,
            animationSpec = ObsidianMotion.Continuous.SlowSpinSpec,
            label = "phaseAnimation"
        )
    } else {
        null
    }

    val evenColor = remember(appColors.primary, isPlaying) {
        appColors.primary.copy(alpha = if (isPlaying) 0.85f else 0.3f)
    }
    val oddColor = remember(appColors.secondary, isPlaying) {
        appColors.secondary.copy(alpha = if (isPlaying) 0.85f else 0.3f)
    }

    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val width = size.width
                val height = size.height
                val safeCount = barCount.coerceAtLeast(1)
                val barWidth = width / (safeCount * 1.5f)
                val barSpacing = barWidth * 0.5f

                onDrawBehind {
                    val motionPaused = DevicePerformanceManager.isListScrollingActive ||
                        DevicePerformanceManager.isSheetAnimatingActive
                    val effectiveAnim = animEnabled && !motionPaused
                    val phase = if (effectiveAnim) (phaseState?.value ?: 0f) else 0f
                    for (i in 0 until safeCount) {
                        val amp = if (effectiveAnim) {
                            val wave1 = sin(phase + i * 0.4f) * 0.4f + 0.5f
                            val wave2 = sin(phase * 1.5f - i * 0.2f) * 0.3f
                            (wave1 + wave2).coerceIn(0.15f, 0.95f)
                        } else if (isPlaying && motionPaused) {
                            0.32f
                        } else {
                            0.08f
                        }

                        val barHeight = height * amp
                        val x = i * (barWidth + barSpacing) + barSpacing / 2f
                        val y = height - barHeight

                        drawRect(
                            color = if (i % 2 == 0) evenColor else oddColor,
                            topLeft = Offset(x, y),
                            size = Size(barWidth, barHeight)
                        )
                    }
                }
            }
    )
}
