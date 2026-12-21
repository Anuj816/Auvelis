package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class SpeedPitchVibePreset(
    val label: String,
    val subtitle: String,
    val speed: Float,
    val pitch: Float
)

private val SpeedHandleShape = ObsidianShapes.Dp3
private val SpeedChipShape = ObsidianShapes.Dp8
private val SpeedResetShape = ObsidianShapes.Dp10
private val SpeedBadgeShape = ObsidianShapes.Dp12
private val SPEED_VIBE_PRESETS = listOf(
    SpeedPitchVibePreset("Slowed & Deep", "0.85x / 0.85x", 0.85f, 0.85f),
    SpeedPitchVibePreset("Nightcore", "1.25x / 1.20x", 1.25f, 1.20f),
    SpeedPitchVibePreset("Study Flow", "1.15x / 1.00x", 1.15f, 1.00f),
    SpeedPitchVibePreset("Podcast", "1.50x / 1.00x", 1.50f, 1.00f)
)
private val SPEED_RATE_PRESETS = listOf(
    0.5f to "0.5x",
    0.75f to "0.75x",
    0.85f to "0.85x",
    1.0f to "1.0x (Normal)",
    1.15f to "1.15x",
    1.25f to "1.25x",
    1.5f to "1.5x",
    1.75f to "1.75x",
    2.0f to "2.0x"
)

private fun formatFactor2f(factor: Float): String {
    val safe = if (factor.isFinite()) factor.coerceAtLeast(0f) else 1.0f
    val hundredths = (safe * 100f).roundToInt()
    val frac = hundredths % 100
    return "${hundredths / 100}.${frac / 10}${frac % 10}x"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SpeedControlSheet(
    currentSpeed: Float,
    onSpeedChange: (Float) -> Unit,
    onDismiss: () -> Unit,
    currentPitch: Float = 1.0f,
    onPitchChange: (Float) -> Unit = {}
) {
    val appColors = ObsidianTheme.colors
    val haptic = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val safeSpeed = if (currentSpeed.isFinite()) currentSpeed.coerceIn(0.5f, 2.5f) else 1.0f
    val safePitch = if (currentPitch.isFinite()) currentPitch.coerceIn(0.5f, 2.0f) else 1.0f
    val vibePresets = SPEED_VIBE_PRESETS
    val presets = SPEED_RATE_PRESETS
    val isModified = safeSpeed != 1.0f || safePitch != 1.0f

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        contentColor = appColors.textPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.5.dp)
                    .clip(SpeedHandleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = appColors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = "Playback Speed & Pitch",
                                tint = appColors.primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Speed & Pitch",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.3).sp
                        )
                        Text(
                            text = "Independent time-stretch & harmonic pitch shifter",
                            color = appColors.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("speed_sheet_close")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = appColors.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Speed & Pitch Display Badges & Reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val speedActive = safeSpeed != 1.0f
                    val pitchActive = safePitch != 1.0f
                    Surface(
                        shape = SpeedBadgeShape,
                        color = if (speedActive) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        border = BorderStroke(
                            0.75.dp,
                            if (speedActive) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "SPEED",
                                color = appColors.textSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                            Text(
                                text = formatFactor2f(currentSpeed),
                                color = if (speedActive) appColors.primary else appColors.textPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Surface(
                        shape = SpeedBadgeShape,
                        color = if (pitchActive) appColors.secondary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        border = BorderStroke(
                            0.75.dp,
                            if (pitchActive) appColors.secondary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "PITCH",
                                color = appColors.textSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                            Text(
                                text = formatFactor2f(currentPitch),
                                color = if (pitchActive) appColors.secondary else appColors.textPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                // Reset Button
                Surface(
                    shape = SpeedResetShape,
                    color = if (isModified) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                    border = BorderStroke(
                        0.75.dp,
                        if (isModified) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .pressSpring(scaleDown = 0.94f, shape = SpeedResetShape)
                        .clickable {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            onSpeedChange(1.0f)
                            onPitchChange(1.0f)
                        }
                        .testTag("speed_pitch_reset")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = "Reset Speed and Pitch",
                            tint = if (isModified) appColors.primary else appColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Reset 1.0x",
                            color = if (isModified) appColors.primary else appColors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Continuous Speed Slider with 0.05 step resolution
            Column(modifier = Modifier.fillMaxWidth()) {
                Slider(
                    value = safeSpeed,
                    onValueChange = { rawVal ->
                        val rounded = (rawVal * 20f).roundToInt() / 20f
                        onSpeedChange(rounded.coerceIn(0.5f, 2.5f))
                    },
                    valueRange = 0.5f..2.5f,
                    colors = SliderDefaults.colors(
                        thumbColor = appColors.primary,
                        activeTrackColor = appColors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("speed_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "0.50x (Slow)",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "1.00x",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "2.50x (Fast)",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Independent Obsidian Pitch Shifter Slider
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HARMONIC PITCH",
                        color = appColors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = formatFactor2f(currentPitch),
                        color = appColors.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Slider(
                    value = safePitch,
                    onValueChange = { rawVal ->
                        val rounded = (rawVal * 20f).roundToInt() / 20f
                        onPitchChange(rounded.coerceIn(0.5f, 2.0f))
                    },
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = appColors.secondary,
                        activeTrackColor = appColors.secondary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pitch_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "0.50x (-1 Oct)",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "1.00x (Original)",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "2.00x (+1 Oct)",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "ONE-TAP VIBE PRESETS",
                color = appColors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.05.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                vibePresets.forEach { preset ->
                    val isVibeActive = abs(safeSpeed - preset.speed) < 0.02f && abs(safePitch - preset.pitch) < 0.02f
                    Surface(
                        shape = SpeedBadgeShape,
                        color = if (isVibeActive) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        border = BorderStroke(
                            0.75.dp,
                            if (isVibeActive) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .pressSpring(scaleDown = 0.94f, shape = SpeedBadgeShape)
                            .clickable {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                onSpeedChange(preset.speed)
                                onPitchChange(preset.pitch)
                            }
                            .testTag("vibe_preset_${preset.label.lowercase(Locale.ROOT).replace(' ', '_')}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = preset.label,
                                color = if (isVibeActive) appColors.primary else appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = preset.subtitle,
                                color = appColors.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "PRESET SPEED SELECTOR",
                color = appColors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.05.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Prebuilt Presets Chips FlowRow
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                presets.forEach { (speedVal, label) ->
                    val isSelected = (currentSpeed * 100).roundToInt() == (speedVal * 100).roundToInt()
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            onSpeedChange(speedVal)
                        },
                        label = {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = appColors.primary.copy(alpha = 0.16f),
                            selectedLabelColor = appColors.primary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            labelColor = appColors.textPrimary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            selectedBorderColor = appColors.primary.copy(alpha = 0.30f),
                            borderWidth = 0.75.dp
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .pressSpring(scaleDown = 0.94f, shape = SpeedChipShape)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
