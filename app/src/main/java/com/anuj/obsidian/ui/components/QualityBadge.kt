package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import java.util.Locale

fun formatSecToTime(seconds: Int): String {
    val safeSec = if (seconds > 0) seconds else 0
    val mins = safeSec / 60
    val secs = safeSec % 60
    return if (secs < 10) "$mins:0$secs" else "$mins:$secs"
}

fun formatSecToTime(seconds: Float): String {
    return formatSecToTime(if (seconds.isFinite()) seconds.toInt() else 0)
}

@Composable
fun TrackArtworkPlaceholder(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    iconSize: Dp? = null,
    tint: Color = ObsidianTheme.colors.primary
) {
    val colors = ObsidianTheme.colors
    val clipShape = if (cornerRadius == 10.dp) {
        ObsidianShapes.Dp10
    } else {
        remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    }
    val frostedSurface = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    val bgBrush = remember(frostedSurface, colors.background) {
        Brush.linearGradient(
            colors = listOf(
                frostedSurface,
                frostedSurface,
                colors.background
            )
        )
    }
    val iconTint = remember(tint) { tint.copy(alpha = 0.85f) }
    // Same neutral rim loaded artwork thumbnails get from their containers,
    // so no-artwork fallbacks read as finished rows instead of flat fills.
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val rimBorderColor = remember(outlineVariant) { outlineVariant.copy(alpha = 0.35f) }

    Box(
        modifier = modifier
            .graphicsLayer {
                shape = clipShape
                clip = true
            }
            .background(bgBrush)
            .border(width = 0.75.dp, color = rimBorderColor, shape = clipShape)
            .drawWithCache {
                val ringStroke = Stroke(width = 1.dp.toPx())
                val fillTint = tint.copy(alpha = 0.10f)
                val outerTint = tint.copy(alpha = 0.14f)
                val innerTint = tint.copy(alpha = 0.08f)
                onDrawBehind {
                    val center = this.center
                    val maxR = size.minDimension * 0.44f
                    if (maxR > 8f) {
                        drawCircle(
                            color = fillTint,
                            radius = maxR,
                            center = center
                        )
                        drawCircle(
                            color = outerTint,
                            radius = maxR * 0.78f,
                            center = center,
                            style = ringStroke
                        )
                        drawCircle(
                            color = innerTint,
                            radius = maxR * 0.54f,
                            center = center,
                            style = ringStroke
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.MusicNote,
            contentDescription = "No Artwork Available",
            tint = iconTint,
            modifier = if (iconSize != null) Modifier.size(iconSize) else Modifier.fillMaxSize(0.42f)
        )
    }
}

@Composable
fun QualityBadge(
    format: String = "FLAC",
    bitDepth: String = "16-bit",
    sampleRate: String = "44.1 kHz",
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val isHiRes = remember(bitDepth, sampleRate) {
        bitDepth.contains("24") || bitDepth.contains("32") ||
            sampleRate.contains("88") || sampleRate.contains("96") || sampleRate.contains("192")
    }
    val badgeColor = if (isHiRes) colors.secondary else colors.primary

    val displayText = remember(format, bitDepth, sampleRate, compact) {
        val hasBit = bitDepth.isNotBlank()
        val hasRate = sampleRate.isNotBlank()
        if (compact) {
            when {
                hasBit && hasRate -> "$bitDepth • $sampleRate"
                hasBit -> bitDepth
                hasRate -> sampleRate
                else -> format.uppercase(Locale.ROOT)
            }
        } else {
            buildString(24) {
                append(format.uppercase(Locale.ROOT))
                if (hasBit) {
                    append(" • ")
                    append(bitDepth)
                }
                if (hasRate) {
                    append(" / ")
                    append(sampleRate)
                }
            }
        }
    }

    Row(
        modifier = modifier
            .background(badgeColor.copy(alpha = 0.14f), ObsidianShapes.Dp6)
            .border(0.75.dp, badgeColor.copy(alpha = 0.45f), ObsidianShapes.Dp6)
            .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = if (compact) 2.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!compact && isHiRes) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = "Hi-Res Audio",
                tint = badgeColor,
                modifier = Modifier.size(11.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "HI-RES • ",
                color = badgeColor,
                fontFamily = ObsidianTheme.bodyFont,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.1).sp,
                maxLines = 1
            )
        }
        Text(
            text = displayText,
            color = colors.textPrimary,
            fontFamily = ObsidianTheme.bodyFont,
            fontSize = if (compact) 10.sp else 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.1).sp,
            maxLines = 1
        )
    }
}

@Composable
fun FormatChip(
    text: String,
    color: Color = ObsidianTheme.colors.primary,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.14f), ObsidianShapes.Dp6)
            .border(0.75.dp, color.copy(alpha = 0.45f), ObsidianShapes.Dp6)
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = color,
            fontFamily = ObsidianTheme.bodyFont,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.1).sp,
            maxLines = 1
        )
    }
}
