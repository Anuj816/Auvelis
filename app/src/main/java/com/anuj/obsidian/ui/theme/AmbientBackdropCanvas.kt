package com.anuj.obsidian.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Live dynamic ambient mesh backdrop: three slow-drifting radial orbs tinted by the
 * active track's palette (fall back to theme accent colors when no art is loaded),
 * crossfading over 900ms on track change, finished with a readability scrim.
 *
 * Shortcut: soft multi-stop radial gradients instead of a real Gaussian blur pass —
 * visually equivalent at 0.42 scrim, no RenderEffect API gating. Upgrade only if
 * the backdrop is ever used without the scrim.
 */
@Composable
fun AmbientBackdropCanvas(
    vibrant: Color,
    dominant: Color,
    muted: Color,
    accent: Color,
    modifier: Modifier = Modifier,
    canvasBase: Color = Color(0xFF000000)
) {
    val animVibrant by animateColorAsState(
        targetValue = vibrant,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "mornye_ambient_vibrant"
    )
    val animDominant by animateColorAsState(
        targetValue = dominant,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "mornye_ambient_dominant"
    )
    val animMuted by animateColorAsState(
        targetValue = muted,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "mornye_ambient_muted"
    )
    val animAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "mornye_ambient_accent"
    )

    val isReducedMotion = isObsidianReducedMotion()
    val budgetCanAnimate by remember {
        DevicePerformanceManager.budgetFlow
            .map {
                !it.isReducedMotion &&
                    it.tier != DevicePerformanceTier.POTATO &&
                    it.effectivePerformanceMode != "disabled"
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion &&
                it.tier != DevicePerformanceTier.POTATO &&
                it.effectivePerformanceMode != "disabled"
        }
    )
    val driftState = if (!isReducedMotion && budgetCanAnimate) {
        rememberInfiniteTransition(label = "mornye_ambient_drift").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 14000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "mornye_ambient_drift_value"
        )
    } else {
        rememberUpdatedState(0.5f)
    }

    Box(modifier = modifier.background(canvasBase)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val driftAmount = driftState.value
            val w = size.width
            val h = size.height
            val maxDim = maxOf(w, h)
            fun orb(color: Color, alpha: Float, cx: Float, cy: Float, radius: Float) {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = alpha), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = radius
                    )
                )
            }
            val dx = (driftAmount - 0.5f) * maxDim * 0.12f
            val dy = (0.5f - driftAmount) * maxDim * 0.08f
            orb(animVibrant, 0.55f, w * 0.22f + dx, h * 0.18f + dy, maxDim * 0.75f)
            orb(animDominant, 0.45f, w * 0.82f - dx, h * 0.38f - dy, maxDim * 0.70f)
            orb(animMuted, 0.40f, w * 0.55f + dx * 0.6f, h * 0.85f + dy, maxDim * 0.80f)
            orb(animAccent, 0.22f, w * 0.90f, h * 0.05f, maxDim * 0.45f)
            // Readability scrim.
            drawRect(color = Color.Black.copy(alpha = 0.42f))
        }
    }
}
