package com.anuj.obsidian.ui.components

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.dsp.AutoEqParser
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private fun formatParametricSignedGain(gainDb: Float): String {
    val tenths = (gainDb * 10f).roundToInt()
    val absT = abs(tenths)
    val sign = if (tenths < 0) '-' else '+'
    return "$sign${absT / 10}.${absT % 10} dB"
}

private fun formatParametricQ(q: Float): String {
    val hundredths = (q * 100f).roundToInt().coerceAtLeast(0)
    val frac = hundredths % 100
    return "${hundredths / 100}.${frac / 10}${frac % 10}"
}

@Composable
fun ParametricEqSection(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val autoEqLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var displayName = "AutoEQ Profile"
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            displayName = c.getString(0) ?: displayName
                        }
                    }
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    AutoEqParser.parse(text, displayName)
                }.getOrNull()
            }
            if (result != null && result.bands.isNotEmpty()) {
                ObsidianDspEngine.updateState {
                    it.copy(
                        isParametricEqEnabled = true,
                        preampGainDb = result.preampDb,
                        parametricProfileName = result.profileName,
                        parametricBands = result.bands
                    )
                }
                Toast.makeText(
                    context,
                    "Loaded ${result.bands.size} parametric bands from ${result.profileName}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(context, "Could not parse EqualizerAPO / AutoEQ filters", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = ObsidianShapes.Dp14,
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = ObsidianShapes.Dp14,
                containerColor = appColors.surfaceCard,
                elevated = dspState.isParametricEqEnabled,
                accentTint = if (dspState.isParametricEqEnabled) appColors.primary else null,
                accentBlend = 0.06f
            )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "PARAMETRIC EQ & AUTOEQ",
                            color = appColors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (dspState.parametricProfileName.isNotBlank()) {
                                "${dspState.parametricProfileName} • ${dspState.parametricBands.size} bands"
                            } else {
                                "Custom RBJ IIR biquads & EqualizerAPO .txt"
                            },
                            color = appColors.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                ObsidianSwitch(
                    checked = dspState.isParametricEqEnabled,
                    onCheckedChange = { enabled ->
                        ObsidianDspEngine.updateState { it.copy(isParametricEqEnabled = enabled) }
                    },
                    activeColor = appColors.primary,
                    uncheckedTrackColor = appColors.surfaceBorder,
                    modifier = Modifier.testTag("parametric_eq_switch")
                )
            }

            Spacer(Modifier.height(10.dp))

            ParametricEqResponseAndRtaCanvas(
                dspState = dspState,
                appColors = appColors
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { autoEqLauncher.launch(arrayOf("text/plain", "*/*")) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp10,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("import_autoeq_btn")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import AutoEQ .txt", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        ObsidianDspEngine.updateState { st ->
                            if (st.parametricBands.size >= 24) st
                            else {
                                val nextFreq = when (st.parametricBands.size) {
                                    0 -> 105f
                                    1 -> 1200f
                                    2 -> 6000f
                                    else -> 3200f
                                }
                                st.copy(
                                    isParametricEqEnabled = true,
                                    parametricBands = st.parametricBands + ParametricBand(freqHz = nextFreq, gainDb = 0f, q = 1.4f)
                                )
                            }
                        }
                    },
                    shape = ObsidianShapes.Dp10,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("add_parametric_band_btn")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add filter band", modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Band", fontSize = 11.5.sp)
                }
            }

            val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
            AnimatedVisibility(
                visible = dspState.parametricBands.isNotEmpty(),
                enter = if (isReducedMotion) {
                    ObsidianMotion.Sheets.ReducedFadeIn
                } else {
                    fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                        expandVertically(animationSpec = MotionSpec.SpringExpandIntSize)
                },
                exit = if (isReducedMotion) {
                    ObsidianMotion.Sheets.ReducedFadeOut
                } else {
                    fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                        shrinkVertically(animationSpec = MotionSpec.SpringExpandIntSize)
                }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    dspState.parametricBands.forEachIndexed { idx, band ->
                        Surface(
                            shape = ObsidianShapes.Dp10,
                            color = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp10,
                                    containerColor = appColors.surfaceElevated
                                )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val displayFreq = if (band.freqHz.isFinite()) band.freqHz.roundToInt() else 1000
                                    val displayGain = if (band.gainDb.isFinite()) band.gainDb else 0f
                                    val displayQ = if (band.q.isFinite()) band.q else 1f
                                    Text(
                                        text = "#${idx + 1} ${band.type.label} • $displayFreq Hz • ${formatParametricSignedGain(displayGain)} • Q=${formatParametricQ(displayQ)}",
                                        color = appColors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = {
                                            ObsidianDspEngine.updateState { st ->
                                                val mutable = st.parametricBands.toMutableList()
                                                if (idx in mutable.indices) mutable.removeAt(idx)
                                                st.copy(parametricBands = mutable)
                                            }
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Remove band ${idx + 1}",
                                            tint = appColors.textMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(vertical = 4.dp)
                                ) {
                                    ParametricFilterType.entries.forEach { ft ->
                                        FilterChip(
                                            selected = band.type == ft,
                                            onClick = {
                                                ObsidianDspEngine.updateState { st ->
                                                    val mutable = st.parametricBands.toMutableList()
                                                    if (idx in mutable.indices) mutable[idx] = band.copy(type = ft)
                                                    st.copy(parametricBands = mutable)
                                                }
                                            },
                                            label = { Text(ft.label, fontSize = 10.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = appColors.primary.copy(alpha = 0.25f),
                                                selectedLabelColor = appColors.primary
                                            )
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Freq", color = appColors.textSecondary, fontSize = 10.5.sp, modifier = Modifier.width(36.dp))
                                    Slider(
                                        value = band.freqHz.coerceIn(20f, 18000f),
                                        onValueChange = { newFreq ->
                                            ObsidianDspEngine.updateState { st ->
                                                val mutable = st.parametricBands.toMutableList()
                                                if (idx in mutable.indices) mutable[idx] = band.copy(freqHz = newFreq)
                                                st.copy(parametricBands = mutable)
                                            }
                                        },
                                        valueRange = 20f..18000f,
                                        colors = SliderDefaults.colors(thumbColor = appColors.primary, activeTrackColor = appColors.primary),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Gain", color = appColors.textSecondary, fontSize = 10.5.sp, modifier = Modifier.width(36.dp))
                                    Slider(
                                        value = band.gainDb.coerceIn(-15f, 15f),
                                        onValueChange = { newGain ->
                                            ObsidianDspEngine.updateState { st ->
                                                val mutable = st.parametricBands.toMutableList()
                                                if (idx in mutable.indices) mutable[idx] = band.copy(gainDb = newGain)
                                                st.copy(parametricBands = mutable)
                                            }
                                        },
                                        valueRange = -15f..15f,
                                        colors = SliderDefaults.colors(thumbColor = appColors.secondary, activeTrackColor = appColors.secondary),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Q", color = appColors.textSecondary, fontSize = 10.5.sp, modifier = Modifier.width(36.dp))
                                    Slider(
                                        value = band.q.coerceIn(0.3f, 8.0f),
                                        onValueChange = { newQ ->
                                            ObsidianDspEngine.updateState { st ->
                                                val mutable = st.parametricBands.toMutableList()
                                                if (idx in mutable.indices) mutable[idx] = band.copy(q = newQ)
                                                st.copy(parametricBands = mutable)
                                            }
                                        },
                                        valueRange = 0.3f..8.0f,
                                        colors = SliderDefaults.colors(thumbColor = appColors.primary, activeTrackColor = appColors.primary),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                ObsidianDspEngine.updateState {
                                    it.copy(
                                        isParametricEqEnabled = false,
                                        parametricProfileName = "",
                                        parametricBands = emptyList()
                                    )
                                }
                            }
                        ) {
                            Text("Clear Parametric Bands", color = appColors.textSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
