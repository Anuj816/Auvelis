package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import kotlin.math.roundToInt
import com.anuj.obsidian.ui.components.mornye.MornyeSlider
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DynamicCanvasSelectorSheet(
    isEnabled: Boolean,
    selectedPresetId: String,
    canvasAlpha: Float,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onAlphaChanged: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            
        onDismissRequest = onDismiss,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = appColors.primary.copy(alpha = 0.2f),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Movie,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Dynamic Canvas Backgrounds",
                            color = appColors.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Animated Dynamic Canvas & Motion Covers",
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }

                MornyeIconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = appColors.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Master Enable Switch
            MornyeSurface(
                shape = ObsidianShapes.Dp16,
                color = if (isEnabled) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer,
                border = if (isEnabled) BorderStroke(1.dp, appColors.primary.copy(alpha = 0.4f)) else obsidianOutlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Enable Dynamic Canvas",
                            color = appColors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Render GPU-accelerated animated audio visual canvases behind player",
                            color = appColors.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                    ObsidianSwitch(
                        checked = isEnabled,
                        onCheckedChange = onToggleEnabled,
                        activeColor = appColors.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Canvas Opacity Slider
            val safeCanvasAlpha = if (canvasAlpha.isFinite()) canvasAlpha.coerceIn(0.15f, 1.0f) else 0.7f
            Text(
                text = "CANVAS OPACITY: ${(safeCanvasAlpha * 100f).roundToInt()}%",
                color = appColors.primary,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            MornyeSlider(
                value = safeCanvasAlpha,
                onValueChange = {
                    if (!isEnabled) onToggleEnabled(true)
                    onAlphaChanged(it)
                },
                valueRange = 0.15f..1.0f,
                colors = SliderDefaults.colors(
                    thumbColor = appColors.primary,
                    activeTrackColor = appColors.primary,
                    inactiveTrackColor = appColors.surfaceBorder
                )
            )

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "CANVAS THEMES & PRESETS",
                color = appColors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = DYNAMIC_CANVAS_PRESETS,
                    key = { it.id },
                    contentType = { "canvas_preset" }
                ) { preset ->
                    val isSelected = selectedPresetId == preset.id
                    MornyeSurface(
                        shape = ObsidianShapes.Dp14,
                        color = if (isSelected) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer,
                        border = if (isSelected) BorderStroke(1.dp, appColors.primary.copy(alpha = 0.5f)) else obsidianOutlineBorder(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (!isEnabled) onToggleEnabled(true)
                                onSelectPreset(preset.id)
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = preset.emoji,
                                fontSize = 22.sp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = preset.name,
                                    color = if (isSelected) appColors.primary else appColors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = preset.description,
                                    color = appColors.textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = appColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
