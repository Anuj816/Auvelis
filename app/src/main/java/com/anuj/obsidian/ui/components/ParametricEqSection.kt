package com.anuj.obsidian.ui.components

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.dsp.AutoEqParser
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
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

private fun formatParametricFrequency(freqHz: Float): String {
    val safe = if (freqHz.isFinite()) freqHz.coerceIn(20f, 20000f) else 1000f
    return if (safe >= 1000f) {
        val tenths = (safe / 100f).roundToInt()
        "${tenths / 10}.${tenths % 10} kHz"
    } else {
        "${safe.roundToInt()} Hz"
    }
}

@Composable
fun ParametricEqSection(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isReducedMotion = isObsidianReducedMotion()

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

    val statusAccent by animateColorAsState(
        targetValue = if (dspState.isParametricEqEnabled) appColors.primary else appColors.textMuted,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "parametric_eq_status_accent"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = if (dspState.isParametricEqEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = ObsidianShapes.Dp16,
        border = BorderStroke(0.75.dp, if (dspState.isParametricEqEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = appColors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "PARAMETRIC EQ",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp
                            )
                            Surface(
                                shape = ObsidianShapes.Dp6,
                                color = statusAccent.copy(alpha = 0.16f),
                                border = BorderStroke(0.75.dp, statusAccent.copy(alpha = 0.30f))
                            ) {
                                Text(
                                    text = if (dspState.isParametricEqEnabled) "ACTIVE" else "BYPASS",
                                    color = statusAccent,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 0.5.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = if (dspState.parametricProfileName.isNotBlank()) {
                                "${dspState.parametricProfileName} · ${dspState.parametricBands.size} bands"
                            } else {
                                "Custom RBJ biquads & EqualizerAPO .txt"
                            },
                            color = appColors.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                ObsidianSwitch(
                    checked = dspState.isParametricEqEnabled,
                    onCheckedChange = { enabled ->
                        ObsidianDspEngine.updateState { it.copy(isParametricEqEnabled = enabled) }
                    },
                    activeColor = appColors.primary,
                    uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("import_autoeq_btn")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import AutoEQ .txt", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = appColors.primary.copy(alpha = 0.16f),
                        contentColor = appColors.primary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("add_parametric_band_btn")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Band", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }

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
                        val displayFreq = if (band.freqHz.isFinite()) band.freqHz.coerceIn(20f, 18000f) else 1000f
                        val displayGain = if (band.gainDb.isFinite()) band.gainDb.coerceIn(-15f, 15f) else 0f
                        val displayQ = if (band.q.isFinite()) band.q.coerceIn(0.3f, 8f) else 1f
                        ParametricBandCard(
                            index = idx,
                            band = band,
                            displayFreq = displayFreq,
                            displayGain = displayGain,
                            displayQ = displayQ,
                            appColors = appColors,
                            onTypeChange = { ft ->
                                ObsidianDspEngine.updateState { st ->
                                    val mutable = st.parametricBands.toMutableList()
                                    if (idx in mutable.indices) mutable[idx] = mutable[idx].copy(type = ft)
                                    st.copy(parametricBands = mutable)
                                }
                            },
                            onFreqChange = { newFreq ->
                                ObsidianDspEngine.updateState { st ->
                                    val mutable = st.parametricBands.toMutableList()
                                    if (idx in mutable.indices) mutable[idx] = mutable[idx].copy(freqHz = newFreq)
                                    st.copy(parametricBands = mutable)
                                }
                            },
                            onGainChange = { newGain ->
                                ObsidianDspEngine.updateState { st ->
                                    val mutable = st.parametricBands.toMutableList()
                                    if (idx in mutable.indices) mutable[idx] = mutable[idx].copy(gainDb = newGain)
                                    st.copy(parametricBands = mutable)
                                }
                            },
                            onQChange = { newQ ->
                                ObsidianDspEngine.updateState { st ->
                                    val mutable = st.parametricBands.toMutableList()
                                    if (idx in mutable.indices) mutable[idx] = mutable[idx].copy(q = newQ)
                                    st.copy(parametricBands = mutable)
                                }
                            },
                            onDelete = {
                                ObsidianDspEngine.updateState { st ->
                                    val mutable = st.parametricBands.toMutableList()
                                    if (idx in mutable.indices) mutable.removeAt(idx)
                                    st.copy(parametricBands = mutable)
                                }
                            }
                        )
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
                            Text(
                                text = "Clear All Bands",
                                color = appColors.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParametricBandCard(
    index: Int,
    band: ParametricBand,
    displayFreq: Float,
    displayGain: Float,
    displayQ: Float,
    appColors: AppThemePalette,
    onTypeChange: (ParametricFilterType) -> Unit,
    onFreqChange: (Float) -> Unit,
    onGainChange: (Float) -> Unit,
    onQChange: (Float) -> Unit,
    onDelete: () -> Unit
) {
    val typeAccent by animateColorAsState(
        targetValue = when (band.type) {
            ParametricFilterType.PEAKING -> appColors.primary
            ParametricFilterType.LOW_SHELF, ParametricFilterType.HIGH_SHELF -> appColors.secondary
            ParametricFilterType.LOW_PASS, ParametricFilterType.HIGH_PASS -> appColors.primary.copy(alpha = 0.86f)
        },
        animationSpec = MotionSpec.SpringColor,
        label = "parametric_band_type_accent"
    )
    val readout = "${formatParametricFrequency(displayFreq)}  ·  ${formatParametricSignedGain(displayGain)}  ·  Q ${formatParametricQ(displayQ)}"

    Surface(
        shape = ObsidianShapes.Dp12,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        modifier = Modifier
            .fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = ObsidianShapes.Dp8,
                    color = typeAccent.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, typeAccent.copy(alpha = 0.30f))
                ) {
                    Text(
                        text = band.type.label,
                        color = typeAccent,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                Spacer(Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "BAND ${(index + 1).toString().padStart(2, '0')}",
                        color = appColors.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                    Text(
                        text = readout,
                        color = appColors.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove band ${index + 1}",
                        tint = appColors.textMuted,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ParametricFilterType.entries.forEach { ft ->
                    FilterChip(
                        selected = band.type == ft,
                        onClick = { onTypeChange(ft) },
                        label = {
                            Text(
                                text = ft.label,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace
                            )
                        },
                        shape = ObsidianShapes.Dp8,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            labelColor = appColors.textSecondary,
                            selectedContainerColor = appColors.primary.copy(alpha = 0.22f),
                            selectedLabelColor = appColors.primary
                        )
                    )
                }
            }

            ParametricBandSliderRow(
                label = "FREQ",
                value = displayFreq,
                valueRange = 20f..18000f,
                accentColor = appColors.primary,
                appColors = appColors,
                onValueChange = onFreqChange
            )
            ParametricBandSliderRow(
                label = "GAIN",
                value = displayGain,
                valueRange = -15f..15f,
                accentColor = appColors.secondary,
                appColors = appColors,
                onValueChange = onGainChange
            )
            ParametricBandSliderRow(
                label = "Q",
                value = displayQ,
                valueRange = 0.3f..8f,
                accentColor = appColors.primary,
                appColors = appColors,
                onValueChange = onQChange
            )
        }
    }
}

@Composable
private fun ParametricBandSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    appColors: AppThemePalette,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = appColors.textSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            modifier = Modifier.width(40.dp)
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            modifier = Modifier.weight(1f)
        )
    }
}
