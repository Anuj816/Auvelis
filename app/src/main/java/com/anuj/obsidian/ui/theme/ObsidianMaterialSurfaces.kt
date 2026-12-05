package com.anuj.obsidian.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared Material 3 shape tokens for Obsidian's dark studio surfaces.
 */
object ObsidianShapes {
    val Tile: Shape = RoundedCornerShape(14.dp)
    val CompactCard: Shape = RoundedCornerShape(16.dp)
    val Card: Shape = RoundedCornerShape(20.dp)
    val Container: Shape = RoundedCornerShape(24.dp)
    val Dialog: Shape = RoundedCornerShape(28.dp)
    val BottomSheet: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val Pill: Shape = CircleShape
}

/**
 * Lightweight, opaque Material 3 tonal surface modifier.
 * Uses solid surface container fills and a crisp hairline outline with zero blur,
 * zero offscreen compositing, and zero specular gradient overhead.
 */
@Composable
fun Modifier.obsidianMaterialSurface(
    shape: Shape = ObsidianShapes.Card,
    containerColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
    elevated: Boolean = false,
    accentTint: Color? = null,
    accentBlend: Float = 0.08f
): Modifier {
    val colorScheme = MaterialTheme.colorScheme
    val baseFill = containerColor ?: if (elevated) {
        colorScheme.surfaceContainerHigh
    } else {
        colorScheme.surfaceContainer
    }
    val resolvedFill = if (accentTint != null && accentBlend > 0f) {
        lerp(baseFill, accentTint, accentBlend.coerceIn(0f, 0.28f))
    } else {
        baseFill
    }
    val resolvedBorder = borderColor ?: colorScheme.outlineVariant.copy(alpha = 0.55f)
    return this
        .clip(shape)
        .background(resolvedFill)
        .then(
            if (borderWidth > 0.dp && resolvedBorder.alpha > 0f) {
                Modifier.border(borderWidth, resolvedBorder, shape)
            } else {
                Modifier
            }
        )
}

@Composable
fun obsidianOutlineBorder(
    color: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
    width: Dp = 1.dp
): BorderStroke = BorderStroke(width, color)
