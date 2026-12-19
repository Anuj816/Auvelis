package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.formatFixed
import com.anuj.obsidian.ui.components.mornye.MornyeCard
import com.anuj.obsidian.ui.components.mornye.MornyeSlider
import com.anuj.obsidian.ui.components.mornye.MornyeGlassFilterChip

private val BASS_MODE_OPTIONS = listOf("Natural Bass", "Pure Bass", "Sub-Woofer")

@Composable
internal fun BassAndSpatialTab(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val isLightPrimary = appColors.primary.red * 0.299f + appColors.primary.green * 0.587f + appColors.primary.blue * 0.114f > 0.5f
    val onPrimaryColor = if (isLightPrimary) Color.Black else Color.White
    val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Dynamic Bass Exciter Card
        MornyeCard(
            colors = CardDefaults.cardColors(
                containerColor = if (dspState.isBassEnabled) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer
            ),
            border = if (dspState.isBassEnabled) androidx.compose.foundation.BorderStroke(1.dp, appColors.primary.copy(alpha = 0.35f)) else obsidianOutlineBorder(),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dspState.isBassEnabled) 1.dp else 0.dp),
            shape = ObsidianShapes.Dp14,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Waves,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "DYNAMIC BASS EXCITER",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ObsidianSwitch(
                        checked = dspState.isBassEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isBassEnabled = isEnabled) }
                        },
                        activeColor = appColors.primary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isBassEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("BASS GAIN", color = appColors.textSecondary, fontSize = 12.sp)
                            Text("${if (dspState.bassGainDb >= 0f) "+" else ""}${formatFixed(dspState.bassGainDb, 1)} dB", color = appColors.primary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        MornyeSlider(
                            value = dspState.bassGainDb.let { if (it.isFinite()) it.coerceIn(0f, 18f) else 0f },
                            onValueChange = { gain ->
                                ObsidianDspEngine.updateState { it.copy(bassGainDb = gain) }
                            },
                            valueRange = 0f..18f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.primary,
                                activeTrackColor = appColors.primary,
                                inactiveTrackColor = appColors.surfaceBorder.copy(alpha = 0.7f)
                            )
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Text("BASS MODE", color = appColors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BASS_MODE_OPTIONS.forEach { mode ->
                                val isSelected = dspState.bassMode == mode
                                MornyeGlassFilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        ObsidianDspEngine.updateState { it.copy(bassMode = mode) }
                                    },
                                    label = { Text(mode, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = appColors.primary,
                                        selectedLabelColor = onPrimaryColor,
                                        containerColor = appColors.surfaceElevated,
                                        labelColor = appColors.textSecondary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Virtualizer & Haas Stereo Expander Card
        MornyeCard(
            colors = CardDefaults.cardColors(
                containerColor = if (dspState.isFieldSurroundEnabled) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer
            ),
            border = if (dspState.isFieldSurroundEnabled) androidx.compose.foundation.BorderStroke(1.dp, appColors.secondary.copy(alpha = 0.35f)) else obsidianOutlineBorder(),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dspState.isFieldSurroundEnabled) 1.dp else 0.dp),
            shape = ObsidianShapes.Dp14,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.SurroundSound,
                            contentDescription = null,
                            tint = appColors.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "VIRTUALIZER & HAAS SURROUND",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ObsidianSwitch(
                        checked = dspState.isFieldSurroundEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isFieldSurroundEnabled = isEnabled) }
                        },
                        activeColor = appColors.secondary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isFieldSurroundEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("SURROUND SOUNDSTAGE WIDTH", color = appColors.textSecondary, fontSize = 12.sp)
                            Text("${formatFixed(dspState.surroundWidthPercent, 0)} %", color = appColors.secondary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        MornyeSlider(
                            value = dspState.surroundWidthPercent.let { if (it.isFinite()) it.coerceIn(50f, 200f) else 100f },
                            onValueChange = { width ->
                                ObsidianDspEngine.updateState { it.copy(surroundWidthPercent = width) }
                            },
                            valueRange = 50f..200f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.secondary,
                                activeTrackColor = appColors.secondary,
                                inactiveTrackColor = appColors.surfaceBorder.copy(alpha = 0.7f)
                            )
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("HAAS DIFFERENTIAL DELAY", color = appColors.textSecondary, fontSize = 12.sp)
                            Text("${formatFixed(dspState.haasDelayMs, 1)} ms", color = appColors.secondary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        MornyeSlider(
                            value = dspState.haasDelayMs.let { if (it.isFinite()) it.coerceIn(5f, 35f) else 12f },
                            onValueChange = { delay ->
                                ObsidianDspEngine.updateState { it.copy(haasDelayMs = delay) }
                            },
                            valueRange = 5f..35f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.secondary,
                                activeTrackColor = appColors.secondary,
                                inactiveTrackColor = appColors.surfaceBorder.copy(alpha = 0.7f)
                            )
                        )
                    }
                }
            }
        }

        // Clarity Transient Enhancer Card
        MornyeCard(
            colors = CardDefaults.cardColors(
                containerColor = if (dspState.isClarityEnabled) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer
            ),
            border = if (dspState.isClarityEnabled) androidx.compose.foundation.BorderStroke(1.dp, appColors.primary.copy(alpha = 0.35f)) else obsidianOutlineBorder(),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dspState.isClarityEnabled) 1.dp else 0.dp),
            shape = ObsidianShapes.Dp14,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "AUVELIS TRANSIENT CLARITY (X-HiFi)",
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    ObsidianSwitch(
                        checked = dspState.isClarityEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isClarityEnabled = isEnabled) }
                        },
                        activeColor = appColors.primary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isClarityEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("CLARITY BOOST", color = appColors.textSecondary, fontSize = 12.sp)
                            Text("${if (dspState.clarityGainDb >= 0f) "+" else ""}${formatFixed(dspState.clarityGainDb, 1)} dB", color = appColors.primary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        MornyeSlider(
                            value = dspState.clarityGainDb.let { if (it.isFinite()) it.coerceIn(0f, 14f) else 0f },
                            onValueChange = { gain ->
                                ObsidianDspEngine.updateState { it.copy(clarityGainDb = gain) }
                            },
                            valueRange = 0f..14f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.primary,
                                activeTrackColor = appColors.primary,
                                inactiveTrackColor = appColors.surfaceBorder.copy(alpha = 0.7f)
                            )
                        )
                    }
                }
            }
        }
    }
}
