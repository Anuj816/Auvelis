package com.anuj.obsidian.ui.visualizer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import com.anuj.obsidian.ui.components.ObsidianSwitch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor

private val VISUALIZER_FADE_OPACITY_PRESETS = listOf(
    "Off" to 0f,
    "20%" to 0.2f,
    "50%" to 0.5f,
    "75%" to 0.75f,
    "Full" to 1f
)

@Composable
fun VisualizerFadeControls(
    currentFadeOpacity: Float,
    onFadeOpacityChanged: (Float) -> Unit,
    currentFadeMode: VisualizerFadeController.FadeMode,
    onFadeModeChanged: (VisualizerFadeController.FadeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val onPrimary = computeContrastOnColor(appColors.primary)
    val isFadeEnabled = currentFadeMode != VisualizerFadeController.FadeMode.DISABLED
    var lastActiveMode by remember {
        mutableStateOf(
            if (currentFadeMode != VisualizerFadeController.FadeMode.DISABLED) {
                currentFadeMode
            } else {
                VisualizerFadeController.FadeMode.LIGHT_FADE
            }
        )
    }
    if (currentFadeMode != VisualizerFadeController.FadeMode.DISABLED && lastActiveMode != currentFadeMode) {
        lastActiveMode = currentFadeMode
    }

    Column(
        modifier = modifier
            .fillMaxWidth().clip(ObsidianShapes.Dp18)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp18)
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "Visualization Fade",
                    style = MaterialTheme.typography.titleMedium,
                    color = appColors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = if (isFadeEnabled) {
                        "Active (${currentFadeMode.name.replace('_', ' ')}) — modulates visualizer opacity"
                    } else {
                        "Off by default — visualizer stays at steady full brightness"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
            ObsidianSwitch(
                checked = isFadeEnabled,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        onFadeModeChanged(lastActiveMode)
                        if (currentFadeOpacity <= 0.05f) {
                            onFadeOpacityChanged(1.0f)
                        }
                    } else {
                        onFadeModeChanged(VisualizerFadeController.FadeMode.DISABLED)
                    }
                },
                activeColor = appColors.primary,
                modifier = Modifier.testTag("switch_visualizer_fade_enabled")
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FadeModeButton(
                label = "Off — No Visualization Fade",
                mode = VisualizerFadeController.FadeMode.DISABLED,
                isSelected = currentFadeMode == VisualizerFadeController.FadeMode.DISABLED,
                onClick = { onFadeModeChanged(VisualizerFadeController.FadeMode.DISABLED) },
                appColors = appColors,
                onPrimary = onPrimary
            )

            FadeModeButton(
                label = "Light Audio Fade",
                mode = VisualizerFadeController.FadeMode.LIGHT_FADE,
                isSelected = currentFadeMode == VisualizerFadeController.FadeMode.LIGHT_FADE,
                onClick = {
                    lastActiveMode = VisualizerFadeController.FadeMode.LIGHT_FADE
                    onFadeModeChanged(VisualizerFadeController.FadeMode.LIGHT_FADE)
                },
                appColors = appColors,
                onPrimary = onPrimary
            )

            FadeModeButton(
                label = "Pulse on Beat",
                mode = VisualizerFadeController.FadeMode.PULSE_ON_BEAT,
                isSelected = currentFadeMode == VisualizerFadeController.FadeMode.PULSE_ON_BEAT,
                onClick = {
                    lastActiveMode = VisualizerFadeController.FadeMode.PULSE_ON_BEAT
                    onFadeModeChanged(VisualizerFadeController.FadeMode.PULSE_ON_BEAT)
                },
                appColors = appColors,
                onPrimary = onPrimary
            )

            FadeModeButton(
                label = "Breathing Cycle",
                mode = VisualizerFadeController.FadeMode.BREATH,
                isSelected = currentFadeMode == VisualizerFadeController.FadeMode.BREATH,
                onClick = {
                    lastActiveMode = VisualizerFadeController.FadeMode.BREATH
                    onFadeModeChanged(VisualizerFadeController.FadeMode.BREATH)
                },
                appColors = appColors,
                onPrimary = onPrimary
            )

            FadeModeButton(
                label = "Fade on Silence",
                mode = VisualizerFadeController.FadeMode.SILENCE_FADE,
                isSelected = currentFadeMode == VisualizerFadeController.FadeMode.SILENCE_FADE,
                onClick = {
                    lastActiveMode = VisualizerFadeController.FadeMode.SILENCE_FADE
                    onFadeModeChanged(VisualizerFadeController.FadeMode.SILENCE_FADE)
                },
                appColors = appColors,
                onPrimary = onPrimary
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Visualizer Master Opacity",
            style = MaterialTheme.typography.labelSmall,
            color = appColors.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Slider(
                value = currentFadeOpacity.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f },
                onValueChange = onFadeOpacityChanged,
                modifier = Modifier
                    .weight(1f)
                    .testTag("visualizer_fade_opacity_slider"),
                valueRange = 0f..1f,
                steps = 20,
                colors = SliderDefaults.colors(
                    thumbColor = appColors.primary,
                    activeTrackColor = appColors.primary.copy(alpha = 0.85f),
                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            )

            Text(
                text = "${(currentFadeOpacity * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.width(44.dp),
                textAlign = TextAlign.End,
                color = appColors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VISUALIZER_FADE_OPACITY_PRESETS.forEach { (label, opacity) ->
                val isSelected = kotlin.math.abs(currentFadeOpacity - opacity) < 0.05f
                Button(
                    onClick = { onFadeOpacityChanged(opacity) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visualizer_fade_preset_${label.lowercase()}"),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isSelected) appColors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
                    )
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) onPrimary else appColors.textPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun FadeModeButton(
    label: String,
    mode: VisualizerFadeController.FadeMode,
    isSelected: Boolean,
    onClick: () -> Unit,
    appColors: AppThemePalette,
    onPrimary: androidx.compose.ui.graphics.Color
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("visualizer_fade_mode_${mode.name.lowercase()}"),
        shape = ObsidianShapes.Dp12,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSelected) appColors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) onPrimary else appColors.textPrimary
        )
    }
}

