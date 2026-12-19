package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import java.text.NumberFormat
import androidx.compose.runtime.Immutable

/** One row of a listening-statistics section. */
@Immutable
data class MornyeStatsEntry(
    val title: String,
    val subtitle: String? = null,
    val artwork: Any? = null,
    val value: String? = null
)

/**
 * Mornye listening statistics: hero totals, hourly activity chart and ranked
 * artists, songs, albums and genres. Ported from Mornye's
 * listening_statistics_screen and fed by Auvelis's own analytics.
 */
@Composable
fun MornyeListeningStats(
    minutes: Int,
    plays: Int,
    modifier: Modifier = Modifier,
    title: String = "Listening stats",
    onClose: (() -> Unit)? = null,
    uniqueTracks: Int = 0,
    uniqueArtists: Int = 0,
    losslessPercent: Int = 0,
    hourly: List<Int> = emptyList(),
    peakHourLabel: String? = null,
    topArtists: List<MornyeStatsEntry> = emptyList(),
    topTracks: List<MornyeStatsEntry> = emptyList(),
    topAlbums: List<MornyeStatsEntry> = emptyList(),
    topGenres: List<MornyeStatsEntry> = emptyList(),
    emptyMessage: String = "Play something and your listening statistics appear here."
) {
    val tokens = LocalMornyeTokens.current
    val number = NumberFormat.getIntegerInstance()
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MornyeTypography.sectionHeader,
                color = tokens.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (onClose != null) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickableNoRipple(onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close",
                        tint = tokens.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
        if (plays <= 0 && minutes <= 0) {
            MornyeGlass(shape = MornyeSquircleShape(tokens.radiusCard), level = MornyeGlassLevel.Panel) {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Nothing to show yet", style = MornyeTypography.rowTitle, color = tokens.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        emptyMessage,
                        style = MornyeTypography.rowSubtitle,
                        color = tokens.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
            return@Column
        }
        MornyeGlass(shape = MornyeSquircleShape(tokens.radiusCard), level = MornyeGlassLevel.Panel) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text("minutes listened", style = MornyeTypography.rowSubtitle, color = tokens.textSecondary)
                Text(
                    text = number.format(minutes),
                    style = MornyeTypography.largeScreenTitle.copy(fontSize = 56.sp, lineHeight = 60.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = tokens.textPrimary
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatChip("${number.format(plays)} plays")
                    if (uniqueTracks > 0) StatChip("$uniqueTracks songs")
                    if (uniqueArtists > 0) StatChip("$uniqueArtists artists")
                    if (losslessPercent > 0) StatChip("$losslessPercent% lossless")
                }
            }
        }
        if (hourly.any { it > 0 }) {
            StatsSection(title = "By hour") {
                HourlyChart(hourly = hourly, peakHourLabel = peakHourLabel)
            }
        }
        if (topArtists.isNotEmpty()) {
            StatsSection(title = "Top artists") {
                RankedList(topArtists, artist = true)
            }
        }
        if (topTracks.isNotEmpty()) {
            StatsSection(title = "Top songs") {
                RankedList(topTracks)
            }
        }
        if (topAlbums.isNotEmpty()) {
            StatsSection(title = "Top albums") {
                RankedList(topAlbums)
            }
        }
        if (topGenres.isNotEmpty()) {
            StatsSection(title = "Top genres") {
                RankedList(topGenres)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun StatChip(text: String) {
    val tokens = LocalMornyeTokens.current
    Box(
        Modifier
            .clip(CircleShape)
            .background(tokens.glassSurfaceMedium)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            style = MornyeTypography.tabularBadge,
            color = tokens.textSecondary
        )
    }
}

@Composable
private fun StatsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalMornyeTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MornyeTypography.rowTitle,
            fontWeight = FontWeight.SemiBold,
            color = tokens.textSecondary,
            modifier = Modifier.padding(start = 4.dp)
        )
        MornyeGlass(shape = MornyeSquircleShape(tokens.radiusCard), level = MornyeGlassLevel.Panel) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun RankedList(entries: List<MornyeStatsEntry>, artist: Boolean = false) {
    entries.forEachIndexed { index, entry ->
        RankedRow(rank = index + 1, entry = entry, artist = artist, showDivider = index < entries.lastIndex)
    }
}

@Composable
private fun RankedRow(
    rank: Int,
    entry: MornyeStatsEntry,
    artist: Boolean,
    showDivider: Boolean
) {
    val tokens = LocalMornyeTokens.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$rank",
                style = MornyeTypography.rowSubtitle,
                fontWeight = FontWeight.Bold,
                color = tokens.textTertiary,
                modifier = Modifier.width(24.dp)
            )
            Box(Modifier.size(44.dp)) {
                if (artist) {
                    MornyeSquircleArtwork(
                        model = entry.artwork,
                        radius = 22.dp,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    MornyeSquircleArtwork(
                        model = entry.artwork,
                        radius = tokens.radiusThumb,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MornyeTypography.rowTitle,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!entry.subtitle.isNullOrBlank()) {
                    Text(
                        text = entry.subtitle,
                        style = MornyeTypography.rowSubtitle,
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!entry.value.isNullOrBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = entry.value,
                    style = MornyeTypography.tabularDuration,
                    color = tokens.textTertiary
                )
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 84.dp)
                    .height(0.5.dp)
                    .background(tokens.metadataDivider)
            )
        }
    }
}

/** 24 hourly bars; the busiest hour is drawn at full accent. */
@Composable
private fun HourlyChart(hourly: List<Int>, peakHourLabel: String?) {
    val tokens = LocalMornyeTokens.current
    val reduced = isObsidianReducedMotion()
    val values = remember(hourly) { List(24) { hourly.getOrElse(it) { 0 } } }
    val peak = values.maxOrNull() ?: 0
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().height(120.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            values.forEachIndexed { hour, value ->
                val progress by animateFloatAsState(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = if (reduced) 0 else 500, delayMillis = hour * 20),
                    label = "hourlyBar$hour"
                )
                val fraction = if (peak <= 0) 0f
                else (value.toFloat() / peak) * progress
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(fraction.coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (value == peak && peak > 0) tokens.accent
                            else tokens.accent.copy(alpha = 0.3f)
                        )
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0h", "6h", "12h", "18h", "23h").forEach { label ->
                Text(label, style = MornyeTypography.tabularBadge, color = tokens.textTertiary)
            }
        }
        if (!peakHourLabel.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Peak hour: $peakHourLabel",
                style = MornyeTypography.rowSubtitle,
                color = tokens.textSecondary
            )
        }
    }
}

@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.then(
    Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onClick
    )
)
