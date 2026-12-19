package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.R
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.theme.MornyeTypography

/**
 * Material 3 tonal creator signature pill ("Made by Anuj").
 * Designed for tasteful placement in headers, onboarding, empty states, and screen footers.
 */
@Composable
fun MadeByAnujPill(
    compact: Boolean = false,
    accentColor: Color = ObsidianTheme.colors.primary,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val mornye = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val pillContainer = remember(colorScheme.surfaceContainerHigh, accentColor) {
        lerp(colorScheme.surfaceContainerHigh, accentColor, 0.14f)
    }

    MornyeSurface(
        shape = CircleShape,
        color = pillContainer,
        tonalElevation = 2.dp,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.36f)),
        modifier = modifier.testTag("made_by_anuj_tag")
    ) {
        Row(
            modifier = Modifier
                .padding(
                    horizontal = if (compact) 8.dp else 11.dp,
                    vertical = if (compact) 3.dp else 5.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
        ) {
            if (compact) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            } else {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = stringResource(R.string.made_by_anuj),
                color = if (compact) mornye.textPrimary.copy(alpha = 0.88f) else mornye.textPrimary,
                style = MornyeTypography.tabularBadge.copy(
                    fontSize = if (compact) 9.5.sp else 11.sp,
                    letterSpacing = if (compact) 0.25.sp else 0.35.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Centered editorial footer signature pairing the Obsidian studio wordmark with the Made by Anuj tag.
 */
@Composable
fun MadeByAnujFooter(
    title: String = "AUVELIS AUDIO",
    subtitle: String? = null,
    accentColor: Color = ObsidianTheme.colors.primary,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val hairlineBrushLeft = remember(accentColor) {
        Brush.horizontalGradient(
            colors = listOf(Color.Transparent, accentColor.copy(alpha = 0.35f))
        )
    }
    val hairlineBrushRight = remember(accentColor) {
        Brush.horizontalGradient(
            colors = listOf(accentColor.copy(alpha = 0.35f), Color.Transparent)
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(1.dp)
                    .background(hairlineBrushLeft)
            )
            Text(
                text = title,
                color = appColors.textMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(1.dp)
                    .background(hairlineBrushRight)
            )
        }

        MadeByAnujPill(
            compact = false,
            accentColor = accentColor
        )

        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = appColors.textMuted.copy(alpha = 0.72f),
                fontFamily = ObsidianTheme.bodyFont,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
