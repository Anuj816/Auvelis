package com.anuj.obsidian.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

/**
 * Flat hairline selection chip shared across DSP, visualizer and browser sheets.
 * Neutral surface when idle; accent tint + hairline border when selected.
 */
@Composable
fun ObsidianChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = ObsidianShapes.Dp20,
    fontSize: TextUnit = 11.5.sp,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
    contentPadding: PaddingValues = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
    minWidth: Dp = 48.dp,
    minHeight: Dp = 48.dp,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val colors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()
    val colorScheme = MaterialTheme.colorScheme
    val selectedContainer = remember(colors.primary) { colors.primary.copy(alpha = 0.16f) }
    val unselectedContainer = remember(colorScheme) { colorScheme.surfaceContainerHigh.copy(alpha = 0.48f) }
    val selectedBorder = remember(colors.primary) { colors.primary.copy(alpha = 0.30f) }
    val unselectedBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor

    val containerColor by animateColorAsState(
        targetValue = if (selected) selectedContainer else unselectedContainer,
        animationSpec = colorSpec,
        label = "choice_chip_container"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) selectedBorder else unselectedBorder,
        animationSpec = colorSpec,
        label = "choice_chip_border"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.textPrimary,
        animationSpec = colorSpec,
        label = "choice_chip_text"
    )
    val iconColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.textSecondary,
        animationSpec = colorSpec,
        label = "choice_chip_icon"
    )

    Surface(
        onClick = onClick,
        shape = shape,
        color = containerColor,
        contentColor = iconColor,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier
            .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
            .semantics { this.selected = selected }
            .pressSpring(scaleDown = 0.94f, shape = shape)
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            leadingIcon?.invoke()
            Text(
                text = label,
                color = textColor,
                fontSize = fontSize,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
