package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressScale
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

@Composable
fun CoachMarkTooltip(
    text: String,
    isVisible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()

    AnimatedVisibility(
        visible = isVisible,
        enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else ObsidianMotion.Sheets.PopupTooltipEnter,
        exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else ObsidianMotion.Sheets.PopupTooltipExit,
        modifier = modifier
    ) {
        Surface(
            shape = ObsidianShapes.Dp12,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
            shadowElevation = if (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.enableShadowElevation) 8.dp else 0.dp,
            modifier = Modifier
                .pressScale(scaleDown = 0.96f, shape = ObsidianShapes.Dp12, onClick = onDismiss)
                .testTag("coach_mark_tooltip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(16.dp)
                )

                Text(
                    text = text,
                    color = appColors.textPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f, fill = false)
                )

                IconButton(
                    onClick = { onDismiss() },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss tip",
                        tint = appColors.textMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}
