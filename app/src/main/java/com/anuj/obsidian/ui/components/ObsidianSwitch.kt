package com.anuj.obsidian.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlin.math.roundToInt

/**
 * Custom Premium Pill Toggle for Obsidian.
 * Features a wide rounded pill-shaped track, rich green active background when ON,
 * dark neutral track when OFF, and a smooth sliding white thumb with full accessibility semantics.
 */
@Composable
fun ObsidianSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = Color(0xFF34C759), // Rich active green matching reference
    uncheckedTrackColor: Color? = null
) {
    val haptic = LocalHapticFeedback.current
    val colorScheme = MaterialTheme.colorScheme
    val reducedMotion = isObsidianReducedMotion()

    val resolvedUncheckedTrack = uncheckedTrackColor ?: colorScheme.outlineVariant.copy(alpha = 0.35f)
    val targetTrackColor = (if (checked) activeColor else resolvedUncheckedTrack).let { color ->
        if (enabled) color else color.copy(alpha = 0.4f)
    }
    val trackColor by animateColorAsState(
        targetValue = targetTrackColor,
        animationSpec = if (reducedMotion) snap<Color>() else MotionSpec.SpringColor,
        label = "pill_toggle_track"
    )

    val thumbProgress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reducedMotion) {
            tween(0)
        } else {
            spring(
                dampingRatio = 0.82f,
                stiffness = 380f
            )
        },
        label = "pill_toggle_progress"
    )

    val trackWidth = 52.dp
    val trackHeight = 30.dp
    val thumbSize = 24.dp
    val trackPadding = 3.dp

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
            .semantics {
                stateDescription = if (checked) "On" else "Off"
            }
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onValueChange = { next ->
                    if (enabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCheckedChange(next)
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = trackWidth, height = trackHeight)
                .clip(ObsidianShapes.Dp15)
                .background(trackColor)
                .padding(trackPadding),
            contentAlignment = Alignment.CenterStart
        ) {
            val maxOffsetPx = with(LocalDensity.current) {
                (trackWidth - trackPadding * 2 - thumbSize).toPx()
            }
            val currentOffsetPx = maxOffsetPx * thumbProgress

            Box(
                modifier = Modifier
                    .size(thumbSize)
                    .offset { IntOffset(currentOffsetPx.roundToInt(), 0) }
                    .clip(CircleShape)
                    .background(
                        if (enabled) Color.White else Color.White.copy(alpha = 0.6f)
                    )
            )
        }
    }
}
