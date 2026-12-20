package com.anuj.obsidian.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SpatialAudioOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.EQ_BAND_FREQUENCIES
import com.anuj.obsidian.data.model.PREMADE_DSP_PRESETS
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import com.anuj.obsidian.util.formatSignedFixed

private val EqCurveAxisLabels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
private val EqPresetShape14 = ObsidianShapes.Dp14
private val EqPresetShape12 = ObsidianShapes.Dp12
private val EqPresetShape10 = ObsidianShapes.Dp10
private val EqPresetShape6 = ObsidianShapes.Dp6

fun LazyListScope.settingsPresetsEqSection(
    dspState: DspState,
    viewModel: ObsidianViewModel
) {
    item {
        val colors = ObsidianTheme.colors
        val activePreset = PREMADE_DSP_PRESETS.firstOrNull { it.id == dspState.activePresetId }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsStudioSectionHeader(
                overline = "PARAMETRIC & GRAPHIC TUNING",
                title = "Studio Equalizer & Profiles",
                subtitle = "10-band 32-bit floating-point EQ, harmonic sub-bass & binaural soundstage",
                icon = Icons.Default.Tune,
                badgeText = activePreset?.name?.uppercase() ?: "CUSTOM"
            )

            // 1. Live Interactive Frequency Response Curve Visualization
            SettingsStudioCard(
                title = "Live Frequency Response Curve",
                subtitle = "31 Hz – 16 kHz real-time parametric acoustic contour",
                icon = Icons.Default.GraphicEq,
                trailingHeaderContent = {
                    Button(
                        onClick = {
                            PREMADE_DSP_PRESETS.firstOrNull { it.id == "flat" }?.let {
                                viewModel.applyDspPreset(it)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceElevated,
                            contentColor = colors.textPrimary
                        ),
                        shape = EqPresetShape10,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("eq_reset_flat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = "Reset EQ",
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Flat", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            ) {
                FrequencyResponseCurveCanvas(
                    eqGains = dspState.eqGains,
                    primaryColor = colors.primary,
                    secondaryColor = colors.secondary,
                    gridColor = colors.surfaceBorder,
                    backgroundColor = colors.surface
                )
            }

            // 2. Acoustic Tone & Spatial Expansion Card
            SettingsStudioCard(
                title = "Acoustic Tone & Spatial Expansion",
                subtitle = "Real-time analog-modeled low-shelf, air presence & stereo width",
                icon = Icons.Default.SpatialAudioOff,
                accentColor = colors.secondary
            ) {
                ToneSliderSurface(
                    label = "Sub-Harmonic Bass Boost",
                    valueText = "+${formatFixed(dspState.bassBoostDb, 1)} dB",
                    value = dspState.bassBoostDb,
                    range = 0f..18f,
                    accent = colors.goldAccent,
                    onValueChange = { viewModel.setBassBoost(it) }
                )

                ToneSliderSurface(
                    label = "Treble Air & Presence",
                    valueText = "+${formatFixed(dspState.trebleBoostDb, 1)} dB",
                    value = dspState.trebleBoostDb,
                    range = 0f..12f,
                    accent = colors.secondary,
                    onValueChange = { viewModel.setTrebleBoost(it) }
                )

                ToneSliderSurface(
                    label = "Binaural Soundstage Width",
                    valueText = "${(dspState.soundstageWidth * 100).toInt()}%",
                    value = dspState.soundstageWidth,
                    range = 0.5f..2.0f,
                    accent = colors.primary,
                    onValueChange = { viewModel.setSoundstageWidth(it) }
                )
            }

            // 3. 10-Band Graphic Equalizer Card
            SettingsStudioCard(
                title = "10-Band Audiophile Equalizer",
                subtitle = "32-bit Floating Point Precision (±12 dB)",
                icon = Icons.Default.GraphicEq
            ) {
                for ((bandIndex, freqLabel) in EQ_BAND_FREQUENCIES.withIndex()) {
                    val currentGain = dspState.eqGains.getOrElse(bandIndex) { 0f }
                    val bandAccent = when {
                        currentGain > 0.05f -> colors.primary
                        currentGain < -0.05f -> colors.goldAccent
                        else -> colors.textSecondary
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = freqLabel,
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(48.dp)
                        )

                        Slider(
                            value = currentGain.let { if (it.isFinite()) it.coerceIn(-12f, 12f) else 0f },
                            onValueChange = { viewModel.setEqGain(bandIndex, it) },
                            valueRange = -12f..12f,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("eq_band_slider_$bandIndex"),
                            colors = SliderDefaults.colors(
                                thumbColor = bandAccent,
                                activeTrackColor = if (currentGain >= 0f) colors.primary else colors.goldAccent,
                                inactiveTrackColor = colors.surfaceBorder
                            )
                        )

                        Surface(
                            shape = EqPresetShape6,
                            color = colors.surfaceElevated,
                            border = BorderStroke(1.dp, colors.surfaceBorder),
                            modifier = Modifier.width(56.dp)
                        ) {
                            Text(
                                text = formatSignedFixed(currentGain, 1, includePlusOnZero = false),
                                color = if (currentGain > 0.05f || currentGain < -0.05f) bandAccent else colors.textMuted,
                                fontSize = 11.5.sp,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // 4. Pre-Made Audiophile Presets Catalog
            SettingsStudioCard(
                title = "Pre-Made Audiophile Presets (${PREMADE_DSP_PRESETS.size})",
                subtitle = "Instant acoustic reference curves crafted for studio & hi-fi listening",
                icon = Icons.Default.Tune
            ) {
                val chunked = PREMADE_DSP_PRESETS.chunked(2)
                chunked.forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowPresets.forEach { preset ->
                            val isSelected = dspState.activePresetId == preset.id
                            Card(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 96.dp)
                                    .obsidianMaterialSurface(
                                        shape = EqPresetShape14,
                                        containerColor = colors.surfaceElevated,
                                        elevated = isSelected,
                                        accentTint = if (isSelected) colors.primary else null,
                                        accentBlend = if (isSelected) 0.14f else 0f,
                                        borderColor = if (isSelected) colors.primary.copy(alpha = 0.55f) else null
                                    )
                                    .clickable { viewModel.applyDspPreset(preset) }
                                    .testTag("preset_${preset.id}"),
                                colors = CardDefaults.cardColors(
                                    containerColor = Color.Transparent
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                shape = EqPresetShape14
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = preset.iconEmoji,
                                            fontSize = 19.sp
                                        )
                                        if (isSelected) {
                                            Surface(
                                                shape = CircleShape,
                                                color = colors.primary,
                                                modifier = Modifier.size(20.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = "Active",
                                                    tint = colors.onPrimary,
                                                    modifier = Modifier.padding(3.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = preset.name,
                                        color = if (isSelected) colors.primary else colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = preset.description,
                                        color = colors.textSecondary,
                                        fontSize = 11.5.sp,
                                        maxLines = 2,
                                        lineHeight = 14.sp
                                    )
                                }
                            }
                        }
                        if (rowPresets.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToneSliderSurface(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit
) {
    val colors = ObsidianTheme.colors
    Surface(
        shape = EqPresetShape12,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = EqPresetShape12,
                containerColor = colors.surfaceElevated
            )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Surface(
                    shape = EqPresetShape6,
                    color = accent.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = valueText,
                        color = accent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.5.sp,
                        fontFamily = ObsidianTheme.bodyFont,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = onValueChange,
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = colors.surfaceBorder
                )
            )
        }
    }
}

@Composable
private fun FrequencyResponseCurveCanvas(
    eqGains: List<Float>,
    primaryColor: Color,
    secondaryColor: Color,
    gridColor: Color,
    backgroundColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            shape = EqPresetShape14,
            color = backgroundColor,
            border = BorderStroke(1.dp, gridColor),
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
        ) {
            val gainsSnapshot = remember(eqGains) { eqGains.toList() }
            val curvePath = remember { Path() }
            val fillPath = remember { Path() }
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .padding(horizontal = 12.dp, vertical = 14.dp)
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        val midY = h / 2f
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        val gridStrokePx = 1.dp.toPx()
                        val midStrokePx = 1.4.dp.toPx()
                        val gridAlpha55 = gridColor.copy(alpha = 0.55f)
                        val gridAlpha35 = gridColor.copy(alpha = 0.35f)
                        val outerDotR = 5.dp.toPx()
                        val innerDotR = 3.2.dp.toPx()

                        val count = EQ_BAND_FREQUENCIES.size.coerceAtLeast(2)
                        val safeW = w.coerceAtLeast(1f)
                        val safeH = h.coerceAtLeast(10f)
                        val stepX = safeW / (count - 1).toFloat()
                        val pts = Array(count) { idx ->
                            val db = gainsSnapshot.getOrElse(idx) { 0f }.coerceIn(-12f, 12f)
                            val normY = 0.5f - (db / 24f)
                            Offset(idx * stepX, (normY * safeH).coerceIn(4f, safeH - 4f))
                        }
                        val firstPt = pts.firstOrNull() ?: Offset.Zero
                        val lastPt = pts.lastOrNull() ?: Offset(safeW, midY)

                        curvePath.reset()
                        curvePath.moveTo(firstPt.x, firstPt.y)
                        for (i in 0 until pts.size - 1) {
                            val p0 = pts[i]
                            val p1 = pts[i + 1]
                            val ctrlX = (p0.x + p1.x) / 2f
                            curvePath.cubicTo(ctrlX, p0.y, ctrlX, p1.y, p1.x, p1.y)
                        }

                        fillPath.reset()
                        fillPath.addPath(curvePath)
                        fillPath.lineTo(lastPt.x, midY)
                        fillPath.lineTo(firstPt.x, midY)
                        fillPath.close()

                        val fillBrush = Brush.verticalGradient(
                            listOf(primaryColor.copy(alpha = 0.28f), secondaryColor.copy(alpha = 0.05f))
                        )
                        val lineBrush = Brush.horizontalGradient(listOf(primaryColor, secondaryColor))
                        val lineStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        val quarterY = h * 0.25f
                        val threeQuarterY = h * 0.75f

                        onDrawBehind {
                            drawLine(
                                color = gridAlpha55,
                                start = Offset(0f, quarterY),
                                end = Offset(w, quarterY),
                                strokeWidth = gridStrokePx,
                                pathEffect = dashEffect
                            )
                            drawLine(
                                color = gridAlpha55,
                                start = Offset(0f, threeQuarterY),
                                end = Offset(w, threeQuarterY),
                                strokeWidth = gridStrokePx,
                                pathEffect = dashEffect
                            )
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, midY),
                                end = Offset(w, midY),
                                strokeWidth = midStrokePx
                            )

                            for (pt in pts) {
                                drawLine(
                                    color = gridAlpha35,
                                    start = Offset(pt.x, 0f),
                                    end = Offset(pt.x, h),
                                    strokeWidth = gridStrokePx
                                )
                            }

                            drawPath(path = fillPath, brush = fillBrush)
                            drawPath(path = curvePath, brush = lineBrush, style = lineStroke)

                            for (pt in pts) {
                                drawCircle(color = backgroundColor, radius = outerDotR, center = pt)
                                drawCircle(color = primaryColor, radius = innerDotR, center = pt)
                            }
                        }
                    }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            EqCurveAxisLabels.forEach { lbl ->
                Text(
                    text = lbl,
                    color = ObsidianTheme.colors.textMuted,
                    fontSize = 9.sp,
                    fontFamily = ObsidianTheme.bodyFont
                )
            }
        }
    }
}
