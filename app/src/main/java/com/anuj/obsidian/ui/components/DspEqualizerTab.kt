package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.OBSIDIAN_DSP_PRESETS
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.util.formatSignedFixed

private val FREQ_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
private val FREQ_LABELS_15 = listOf("25", "40", "63", "100", "160", "250", "400", "630", "1k", "1.6k", "2.5k", "4k", "6.3k", "10k", "16k")
private val FREQ_LABELS_25 = listOf("20", "28", "40", "56", "80", "112", "160", "224", "315", "450", "630", "900", "1.2k", "1.8k", "2.5k", "3.5k", "5k", "7.1k", "10k", "12.5k", "14k", "16k", "18k", "20k", "22k")
private val FREQ_LABELS_31 = listOf("20", "25", "31.5", "40", "50", "63", "80", "100", "125", "160", "200", "250", "315", "400", "500", "630", "800", "1k", "1.25k", "1.6k", "2k", "2.5k", "3.15k", "4k", "5k", "6.3k", "8k", "10k", "12.5k", "16k", "20k")
private val EQ_BAND_MODE_OPTIONS = listOf(10, 15, 25, 31)

@Composable
internal fun EqualizerAndPresetsTab(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val isLightPrimary = appColors.primary.red * 0.299f + appColors.primary.green * 0.587f + appColors.primary.blue * 0.114f > 0.5f
    val onPrimaryColor = if (isLightPrimary) Color.Black else Color.White

    Column(modifier = Modifier.fillMaxWidth()) {
        // Android System Hardware Media Volume Controller with Rotary Dial
        AndroidSystemVolumeController(
            appColors = appColors,
            showRotaryDial = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Presets Header & Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AUDIOPHILE PRESETS",
                color = appColors.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            TextButton(
                onClick = {
                    ObsidianDspEngine.updateState {
                        it.copy(
                            eqGains = List(it.eqBandMode.coerceAtLeast(10)) { 0f },
                            preampGainDb = 0f
                        )
                    }
                },
                modifier = Modifier.testTag("dsp_eq_reset_flat")
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = "Reset Equalizer Flat",
                    tint = appColors.textMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset Flat", color = appColors.textMuted, fontSize = 12.sp)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OBSIDIAN_DSP_PRESETS.forEach { preset ->
                val isSelected = dspState.eqGains == preset.eqGains
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        ObsidianDspEngine.updateState { current ->
                            current.copy(
                                eqGains = preset.eqGains,
                                bassGainDb = preset.bassGainDb,
                                isBassEnabled = preset.isBassEnabled,
                                bassMode = preset.bassMode,
                                clarityGainDb = preset.clarityGainDb,
                                isClarityEnabled = preset.isClarityEnabled,
                                isFieldSurroundEnabled = preset.isFieldSurroundEnabled,
                                surroundWidthPercent = preset.surroundWidthPercent,
                                isConvolverEnabled = preset.isConvolverEnabled,
                                selectedImpulseId = preset.selectedImpulseId,
                                convolverWetPercent = preset.convolverWetPercent
                            )
                        }
                    },
                    label = { Text(preset.name, fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = appColors.primary,
                        selectedLabelColor = onPrimaryColor,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        labelColor = appColors.textPrimary
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        borderWidth = 0.75.dp
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Preamp Gain Slider
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            shape = ObsidianShapes.Dp14,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("PREAMP MASTER GAIN", color = appColors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "${formatSignedFixed(dspState.preampGainDb, 1, includePlusOnZero = true)} dB",
                        color = appColors.primary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = dspState.preampGainDb.let { if (it.isFinite()) it.coerceIn(-12f, 12f) else 0f },
                    onValueChange = { gain ->
                        ObsidianDspEngine.updateState { it.copy(preampGainDb = gain) }
                    },
                    valueRange = -12f..12f,
                    colors = SliderDefaults.colors(
                        thumbColor = appColors.primary,
                        activeTrackColor = appColors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Multi-Band Graphic Equalizer Sliders
        Card(
            colors = CardDefaults.cardColors(containerColor = if (dspState.isMasterEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            shape = ObsidianShapes.Dp14,
            border = BorderStroke(0.75.dp, if (dspState.isMasterEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${dspState.eqBandMode}-BAND PARAMETRIC GRAPHIC EQ",
                        color = appColors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EQ_BAND_MODE_OPTIONS.forEach { count ->
                            val isSelected = dspState.eqBandMode == count
                            Surface(
                                onClick = {
                                    ObsidianDspEngine.updateState { state ->
                                        val newGains = MutableList(count) { idx ->
                                            state.eqGains.getOrElse(idx) { 0f }
                                        }
                                        state.copy(eqBandMode = count, eqGains = newGains)
                                    }
                                },
                                shape = ObsidianShapes.Dp8,
                                color = if (isSelected) appColors.primary else Color.Transparent,
                                contentColor = if (isSelected) onPrimaryColor else appColors.textSecondary,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 36.dp, minHeight = 32.dp)
                                    .then(
                                        if (isSelected) Modifier
                                        else Modifier
                                            .clip(ObsidianShapes.Dp8)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f))
                                            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp8)
                                    )
                                    .testTag("dsp_band_mode_$count")
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${count}B",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val freqs = when (dspState.eqBandMode) {
                    15 -> FREQ_LABELS_15
                    25 -> FREQ_LABELS_25
                    31 -> FREQ_LABELS_31
                    else -> FREQ_LABELS
                }

                val numBands = dspState.eqBandMode
                val gains = dspState.eqGains

                for (i in 0 until numBands) {
                    val gain = gains.getOrElse(i) { 0f }
                    val freqLabel = (freqs.getOrElse(i) { "$i" }) + " Hz"

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = freqLabel,
                            color = appColors.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(62.dp)
                        )

                        Slider(
                            value = gain.let { if (it.isFinite()) it.coerceIn(-15f, 15f) else 0f },
                            onValueChange = { newVal ->
                                val updated = MutableList(maxOf(numBands, gains.size)) { idx ->
                                    gains.getOrElse(idx) { 0f }
                                }
                                updated[i] = newVal
                                ObsidianDspEngine.updateState { it.copy(eqGains = updated) }
                            },
                            valueRange = -15f..15f,
                            colors = SliderDefaults.colors(
                                thumbColor = if (gain > 0f) appColors.primary else if (gain < 0f) appColors.secondary else appColors.textMuted,
                                activeTrackColor = if (gain >= 0f) appColors.primary else appColors.secondary,
                                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier.weight(1f)
                        )

                        Text(
                            text = "${formatSignedFixed(gain, 1, includePlusOnZero = true)} dB",
                            color = if (gain > 0f) appColors.primary else if (gain < 0f) appColors.secondary else appColors.textMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(58.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        ParametricEqSection(dspState = dspState, appColors = appColors)
    }
}
