package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

val LocalShimmerBrush = compositionLocalOf<Brush?> { null }
val LocalShimmerProgress = compositionLocalOf<State<Float>?> { null }

/**
 * Shared state-driven shimmer translation so skeleton lists draw smoothly without 60fps recomposition.
 */
@Composable
fun rememberSharedShimmerProgress(): State<Float>? {
    val canShimmer by remember {
        DevicePerformanceManager.budgetFlow
            .map { !it.isReducedMotion && it.effectivePerformanceMode != "disabled" && it.tier != DevicePerformanceTier.POTATO }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion && it.effectivePerformanceMode != "disabled" && it.tier != DevicePerformanceTier.POTATO
        }
    )
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED) ||
        !canShimmer ||
        com.anuj.obsidian.ui.animation.LocalReducedMotion.current
    ) {
        return null
    }
    val transition = rememberInfiniteTransition(label = "obsidian_shimmer_transition")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1200f,
        animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.ShimmerLoopSpec,
        label = "obsidian_shimmer_translate"
    )
}

/**
 * Sweeping subtle shimmer effect brush for standalone callers.
 */
@Composable
fun shimmerBrush(
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
    highlightColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
): Brush {
    val progressState = rememberSharedShimmerProgress()
    val translateAnim = progressState?.value ?: 400f
    return remember(baseColor, highlightColor, (translateAnim / 24f).toInt()) {
        Brush.linearGradient(
            colors = listOf(
                baseColor.copy(alpha = 0.6f),
                highlightColor,
                baseColor.copy(alpha = 0.6f)
            ),
            start = Offset(translateAnim - 400f, translateAnim - 400f),
            end = Offset(translateAnim, translateAnim)
        )
    }
}

/**
 * Modifier that applies the shimmering background to any placeholder shape.
 * Reads [LocalShimmerProgress] strictly inside draw phase to avoid recomposition overhead.
 */
@Composable
fun Modifier.shimmerPlaceholder(
    shape: androidx.compose.ui.graphics.Shape = ObsidianShapes.Dp8,
    customBrush: Brush? = null
): Modifier {
    if (customBrush != null) {
        return this
            .clip(shape)
            .background(customBrush)
    }
    val localBrush = LocalShimmerBrush.current
    if (localBrush != null) {
        return this
            .clip(shape)
            .background(localBrush)
    }

    val baseColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    val highlightColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    val existingProgress = LocalShimmerProgress.current
    val progressState = if (existingProgress != null) {
        existingProgress
    } else {
        if (com.anuj.obsidian.ui.animation.LocalReducedMotion.current) {
            null
        } else {
            rememberSharedShimmerProgress()
        }
    }
    if (progressState == null) {
        return this
            .clip(shape)
            .background(baseColor.copy(alpha = 0.72f))
    }

    return this
        .clip(shape)
        .drawWithCache {
            val bandWidth = 400f
            val baseBgColor = baseColor.copy(alpha = 0.6f)
            // Single reusable shader translated on GPU matrix per frame (zero per-frame Brush allocations)
            val sweepBrush = Brush.linearGradient(
                colors = listOf(baseBgColor, highlightColor, baseBgColor),
                start = Offset(0f, 0f),
                end = Offset(bandWidth, bandWidth)
            )
            onDrawBehind {
                drawRect(color = baseBgColor)
                val shift = progressState.value - bandWidth
                withTransform({
                    translate(left = shift, top = 0f)
                }) {
                    drawRect(
                        brush = sweepBrush,
                        topLeft = Offset(0f, 0f),
                        size = androidx.compose.ui.geometry.Size(bandWidth, size.height)
                    )
                }
            }
        }
}

/**
 * Standard track row skeleton placeholder for Library, Queue, and Search.
 */
@Composable
fun TrackRowSkeleton(
    modifier: Modifier = Modifier,
    artSize: Dp = 48.dp
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Artwork square placeholder
        Box(
            modifier = Modifier
                .size(artSize)
                .shimmerPlaceholder(shape = ObsidianShapes.Dp10)
        )

        Spacer(modifier = Modifier.width(14.dp))

        // Title and artist text placeholder bars
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.68f)
                    .height(13.dp)
                    .shimmerPlaceholder(shape = ObsidianShapes.Dp4)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.42f)
                    .height(10.dp)
                    .shimmerPlaceholder(shape = ObsidianShapes.Dp4)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Right action placeholder pill
        Box(
            modifier = Modifier
                .size(26.dp)
                .shimmerPlaceholder(shape = CircleShape)
        )
    }
}

/**
 * Multi-row skeleton list for library and queue screens.
 * Uses a single shared shimmer transition read purely in draw phase.
 */
@Composable
fun TrackListSkeleton(
    count: Int = 7,
    modifier: Modifier = Modifier
) {
    val sharedProgress = rememberSharedShimmerProgress()
    CompositionLocalProvider(LocalShimmerProgress provides sharedProgress) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            repeat(count) {
                TrackRowSkeleton()
            }
        }
    }
}

/**
 * Shimmer placeholder for Home Screen trending hero cards and charts.
 * Uses a single shared shimmer transition read purely in draw phase.
 */
@Composable
fun HomeChartSkeleton(
    modifier: Modifier = Modifier
) {
    val sharedProgress = rememberSharedShimmerProgress()
    CompositionLocalProvider(LocalShimmerProgress provides sharedProgress) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Chart Card Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(115.dp)
                    .shimmerPlaceholder(shape = ObsidianShapes.Dp16)
            )

            // Track items under the chart
            repeat(5) {
                TrackRowSkeleton(artSize = 44.dp)
            }
        }
    }
}
