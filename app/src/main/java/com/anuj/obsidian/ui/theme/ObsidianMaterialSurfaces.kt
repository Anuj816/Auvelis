package com.anuj.obsidian.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Lightweight, opaque Material 3 tonal surface modifier with refined tactile depth.
 * Uses a single cached draw pass (solid base + whisper-soft vertical top sheen + hairline outline)
 * with zero blur, zero offscreen compositing, and zero per-frame allocations.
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
    val mornye = LocalMornyeTokens.current
    val mornyeEnabled = LocalMornyeSurfacesEnabled.current
    val baseFill = containerColor ?: if (mornyeEnabled) {
        mornye.panelTint
    } else if (elevated) {
        colorScheme.surfaceContainerHigh
    } else {
        colorScheme.surfaceContainer
    }
    val resolvedFill = remember(baseFill, accentTint, accentBlend) {
        if (accentTint != null && accentBlend > 0f) {
            lerp(baseFill, accentTint, accentBlend.coerceIn(0f, 0.28f))
        } else {
            baseFill
        }
    }
    val resolvedBorder = remember(borderColor, colorScheme.outlineVariant) {
        borderColor ?: colorScheme.outlineVariant.copy(alpha = 0.56f)
    }
    val topSheenColor = remember(resolvedFill, elevated) {
        val isDark = resolvedFill.luminance() < 0.35f
        if (isDark) {
            Color.White.copy(alpha = if (elevated) 0.055f else 0.032f)
        } else {
            Color.White.copy(alpha = if (elevated) 0.42f else 0.26f)
        }
    }
    val bottomDepthColor = remember(resolvedFill, elevated) {
        val isDark = resolvedFill.luminance() < 0.35f
        if (isDark) {
            Color.Black.copy(alpha = if (elevated) 0.14f else 0.08f)
        } else {
            Color.Black.copy(alpha = 0.025f)
        }
    }

    return this
        .clip(shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val sheenBrush = if (mornyeEnabled) {
                Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
            } else {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to topSheenColor,
                        0.45f to Color.Transparent,
                        1f to bottomDepthColor
                    ),
                    startY = 0f,
                    endY = size.height.coerceAtLeast(1f)
                )
            }
            val strokePx = if (borderWidth > 0.dp && resolvedBorder.alpha > 0f) {
                borderWidth.toPx()
            } else {
                0f
            }
            val borderStroke = if (strokePx > 0f) Stroke(width = strokePx) else null
            onDrawBehind {
                drawOutline(outline = outline, color = resolvedFill)
                drawOutline(outline = outline, brush = sheenBrush)
                if (mornyeEnabled && strokePx > 0f) {
                    drawOutline(
                        outline = outline,
                        brush = Brush.verticalGradient(
                            colors = listOf(mornye.glassHairlineTop, mornye.glassHairlineBottom),
                            startY = 0f,
                            endY = size.height.coerceAtLeast(1f)
                        ),
                        style = Stroke(width = strokePx)
                    )
                } else if (borderStroke != null) {
                    drawOutline(
                        outline = outline,
                        color = resolvedBorder,
                        style = borderStroke
                    )
                }
            }
        }
}

@Composable
fun obsidianOutlineBorder(
    color: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.56f),
    width: Dp = 1.dp
): BorderStroke = remember(color, width) { BorderStroke(width, color) }
