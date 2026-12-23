package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.ANALOG_X_MODES
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.util.formatFixed
import kotlin.math.abs

private val AGC_STRENGTH_OPTIONS = listOf("Slight", "Moderate", "Aggressive", "Extreme")
private val FIELD_SURROUND_MODES = listOf("Normal", "Extreme")
private val HS_PLUS_LEVELS = listOf(1 to "Light", 2 to "Medium", 3 to "Strong")
private val PROTECTION_LEVELS = listOf("Slight", "Moderate", "Aggressive")

@Composable
internal fun V4aEffectsTab(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val isReducedMotion = isObsidianReducedMotion()
    val colorScheme = MaterialTheme.colorScheme
    val idleCardBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        V4aEffectCard(
            title = "PLAYBACK GAIN CONTROL (AGC)",
            enabled = dspState.isPlaybackGainEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isPlaybackGainEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_agc"
        ) {
            V4aChipRow(
                options = AGC_STRENGTH_OPTIONS,
                selected = dspState.playbackGainStrength,
                onSelect = { mode -> ObsidianDspEngine.updateState { it.copy(playbackGainStrength = mode) } }
            )
            V4aSliderRow(
                label = "MAX GAIN MULTIPLIER",
                valueText = "x${formatFixed(dspState.playbackGainMaxMult, 1)}",
                value = dspState.playbackGainMaxMult.safeIn(1f, 10f, 4f),
                range = 1f..10f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(playbackGainMaxMult = value) } }
            )
            V4aSliderRow(
                label = "MAX OUTPUT CEILING",
                valueText = "${formatFixed(dspState.playbackGainMaxOutputDb, 1)} dB",
                value = dspState.playbackGainMaxOutputDb.safeIn(-12f, 0f, -1f),
                range = -12f..0f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(playbackGainMaxOutputDb = value) } }
            )
        }

        V4aEffectCard(
            title = "FET COMPRESSOR",
            enabled = dspState.isFetCompressorEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isFetCompressorEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_fet"
        ) {
            V4aSliderRow(
                label = "THRESHOLD",
                valueText = "${formatFixed(dspState.fetThresholdDb, 1)} dB",
                value = dspState.fetThresholdDb.safeIn(-60f, 0f, -18f),
                range = -60f..0f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetThresholdDb = value) } }
            )
            V4aSliderRow(
                label = "RATIO",
                valueText = "${formatFixed(dspState.fetRatio, 1)}:1",
                value = dspState.fetRatio.safeIn(1f, 20f, 4f),
                range = 1f..20f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetRatio = value) } }
            )
            V4aSliderRow(
                label = "SOFT KNEE",
                valueText = "${formatFixed(dspState.fetKneeDb, 1)} dB",
                value = dspState.fetKneeDb.safeIn(0f, 12f, 6f),
                range = 0f..12f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetKneeDb = value) } }
            )
            V4aSliderRow(
                label = "ATTACK",
                valueText = "${formatFixed(dspState.fetAttackMs, 1)} ms",
                value = dspState.fetAttackMs.safeIn(0.1f, 100f, 12f),
                range = 0.1f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetAttackMs = value) } }
            )
            V4aSliderRow(
                label = "RELEASE",
                valueText = "${formatFixed(dspState.fetReleaseMs, 0)} ms",
                value = dspState.fetReleaseMs.safeIn(20f, 1000f, 180f),
                range = 20f..1000f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetReleaseMs = value) } }
            )
            V4aSliderRow(
                label = "MAKEUP GAIN",
                valueText = "${if (dspState.fetGainDb >= 0f) "+" else ""}${formatFixed(dspState.fetGainDb, 1)} dB",
                value = dspState.fetGainDb.safeIn(-12f, 12f, 0f),
                range = -12f..12f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fetGainDb = value) } }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("AUTO MAKEUP", color = appColors.textSecondary, fontSize = 11.5.sp)
                ObsidianSwitch(
                    checked = dspState.fetAutoGain,
                    onCheckedChange = { enabled -> ObsidianDspEngine.updateState { it.copy(fetAutoGain = enabled) } },
                    activeColor = appColors.primary
                )
            }
        }

        V4aEffectCard(
            title = "SPECTRUM EXTENSION",
            enabled = dspState.isSpectrumExtensionEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isSpectrumExtensionEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_spectrum"
        ) {
            V4aSliderRow(
                label = "HARMONIC EXCITER LEVEL",
                valueText = "${formatFixed(dspState.spectrumExtensionPercent, 0)} %",
                value = dspState.spectrumExtensionPercent.safeIn(0f, 100f, 50f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(spectrumExtensionPercent = value) } }
            )
        }

        V4aEffectCard(
            title = "FIELD SURROUND IMAGE",
            enabled = dspState.isFieldSurroundEnabled,
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_field_image",
            alwaysShowContent = true
        ) {
            V4aChipRow(
                options = FIELD_SURROUND_MODES,
                selected = dspState.fieldSurroundMode,
                onSelect = { mode -> ObsidianDspEngine.updateState { it.copy(fieldSurroundMode = mode) } }
            )
            V4aSliderRow(
                label = "MID IMAGE FOCUS",
                valueText = "${formatFixed(dspState.fieldMidImagePercent, 0)} %",
                value = dspState.fieldMidImagePercent.safeIn(0f, 100f, 50f),
                range = 0f..100f,
                accent = appColors.secondary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(fieldMidImagePercent = value) } }
            )
        }

        V4aEffectCard(
            title = "DIFFERENTIAL SURROUND",
            enabled = dspState.isDifferentialSurroundEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isDifferentialSurroundEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_diff_surround"
        ) {
            V4aSliderRow(
                label = "REAR DELAY",
                valueText = "${formatFixed(dspState.differentialSurroundDelayMs, 1)} ms",
                value = dspState.differentialSurroundDelayMs.safeIn(5f, 35f, 18f),
                range = 5f..35f,
                accent = appColors.secondary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(differentialSurroundDelayMs = value) } }
            )
            V4aSliderRow(
                label = "REAR LEVEL",
                valueText = "${formatFixed(dspState.differentialSurroundLevelPercent, 0)} %",
                value = dspState.differentialSurroundLevelPercent.safeIn(0f, 100f, 50f),
                range = 0f..100f,
                accent = appColors.secondary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(differentialSurroundLevelPercent = value) } }
            )
        }

        V4aEffectCard(
            title = "HEADPHONE SURROUND+",
            enabled = dspState.isHeadphoneSurroundPlusEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isHeadphoneSurroundPlusEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_hs_plus"
        ) {
            V4aChipRow(
                options = HS_PLUS_LEVELS.map { it.second },
                selected = HS_PLUS_LEVELS.firstOrNull { it.first == dspState.headphoneSurroundPlusLevel }?.second ?: "Medium",
                onSelect = { label ->
                    val level = HS_PLUS_LEVELS.firstOrNull { it.second == label }?.first ?: 2
                    ObsidianDspEngine.updateState { it.copy(headphoneSurroundPlusLevel = level) }
                }
            )
        }

        V4aEffectCard(
            title = "REVERBERATION",
            enabled = dspState.isReverbEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isReverbEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_reverb"
        ) {
            V4aSliderRow(
                label = "ROOM SIZE",
                valueText = "${formatFixed(dspState.reverbRoomSizePercent, 0)} %",
                value = dspState.reverbRoomSizePercent.safeIn(0f, 100f, 45f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(reverbRoomSizePercent = value) } }
            )
            V4aSliderRow(
                label = "SOUND FIELD",
                valueText = "${formatFixed(dspState.reverbSoundFieldPercent, 0)} %",
                value = dspState.reverbSoundFieldPercent.safeIn(0f, 100f, 50f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(reverbSoundFieldPercent = value) } }
            )
            V4aSliderRow(
                label = "DAMPING",
                valueText = "${formatFixed(dspState.reverbDampingPercent, 0)} %",
                value = dspState.reverbDampingPercent.safeIn(0f, 100f, 35f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(reverbDampingPercent = value) } }
            )
            V4aSliderRow(
                label = "WET MIX",
                valueText = "${formatFixed(dspState.reverbWetPercent, 0)} %",
                value = dspState.reverbWetPercent.safeIn(0f, 100f, 18f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(reverbWetPercent = value) } }
            )
            V4aSliderRow(
                label = "DRY MIX",
                valueText = "${formatFixed(dspState.reverbDryPercent, 0)} %",
                value = dspState.reverbDryPercent.safeIn(0f, 100f, 85f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(reverbDryPercent = value) } }
            )
        }

        V4aEffectCard(
            title = "DYNAMIC SYSTEM+ (XBASS / XCLARITY)",
            enabled = dspState.isDynamicSystemEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isDynamicSystemEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_dynamic_x"
        ) {
            V4aSliderRow(
                label = "DYNAMIC XBASS",
                valueText = "${formatFixed(dspState.dynamicSystemXBassPercent, 0)} %",
                value = dspState.dynamicSystemXBassPercent.safeIn(0f, 100f, 0f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(dynamicSystemXBassPercent = value) } }
            )
            V4aSliderRow(
                label = "DYNAMIC XCLARITY",
                valueText = "${formatFixed(dspState.dynamicSystemXClarityPercent, 0)} %",
                value = dspState.dynamicSystemXClarityPercent.safeIn(0f, 100f, 0f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(dynamicSystemXClarityPercent = value) } }
            )
        }

        V4aEffectCard(
            title = "ANALOG-X",
            enabled = dspState.isAnalogXEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isAnalogXEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_analog_x"
        ) {
            V4aChipRow(
                options = ANALOG_X_MODES,
                selected = dspState.analogXMode,
                onSelect = { mode -> ObsidianDspEngine.updateState { it.copy(analogXMode = mode) } }
            )
            V4aSliderRow(
                label = "DRIVE LEVEL",
                valueText = "${formatFixed(dspState.analogXLevelPercent, 0)} %",
                value = dspState.analogXLevelPercent.safeIn(0f, 100f, 40f),
                range = 0f..100f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(analogXLevelPercent = value) } }
            )
            V4aSliderRow(
                label = "TONE",
                valueText = "${if (dspState.analogXTonePercent >= 0f) "+" else ""}${formatFixed(dspState.analogXTonePercent, 0)} %",
                value = dspState.analogXTonePercent.safeIn(-50f, 50f, 0f),
                range = -50f..50f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(analogXTonePercent = value) } }
            )
        }

        V4aEffectCard(
            title = "AUDITORY SYSTEM PROTECTION",
            enabled = dspState.isAuditoryProtectionEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isAuditoryProtectionEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_protection"
        ) {
            V4aChipRow(
                options = PROTECTION_LEVELS,
                selected = dspState.auditoryProtectionLevel,
                onSelect = { mode -> ObsidianDspEngine.updateState { it.copy(auditoryProtectionLevel = mode) } }
            )
        }

        V4aEffectCard(
            title = "SPEAKER OPTIMIZATION",
            enabled = dspState.isSpeakerOptimizationEnabled,
            onToggle = { enabled -> ObsidianDspEngine.updateState { it.copy(isSpeakerOptimizationEnabled = enabled) } },
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_speaker_opt"
        ) {
            Text(
                text = "Phone-speaker bass roll-off with presence and air shaping",
                color = appColors.textSecondary,
                fontSize = 11.5.sp
            )
        }

        V4aEffectCard(
            title = "MASTER OUTPUT GAIN & CHANNEL PAN",
            enabled = abs(dspState.outputGainDb) > 0.05f || abs(dspState.channelPan) > 0.005f,
            appColors = appColors,
            isReducedMotion = isReducedMotion,
            idleBorder = idleCardBorder,
            tag = "dsp_v4a_master_output",
            alwaysShowContent = true
        ) {
            V4aSliderRow(
                label = "OUTPUT GAIN",
                valueText = "${if (dspState.outputGainDb >= 0f) "+" else ""}${formatFixed(dspState.outputGainDb, 1)} dB",
                value = dspState.outputGainDb.safeIn(-12f, 12f, 0f),
                range = -12f..12f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(outputGainDb = value) } }
            )
            V4aSliderRow(
                label = "CHANNEL PAN",
                valueText = when {
                    dspState.channelPan < -0.005f -> "L ${formatFixed(abs(dspState.channelPan) * 100f, 0)} %"
                    dspState.channelPan > 0.005f -> "R ${formatFixed(abs(dspState.channelPan) * 100f, 0)} %"
                    else -> "Center"
                },
                value = dspState.channelPan.safeIn(-1f, 1f, 0f),
                range = -1f..1f,
                accent = appColors.primary,
                trackColor = colorScheme.outlineVariant.copy(alpha = 0.35f),
                labelColor = appColors.textSecondary,
                onChange = { value -> ObsidianDspEngine.updateState { it.copy(channelPan = value) } }
            )
        }
    }
}

@Composable
private fun V4aEffectCard(
    title: String,
    enabled: Boolean,
    appColors: AppThemePalette,
    isReducedMotion: Boolean,
    idleBorder: Color,
    tag: String,
    onToggle: ((Boolean) -> Unit)? = null,
    alwaysShowContent: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val borderColor by animateColorAsState(
        targetValue = if (enabled) appColors.primary.copy(alpha = 0.30f) else idleBorder,
        animationSpec = colorSpec,
        label = "${tag}_border"
    )
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
        ),
        border = BorderStroke(0.75.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = ObsidianShapes.Dp14,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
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
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = title,
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onToggle != null) {
                    ObsidianSwitch(
                        checked = enabled,
                        onCheckedChange = onToggle,
                        activeColor = appColors.primary,
                        modifier = Modifier.testTag("${tag}_switch")
                    )
                }
            }

            if (alwaysShowContent) {
                Column {
                    Spacer(modifier = Modifier.height(10.dp))
                    content()
                }
            } else if (onToggle != null) {
                AnimatedVisibility(
                    visible = enabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun V4aSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    trackColor: Color,
    labelColor: Color,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, color = labelColor, fontSize = 11.5.sp)
            Text(
                text = valueText,
                color = accent,
                fontFamily = ObsidianTheme.monoFont,
                fontWeight = FontWeight.Bold,
                fontSize = 11.5.sp
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = trackColor
            )
        )
    }
}

@Composable
private fun V4aChipRow(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        options.forEach { option ->
            ObsidianChoiceChip(
                label = option,
                selected = selected == option,
                onClick = { onSelect(option) },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
            )
        }
    }
}

private fun Float.safeIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback
