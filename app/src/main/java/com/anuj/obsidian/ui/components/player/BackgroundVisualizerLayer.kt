package com.anuj.obsidian.ui.components.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.anuj.obsidian.ui.animation.hardwareModulateLayer
import com.anuj.obsidian.ui.visualizer.ObsidianGpuVisualizer

/**
 * BackgroundVisualizerLayer
 * Renders smooth 60fps hardware-accelerated visualizer graphics behind album artwork with smooth
 * crossfading between preset transitions. Always active and bulletproof.
 */
@Composable
fun BackgroundVisualizerLayer(
    presetId: Int,
    isPlaying: Boolean,
    progressProvider: () -> Float,
    alphaProvider: () -> Float,
    colorMode: String = "ORIGINAL",
    performanceMode: String = "balanced",
    fpsLimit: Int = 60,
    isLibraryScrolling: Boolean = false,
    suspendGlRendering: Boolean = false,
    modifier: Modifier = Modifier
) {
    val alpha = alphaProvider()
    if (alpha <= 0.001f) return
    ObsidianGpuVisualizer(
        modifier = modifier,
        presetId = presetId,
        isPlaying = isPlaying,
        transitionAlpha = alpha,
        isLibraryScrolling = isLibraryScrolling,
        fadeOpacity = 1f,
        performanceModeOverride = performanceMode.takeIf { it.isNotBlank() && it != "balanced" },
        fpsLimitOverride = fpsLimit.takeIf { it > 0 && it != 60 },
        suspendGlRendering = suspendGlRendering
    )
}
