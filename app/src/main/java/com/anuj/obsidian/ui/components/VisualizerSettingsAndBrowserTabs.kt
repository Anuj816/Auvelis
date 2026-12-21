package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.visualizer.CustomMilkdropBrowserSheet
import com.anuj.obsidian.ui.visualizer.CustomPresetLoaderService
import com.anuj.obsidian.ui.visualizer.VisualizerCategory
import com.anuj.obsidian.ui.visualizer.VisualizerFadeControls
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.ui.visualizer.VisualizerPreset
import com.anuj.obsidian.util.formatFixed

private val VisualizerCycleOptions = listOf(
    "off" to "Off",
    "seq_10" to "Seq 10s",
    "seq_20" to "Seq 20s",
    "seq_30" to "Seq 30s",
    "seq_60" to "Seq 60s",
    "shuf_10" to "Shuffle 10s",
    "shuf_20" to "Shuffle 20s",
    "shuf_30" to "Shuffle 30s",
    "energy_match" to "Energy Match",
    "random_wild" to "Wild Dynamic"
)

private val VisualizerColorOptions = listOf(
    "ORIGINAL" to "Original (Bespoke)",
    "APP_THEME" to "App Theme",
    "CUSTOM" to "Custom"
)

@Composable
internal fun VisualizerCustomBrowserTab(
    onSelectPreset: (VisualizerPreset) -> Unit,
    onNavigateBackToMilkdrop: () -> Unit
) {
    val context = LocalContext.current
    val loaderService = remember { CustomPresetLoaderService.getInstance(context) }
    LaunchedEffect(Unit) {
        loaderService.initialize()
    }
    CustomMilkdropBrowserSheet(
        loaderService = loaderService,
        onPresetSelected = { parsed ->
            VisualizerLibrary.registerCustomPresets(listOf(parsed))
            val resolvedPreset = VisualizerLibrary.getPresetById(parsed.preset.id)
            val visualizerPreset = if (resolvedPreset.id == parsed.preset.id) {
                resolvedPreset
            } else {
                VisualizerPreset(
                    id = parsed.preset.id,
                    name = parsed.name,
                    category = VisualizerCategory.OBSIDIAN_MILKDROP,
                    description = if (parsed.description.isNotEmpty()) "${parsed.description} by ${parsed.author}" else "by ${parsed.author}",
                    primaryColor = parsed.preset.primaryColor,
                    secondaryColor = parsed.preset.secondaryColor,
                    accentColor = parsed.preset.accentColor
                )
            }

            Log.d("VisualizerSelectorSheet", "User selected custom preset: ${parsed.name} (ID: ${parsed.preset.id})")
            onSelectPreset(visualizerPreset)
            Toast.makeText(context, "Activated preset: ${parsed.name}", Toast.LENGTH_SHORT).show()
        },
        onDismiss = onNavigateBackToMilkdrop,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
internal fun VisualizerSettingsTab(
    selectedPresetId: Int,
    isBackgroundVisualizerEnabled: Boolean,
    visualizerAlpha: Float,
    visualizerCycleMode: String,
    visualizerColorMode: String,
    showLiveTuning: Boolean,
    onToggleLiveTuning: () -> Unit,
    customSensitivity: Float,
    onCustomSensitivityChange: (Float) -> Unit,
    customSpeed: Float,
    onCustomSpeedChange: (Float) -> Unit,
    customBeatResponse: Float,
    onCustomBeatResponseChange: (Float) -> Unit,
    onSelectPreset: (VisualizerPreset) -> Unit,
    onToggleBackgroundVisualizer: (Boolean) -> Unit,
    onAlphaChanged: (Float) -> Unit,
    onCycleModeChanged: (String) -> Unit,
    onColorModeChanged: (String) -> Unit,
    onOpenFullscreenVisualizer: (() -> Unit)?,
    onDismiss: () -> Unit,
    appColors: AppThemePalette
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (onOpenFullscreenVisualizer != null) {
            item(key = "viz_settings_fullscreen_btn", contentType = "action_button") {
                Button(
                    onClick = {
                        onDismiss()
                        onOpenFullscreenVisualizer()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("visualizer_settings_open_fullscreen_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Open Full-Screen Visualizer",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }

        item(key = "viz_settings_fade_controls", contentType = "fade_controls") {
            val playerManager = ObsidianApplication.playerManager
            val repo = ObsidianApplication.repository
            val fadeController = remember { playerManager.getVisualizerFadeController() }
            var opacity by remember { mutableFloatStateOf(fadeController.getFadeOpacity()) }
            var fadeMode by remember { mutableStateOf(fadeController.getFadeMode()) }

            VisualizerFadeControls(
                currentFadeOpacity = opacity,
                onFadeOpacityChanged = { newOpacity ->
                    opacity = newOpacity
                    playerManager.setVisualizerFadeOpacity(newOpacity)
                    repo.saveVisualizerFadeOpacity(newOpacity)
                },
                currentFadeMode = fadeMode,
                onFadeModeChanged = { newMode ->
                    fadeMode = newMode
                    playerManager.setVisualizerFadeMode(newMode)
                    repo.saveVisualizerFadeMode(newMode)
                }
            )
        }

        item(key = "viz_settings_autocycle", contentType = "autocycle_card") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                shape = ObsidianShapes.Dp16,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                        Text("Auto-Cycle Visualizer Animations", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(
                            items = VisualizerCycleOptions,
                            key = { it.first },
                            contentType = { "visualizer_cycle_option" }
                        ) { (key, label) ->
                            val isSelected = visualizerCycleMode == key
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    onCycleModeChanged(key)
                                    if (key != "off") {
                                        val nextMilk = if (key == "energy_match") {
                                            VisualizerLibrary.generatePresetForEnergy(isHighEnergy = true, excludeId = selectedPresetId)
                                        } else if (key.startsWith("seq_")) {
                                            VisualizerLibrary.getNextMilkdropPreset(selectedPresetId)
                                        } else {
                                            VisualizerLibrary.generateRandomMilkdropPreset(excludeId = selectedPresetId)
                                        }
                                        onSelectPreset(nextMilk)
                                    }
                                },
                                label = { Text(label, fontSize = 11.5.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = appColors.primary,
                                    selectedLabelColor = appColors.onPrimary,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                    labelColor = appColors.textSecondary
                                )
                            )
                        }
                    }
                }
            }
        }

        item(key = "viz_settings_colors", contentType = "colors_card") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                shape = ObsidianShapes.Dp16,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Palette, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                        Text("Visualizer Colors", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        VisualizerColorOptions.forEach { (key, label) ->
                            val isSelected = visualizerColorMode.equals(key, ignoreCase = true)
                            FilterChip(
                                selected = isSelected,
                                onClick = { onColorModeChanged(key) },
                                label = { Text(label, fontSize = 11.5.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = appColors.primary,
                                    selectedLabelColor = appColors.onPrimary,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                    labelColor = appColors.textSecondary
                                )
                            )
                        }
                    }
                }
            }
        }

        item(key = "viz_settings_bg_toggle", contentType = "bg_visualizer_card") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                shape = ObsidianShapes.Dp16,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = if (isBackgroundVisualizerEnabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = null,
                                tint = if (isBackgroundVisualizerEnabled) appColors.primary else appColors.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Full Screen Background Visualizer",
                                color = appColors.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Button(
                            onClick = { onToggleBackgroundVisualizer(!isBackgroundVisualizerEnabled) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isBackgroundVisualizerEnabled) appColors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                contentColor = if (isBackgroundVisualizerEnabled) appColors.onPrimary else appColors.textSecondary
                            ),
                            shape = ObsidianShapes.Dp8,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (isBackgroundVisualizerEnabled) "ON" else "OFF",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (isBackgroundVisualizerEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Intensity:", color = appColors.textSecondary, fontSize = 11.5.sp)
                            Slider(
                                value = visualizerAlpha.coerceIn(0f, 1f),
                                onValueChange = onAlphaChanged,
                                valueRange = 0f..1.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = appColors.primary,
                                    activeTrackColor = appColors.primary,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${(visualizerAlpha * 100).toInt()}%",
                                color = appColors.primary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleLiveTuning),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Live Engine Tuning & Response",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = if (showLiveTuning) "Hide ▲" else "Customize ▼",
                            color = appColors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    AnimatedVisibility(
                        visible = showLiveTuning,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Sensitivity", fontSize = 11.sp, color = appColors.textSecondary, modifier = Modifier.width(75.dp))
                                Slider(
                                    value = customSensitivity.let { if (it.isFinite()) it.coerceIn(0.5f, 2.0f) else 1.0f },
                                    onValueChange = {
                                        onCustomSensitivityChange(it)
                                        val cur = VisualizerLibrary.getPresetById(selectedPresetId)
                                        onSelectPreset(cur.copy(sensitivity = it))
                                    },
                                    valueRange = 0.5f..2.0f,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${formatFixed(customSensitivity, 1)}x", fontSize = 11.sp, color = appColors.primary, fontWeight = FontWeight.Bold)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Dynamics", fontSize = 11.sp, color = appColors.textSecondary, modifier = Modifier.width(75.dp))
                                Slider(
                                    value = customSpeed.let { if (it.isFinite()) it.coerceIn(0.4f, 2.5f) else 1.0f },
                                    onValueChange = {
                                        onCustomSpeedChange(it)
                                        val cur = VisualizerLibrary.getPresetById(selectedPresetId)
                                        onSelectPreset(cur.copy(motionSpeed = it))
                                    },
                                    valueRange = 0.4f..2.5f,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${formatFixed(customSpeed, 1)}x", fontSize = 11.sp, color = appColors.primary, fontWeight = FontWeight.Bold)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Bass Beat", fontSize = 11.sp, color = appColors.textSecondary, modifier = Modifier.width(75.dp))
                                Slider(
                                    value = customBeatResponse.let { if (it.isFinite()) it.coerceIn(0.5f, 2.5f) else 1.0f },
                                    onValueChange = {
                                        onCustomBeatResponseChange(it)
                                        val cur = VisualizerLibrary.getPresetById(selectedPresetId)
                                        onSelectPreset(cur.copy(beatResponse = it))
                                    },
                                    valueRange = 0.5f..2.5f,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${formatFixed(customBeatResponse, 1)}x", fontSize = 11.sp, color = appColors.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
