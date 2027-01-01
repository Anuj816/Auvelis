package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.getValue
import com.anuj.obsidian.data.model.EQ_BAND_FREQUENCIES
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlin.math.abs
import kotlin.math.roundToInt

private fun formatEqSignedDb(gain: Float): String {
    val tenths = (gain * 10f).roundToInt()
    val absT = abs(tenths)
    val sign = if (tenths < 0) '-' else '+'
    return "$sign${absT / 10}.${absT % 10}"
}

@Composable
fun EqualizerSliders(
    gains: List<Float> = List(10) { 0f },
    bands: List<Float> = gains,
    enabled: Boolean = true,
    gainRange: Float = 12f,
    freqLabels: List<String> = EQ_BAND_FREQUENCIES,
    onBandChange: (Int, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val activeBands = if (gains.isNotEmpty()) gains else bands

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        freqLabels.forEachIndexed { index, freqLabel ->
            val rawGain = activeBands.getOrElse(index) { 0f }
            val gain = if (rawGain.isFinite()) rawGain.coerceIn(-gainRange, gainRange) else 0f
            val readoutColor by animateColorAsState(
                targetValue = if (gain != 0f) colors.primary else colors.textMuted,
                animationSpec = MotionSpec.SpringColor,
                label = "eq_band_color_$index"
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(42.dp)
            ) {
                Text(
                    text = formatEqSignedDb(gain),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readoutColor
                )

                Spacer(modifier = Modifier.height(6.dp))

                Box(
                    modifier = Modifier
                        .height(150.dp)
                        .width(36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Slider(
                        value = gain,
                        onValueChange = { onBandChange(index, it.coerceIn(-gainRange, gainRange)) },
                        valueRange = -gainRange..gainRange,
                        enabled = enabled,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.primary,
                            activeTrackColor = colors.primary,
                            inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .graphicsLayer {
                                rotationZ = 270f
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            }
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(
                                    Constraints(
                                        minWidth = constraints.minHeight,
                                        maxWidth = constraints.maxHeight,
                                        minHeight = constraints.minWidth,
                                        maxHeight = constraints.maxWidth
                                    )
                                )
                                layout(placeable.height, placeable.width) {
                                    placeable.place(
                                        x = -(placeable.width - placeable.height) / 2,
                                        y = (placeable.width - placeable.height) / 2
                                    )
                                }
                            }
                            .width(140.dp)
                            .height(36.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = freqLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textSecondary
                )
            }
        }
    }
}
