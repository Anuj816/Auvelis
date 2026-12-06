package com.anuj.obsidian.ui.animation

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Immutable
internal data class EdgeZoomPageTransform(
    val pivotFractionX: Float,
    val scaleX: Float,
    val scaleY: Float,
    val translationFractionX: Float,
    val alpha: Float,
    val cornerDp: Int
)

@Immutable
internal data class PagerEdgeOverscrollTransform(
    val pivotFractionX: Float,
    val scaleX: Float,
    val scaleY: Float,
    val translationDp: Float,
    val edgeGlowAlpha: Float,
    val isLeftEdge: Boolean
)

/**
 * Computes edge-anchored perspective zoom for HorizontalPager tab switching:
 * - Outgoing/incoming pages pivot directly from the adjoining screen edge (pivotX = 1f or 0f)
 *   so screens zoom smoothly out of and into the edges with subtle parallax and rounded corners.
 * - 100% pure math safe against NaN/Infinity; intended for zero-recomposition [graphicsLayer] use.
 */
internal fun computeEdgeZoomPageTransform(pageOffset: Float): EdgeZoomPageTransform {
    if (!pageOffset.isFinite()) {
        return EdgeZoomPageTransform(
            pivotFractionX = 0.5f,
            scaleX = 1f,
            scaleY = 1f,
            translationFractionX = 0f,
            alpha = 1f,
            cornerDp = 0
        )
    }
    val clampedOffset = pageOffset.coerceIn(-1f, 1f)
    val absOffset = abs(clampedOffset)
    if (absOffset < 0.001f) {
        return EdgeZoomPageTransform(
            pivotFractionX = 0.5f,
            scaleX = 1f,
            scaleY = 1f,
            translationFractionX = 0f,
            alpha = 1f,
            cornerDp = 0
        )
    }
    // Smooth ease-out curve so initial touch response feels liquid and edge settling feels weightless
    val eased = absOffset * (1.65f - 0.65f * absOffset)
    val scale = (1f - 0.075f * eased).coerceIn(0.90f, 1f)
    val alpha = (1f - 0.24f * eased).coerceIn(0.70f, 1f)
    val cornerDp = (eased * 26f).toInt().coerceIn(0, 28)
    // Anchor zoom at the screen edge facing the neighbor page
    val pivotX = if (clampedOffset > 0f) 1f else 0f
    // Subtle edge parallax keeps the moving edge visually glued to the user's swipe
    val parallaxFraction = -clampedOffset * 0.048f

    return EdgeZoomPageTransform(
        pivotFractionX = pivotX,
        scaleX = scale,
        scaleY = scale,
        translationFractionX = parallaxFraction,
        alpha = alpha,
        cornerDp = cornerDp
    )
}

/**
 * Computes elastic edge-anchored zoom when the user swipes past the first (left) or last (right)
 * primary tab boundary.
 *
 * Sign convention:
 * - negative [edgeOverscrollSigned] in [-1f, 0f): pulling past the left edge (Home)
 * - positive [edgeOverscrollSigned] in (0f, 1f]: pulling past the right edge (Queue)
 */
internal fun computePagerEdgeOverscrollZoom(edgeOverscrollSigned: Float): PagerEdgeOverscrollTransform {
    if (!edgeOverscrollSigned.isFinite()) {
        return PagerEdgeOverscrollTransform(
            pivotFractionX = 0.5f,
            scaleX = 1f,
            scaleY = 1f,
            translationDp = 0f,
            edgeGlowAlpha = 0f,
            isLeftEdge = true
        )
    }
    val clamped = edgeOverscrollSigned.coerceIn(-1f, 1f)
    val absVal = abs(clamped)
    if (absVal < 0.002f) {
        return PagerEdgeOverscrollTransform(
            pivotFractionX = 0.5f,
            scaleX = 1f,
            scaleY = 1f,
            translationDp = 0f,
            edgeGlowAlpha = 0f,
            isLeftEdge = clamped <= 0f
        )
    }
    val isLeft = clamped < 0f
    val eased = absVal * (2f - absVal)
    return PagerEdgeOverscrollTransform(
        pivotFractionX = if (isLeft) 0f else 1f,
        scaleX = 1f + eased * 0.036f,
        scaleY = 1f + eased * 0.016f,
        translationDp = -clamped * 12f,
        edgeGlowAlpha = (eased * 0.34f).coerceIn(0f, 0.36f),
        isLeftEdge = isLeft
    )
}

internal val EdgeZoomCornerShapes: Array<Shape> = Array(29) { dp ->
    RoundedCornerShape(dp.dp)
}
