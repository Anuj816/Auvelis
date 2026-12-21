package com.anuj.obsidian.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.WrappedPeriod
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.mornye.MornyeGlassSurface
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.viewmodel.AnalyticsViewModel
import java.util.Locale

private val AnalyticsPillShape14 = ObsidianShapes.Dp14
private val AnalyticsHeroShape22 = ObsidianShapes.Dp22
private val AnalyticsSpotlightShape20 = ObsidianShapes.Dp20
private val AnalyticsCardShape16 = ObsidianShapes.Dp16
private val AnalyticsThumbShape12 = ObsidianShapes.Dp12
private val AnalyticsRowThumbShape9 = ObsidianShapes.Dp9
private val AnalyticsBadgeShape8 = ObsidianShapes.Dp8
private val AnalyticsBarClipShape3 = ObsidianShapes.Dp3
private val AnalyticsHourlyBarCorner = CornerRadius(4f, 4f)
private val AnalyticsHourlyAxisLabels = listOf("00:00", "06:00", "12:00", "18:00", "23:00")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsScreen(
    viewModel: ObsidianViewModel,
    onBack: () -> Unit,
    analyticsViewModel: AnalyticsViewModel = viewModel()
) {
    val analytics by analyticsViewModel.analyticsSummary.collectAsStateWithLifecycle()
    val selectedPeriod by analyticsViewModel.selectedPeriod.collectAsStateWithLifecycle()
    val appColors = ObsidianTheme.colors
    val mornyeTokens = LocalMornyeTokens.current
    val context = LocalContext.current
    var showAllTopTracks by remember(selectedPeriod) { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        analyticsViewModel.refresh()
    }

    androidx.activity.compose.BackHandler {
        onBack()
    }

    val onPrimaryContrast = remember(appColors.primary) { computeContrastOnColor(appColors.primary) }
    val shareWrappedSummary = remember(analytics, selectedPeriod, context) {
        {
            val shareText = ListeningAnalyticsAndFolderManager.buildShareableWrappedText(
                periodLabel = selectedPeriod.label,
                totalMinutes = analytics.totalListeningDurationMinutes,
                totalPlays = analytics.totalPlays,
                topArtist = analytics.topArtist,
                topTracks = analytics.topTracks.take(5).map { (track, plays) ->
                    "${track.title} — ${track.artist}" to plays
                }
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "My Auvelis Wrapped (${selectedPeriod.label})")
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            runCatching {
                context.startActivity(Intent.createChooser(sendIntent, "Share Auvelis Wrapped"))
            }
            Unit
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Auvelis Wrapped",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${selectedPeriod.label.uppercase(Locale.ROOT)} · 100% ON-DEVICE",
                            color = appColors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("analytics_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = appColors.textPrimary
                        )
                    }
                },
                actions = {
                    if (analytics.hasEnoughData) {
                        IconButton(
                            onClick = shareWrappedSummary,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("wrapped_share_top_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share Auvelis Wrapped",
                                tint = appColors.primary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = appColors.background)
            )
        },
        containerColor = appColors.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Period Selector Pills (Always accessible)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WrappedPeriod.entries.forEach { period ->
                    val isSelected = selectedPeriod == period
                    Surface(
                        shape = AnalyticsPillShape14,
                        color = if (isSelected) appColors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        border = BorderStroke(
                            0.75.dp,
                            if (isSelected) appColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .clickable { analyticsViewModel.selectPeriod(period) }
                            .testTag("wrapped_period_${period.name.lowercase(Locale.ROOT)}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp)
                        ) {
                            Text(
                                text = period.label,
                                color = if (isSelected) onPrimaryContrast else appColors.textPrimary,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (!analytics.hasEnoughData) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    com.anuj.obsidian.ui.components.ObsidianEmptyState(
                        icon = Icons.Default.Analytics,
                        title = "No ${selectedPeriod.label} Listening History Yet",
                        subtitle = "Play tracks in Auvelis to build your real total listening time, total heard count, #1 most-heard song, and Top 5 rankings—100% locally on your device.",
                        actionLabel = "Explore Music Library",
                        actionIcon = Icons.Default.LibraryMusic,
                        onActionClick = onBack,
                        modifier = Modifier.testTag("analytics_explore_library_btn")
                    )
                }
            } else {
                val displayedTracks = remember(analytics.topTracks, showAllTopTracks) {
                    if (showAllTopTracks) analytics.topTracks else analytics.topTracks.take(5)
                }
                val topArtistEntries = remember(analytics.topArtists) {
                    analytics.topArtists.take(5).map {
                        Triple(it.artist, it.totalPlays, "${it.totalPlays} plays · ${it.trackCount} tracks")
                    }
                }
                val topAlbumEntries = remember(analytics.topAlbums) {
                    analytics.topAlbums.take(5).map {
                        Triple(it.album, it.totalPlays, "${it.totalPlays} plays · ${it.artist}")
                    }
                }
                val topGenreEntries = remember(analytics.topGenres) {
                    analytics.topGenres.take(5).map {
                        Triple(it.genre, it.totalPlays, "${it.totalPlays} plays")
                    }
                }
                val formattedDuration = remember(analytics.totalListeningDurationMinutes) {
                    ListeningAnalyticsAndFolderManager.formatListeningDuration(
                        analytics.totalListeningDurationMinutes
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 960.dp)
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp)
                ) {
                    // 1. Hero Wrapped Summary Card
                    item(key = "wrapped_hero_banner", contentType = "wrapped_hero") {
                        MornyeGlassSurface(
                            shape = AnalyticsHeroShape22,
                            color = mornyeTokens.glassSurfaceHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("wrapped_hero_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "YOUR ${selectedPeriod.label.uppercase(Locale.ROOT)} WRAPPED",
                                        color = appColors.primary,
                                        fontFamily = ObsidianTheme.monoFont,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.1.sp
                                    )
                                    if (analytics.personaTitle.isNotBlank()) {
                                        Surface(
                                            color = appColors.primary.copy(alpha = 0.16f),
                                            shape = AnalyticsBadgeShape8
                                        ) {
                                            Text(
                                                text = analytics.personaTitle,
                                                color = appColors.primary,
                                                fontFamily = ObsidianTheme.monoFont,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Column {
                                        Text(
                                            text = formattedDuration,
                                            color = appColors.textPrimary,
                                            fontFamily = ObsidianTheme.displayFont,
                                            fontSize = 32.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            text = "Total Listened (${analytics.totalListeningDurationMinutes} mins)",
                                            color = appColors.textSecondary,
                                            fontSize = 12.sp
                                        )
                                    }

                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "${analytics.totalPlays}",
                                            color = appColors.goldAccent,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = 32.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            text = "Total Heard Count",
                                            color = appColors.textSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    WrappedMiniMetric("SONGS", "${analytics.uniqueTracksPlayed}", appColors.textPrimary)
                                    WrappedMiniMetric("ARTISTS", "${analytics.uniqueArtistsPlayed}", appColors.textPrimary)
                                    WrappedMiniMetric("HI-RES", "${analytics.losslessPurityPercent}%", appColors.primary)
                                    WrappedMiniMetric("PEAK", analytics.peakListeningHourLabel.substringBefore(' '), appColors.secondary)
                                }
                            }
                        }
                    }

                    // Listening habit & consistency: streak, trailing 30-day window, 14-day activity
                    if (analytics.currentStreakDays > 0 || analytics.playsLast30Days > 0) {
                        item(key = "wrapped_listening_habit", contentType = "wrapped_habit") {
                            ListeningHabitCard(
                                currentStreakDays = analytics.currentStreakDays,
                                listeningDaysLast30 = analytics.listeningDaysLast30,
                                playsLast30Days = analytics.playsLast30Days,
                                minutesLast30Days = analytics.minutesLast30Days,
                                dailyPlaysLast14 = analytics.dailyPlaysLast14
                            )
                        }
                    }

                    // 2. #1 Most-Heard Track Spotlight
                    analytics.topTrack?.let { (topTrack, topTrackPlays) ->
                        item(key = "wrapped_most_heard_track", contentType = "wrapped_spotlight") {
                            MostHeardTrackSpotlightCard(
                                track = topTrack,
                                playCount = topTrackPlays,
                                onPlay = { viewModel.playTrack(topTrack) }
                            )
                        }
                    }

                    // 3. #1 Artist & #1 Genre / Album Highlights
                    item(key = "wrapped_top_highlights", contentType = "wrapped_highlights") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            analytics.topArtist?.let { artist ->
                                WrappedHighlightCard(
                                    label = "#1 TOP ARTIST",
                                    value = artist,
                                    meta = "${analytics.topArtistPlays} plays",
                                    icon = Icons.Default.Person,
                                    accent = appColors.primary,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            val secondLabel: String
                            val secondValue: String
                            val secondMeta: String
                            if (!analytics.topGenre.isNullOrBlank()) {
                                secondLabel = "#1 TOP GENRE"
                                secondValue = analytics.topGenre ?: ""
                                secondMeta = "${analytics.topGenrePlays} plays"
                            } else if (analytics.topAlbums.isNotEmpty()) {
                                val topAlb = analytics.topAlbums.first()
                                secondLabel = "#1 TOP ALBUM"
                                secondValue = topAlb.album
                                secondMeta = "${topAlb.totalPlays} plays"
                            } else {
                                secondLabel = "UNIQUE SONGS"
                                secondValue = "${analytics.uniqueTracksPlayed}"
                                secondMeta = "Tracks heard"
                            }
                            WrappedHighlightCard(
                                label = secondLabel,
                                value = secondValue,
                                meta = secondMeta,
                                icon = Icons.Default.AutoAwesome,
                                accent = appColors.secondary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // 4. Top 5 Most-Heard Songs (Expandable to Top 20)
                    if (analytics.topTracks.isNotEmpty()) {
                        item(key = "wrapped_top_tracks_header", contentType = "section_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (showAllTopTracks) {
                                        "TOP ${analytics.topTracks.size} MOST-HEARD SONGS"
                                    } else {
                                        "TOP 5 MOST-HEARD SONGS"
                                    },
                                    color = appColors.textSecondary,
                                    fontFamily = ObsidianTheme.monoFont,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.6.sp
                                )
                                if (analytics.topTracks.size > 5) {
                                    TextButton(
                                        onClick = { showAllTopTracks = !showAllTopTracks },
                                        modifier = Modifier.testTag("wrapped_toggle_all_tracks_btn")
                                    ) {
                                        Text(
                                            text = if (showAllTopTracks) "Top 5" else "Show All (${analytics.topTracks.size})",
                                            color = appColors.primary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        itemsIndexed(
                            items = displayedTracks,
                            key = { index, (track, _) ->
                                if (track.id > 0L) "top_track_${track.id}_$index" else "top_track_${track.title}_${track.artist}_$index"
                            },
                            contentType = { _, _ -> "wrapped_track_row" }
                        ) { index, (track, plays) ->
                            TrackStatItem(
                                rank = index + 1,
                                track = track,
                                playCount = plays,
                                onClick = { viewModel.playTrack(track) }
                            )
                        }
                    }

                    // 5. Top 5 Artists Ranking
                    if (topArtistEntries.isNotEmpty()) {
                        item(key = "wrapped_top_artists", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 ARTISTS",
                                entries = topArtistEntries
                            )
                        }
                    }

                    // 6. Top 5 Albums Ranking
                    if (topAlbumEntries.isNotEmpty()) {
                        item(key = "wrapped_top_albums", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 ALBUMS",
                                entries = topAlbumEntries
                            )
                        }
                    }

                    // 7. Top 5 Genres Ranking
                    if (topGenreEntries.isNotEmpty()) {
                        item(key = "wrapped_top_genres", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 GENRES",
                                entries = topGenreEntries
                            )
                        }
                    }

                    // 8. 24-Hour Listening Rhythm
                    if (analytics.hourlyDistribution.size == 24 && analytics.hourlyDistribution.any { it > 0 }) {
                        item(key = "wrapped_hourly_rhythm", contentType = "wrapped_hourly_chart") {
                            MornyeGlassSurface(
                                color = LocalMornyeTokens.current.glassSurfaceMedium,
                                shape = AnalyticsCardShape16,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "24-HOUR LISTENING RHYTHM",
                                            color = appColors.textSecondary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                        Text(
                                            text = "Peak ${analytics.peakListeningHourLabel}",
                                            color = appColors.primary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    val barColor = appColors.primary
                                    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                                    Canvas(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(68.dp)
                                    ) {
                                        val maxVal = (analytics.hourlyDistribution.maxOrNull() ?: 1).coerceAtLeast(1)
                                        val slotW = size.width / 24f
                                        val barW = (slotW * 0.64f).coerceAtLeast(3f)
                                        for (hr in 0 until 24) {
                                            val v = analytics.hourlyDistribution[hr]
                                            val frac = (v.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
                                            val barH = size.height * frac
                                            val x = hr * slotW + (slotW - barW) * 0.5f
                                            drawRoundRect(
                                                color = trackColor,
                                                topLeft = Offset(x, 0f),
                                                size = Size(barW, size.height),
                                                cornerRadius = AnalyticsHourlyBarCorner
                                            )
                                            if (v > 0) {
                                                drawRoundRect(
                                                    color = barColor,
                                                    topLeft = Offset(x, size.height - barH),
                                                    size = Size(barW, barH),
                                                    cornerRadius = AnalyticsHourlyBarCorner
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        AnalyticsHourlyAxisLabels.forEach { label ->
                                            Text(
                                                text = label,
                                                color = appColors.textMuted,
                                                fontFamily = ObsidianTheme.monoFont,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 9. Share Wrapped CTA
                    item(key = "wrapped_share_cta", contentType = "wrapped_share_cta") {
                        Button(
                            onClick = shareWrappedSummary,
                            shape = AnalyticsCardShape16,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = onPrimaryContrast
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("wrapped_share_cta_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Share My ${selectedPeriod.label} Wrapped",
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WrappedMiniMetric(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    val appColors = ObsidianTheme.colors
    Column {
        Text(
            text = label,
            color = appColors.textMuted,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = value,
            color = valueColor,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun ListeningHabitCard(
    currentStreakDays: Int,
    listeningDaysLast30: Int,
    playsLast30Days: Int,
    minutesLast30Days: Long,
    dailyPlaysLast14: List<Int>
) {
    val appColors = ObsidianTheme.colors
    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceMedium,
        shape = AnalyticsSpotlightShape20,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wrapped_listening_habit_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LISTENING HABIT",
                    color = appColors.textSecondary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "TRAILING 30 DAYS",
                    color = appColors.textMuted,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(appColors.goldAccent.copy(alpha = 0.16f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = appColors.goldAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = if (currentStreakDays == 1) "1 day" else "$currentStreakDays days",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "CURRENT STREAK",
                            color = appColors.textMuted,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = ListeningAnalyticsAndFolderManager.formatListeningDuration(minutesLast30Days),
                        color = appColors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "LISTENED",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(modifier = Modifier.fillMaxWidth()) {
                WrappedMiniMetric("PLAYS · 30D", "$playsLast30Days", appColors.textPrimary)
                Spacer(modifier = Modifier.weight(1f))
                WrappedMiniMetric("ACTIVE DAYS · 30D", "$listeningDaysLast30", appColors.textPrimary)
                Spacer(modifier = Modifier.weight(1f))
                WrappedMiniMetric("TODAY", "${dailyPlaysLast14.lastOrNull() ?: 0}", appColors.secondary)
            }

            if (dailyPlaysLast14.any { it > 0 }) {
                val maxDay = (dailyPlaysLast14.maxOrNull() ?: 1).coerceAtLeast(1)
                val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                // Static bars: no entrance animation, so reduced-motion users see the same chart.
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                ) {
                    val slotW = size.width / dailyPlaysLast14.size
                    val barW = (slotW * 0.62f).coerceAtLeast(3f)
                    for (i in dailyPlaysLast14.indices) {
                        val v = dailyPlaysLast14[i]
                        val x = i * slotW + (slotW - barW) * 0.5f
                        drawRoundRect(
                            color = trackColor,
                            topLeft = Offset(x, 0f),
                            size = Size(barW, size.height),
                            cornerRadius = AnalyticsHourlyBarCorner
                        )
                        if (v > 0) {
                            val barH = size.height * (v.toFloat() / maxDay.toFloat()).coerceIn(0.1f, 1f)
                            drawRoundRect(
                                color = if (i == dailyPlaysLast14.lastIndex) appColors.goldAccent else appColors.primary,
                                topLeft = Offset(x, size.height - barH),
                                size = Size(barW, barH),
                                cornerRadius = AnalyticsHourlyBarCorner
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "14 DAYS AGO",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.sp
                    )
                    Text(
                        text = "TODAY",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun MostHeardTrackSpotlightCard(
    track: DownloadedTrack,
    playCount: Int,
    onPlay: () -> Unit
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val estMinutes = ((track.durationSeconds.coerceAtLeast(60).toLong() * playCount) / 60L).coerceAtLeast(1L)

    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceHigh,
        borderColor = appColors.goldAccent.copy(alpha = 0.42f),
        shape = AnalyticsSpotlightShape20,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .testTag("wrapped_most_heard_track_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.EmojiEvents,
                        contentDescription = null,
                        tint = appColors.goldAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "#1 MOST-HEARD SONG",
                        color = appColors.goldAccent,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
                Surface(
                    color = appColors.goldAccent.copy(alpha = 0.16f),
                    shape = AnalyticsBadgeShape8
                ) {
                    Text(
                        text = "$playCount plays · ${estMinutes}m",
                        color = appColors.goldAccent,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .graphicsLayer {
                            shape = AnalyticsThumbShape12
                            clip = true
                        }
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (com.anuj.obsidian.ui.components.hasRealArtwork(track)) {
                        AsyncImage(
                            model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                coil.request.ImageRequest.Builder(context)
                                    .data(track)
                                    .size(200)
                                    .allowRgb565(true)
                                    .crossfade(false)
                                    .build()
                            },
                            contentDescription = track.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        com.anuj.obsidian.ui.components.TrackArtworkPlaceholder(
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 12.dp,
                            iconSize = 26.dp
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        color = appColors.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (track.album.isNotBlank() && !track.album.equals("Unknown Album", ignoreCase = true)) {
                        Text(
                            text = track.album,
                            color = appColors.textMuted,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                FilledIconButton(
                    onClick = onPlay,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = appColors.primary,
                        contentColor = computeContrastOnColor(appColors.primary)
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("wrapped_play_top_track_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play most-heard song"
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedHighlightCard(
    label: String,
    value: String,
    meta: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceMedium,
        shape = AnalyticsCardShape16,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = label,
                    color = appColors.textMuted,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                    maxLines = 1
                )
            }
            Text(
                text = value,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = meta,
                color = accent,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WrappedRankedBarCard(
    header: String,
    entries: List<Triple<String, Int, String>>
) {
    val appColors = ObsidianTheme.colors
    val maxPlays = (entries.firstOrNull()?.second?.toFloat() ?: 1f).coerceAtLeast(1f)

    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceMedium,
        shape = AnalyticsCardShape16,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Text(
                text = header,
                color = appColors.textSecondary,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            entries.forEachIndexed { idx, (name, count, subtitle) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                color = if (idx == 0) appColors.goldAccent else appColors.textMuted,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = name,
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = subtitle,
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val targetProgress = (count / maxPlays).coerceIn(0.05f, 1f)
                    val animatedProgress by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = targetProgress,
                        animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringProgress,
                        label = "wrapped_bar_${header}_$idx"
                    )
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(AnalyticsBarClipShape3),
                        color = if (idx == 0) appColors.primary else appColors.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackStatItem(
    rank: Int,
    track: DownloadedTrack,
    playCount: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    MornyeGlassSurface(
        color = if (rank == 1) LocalMornyeTokens.current.glassSurfaceHigh else LocalMornyeTokens.current.glassSurfaceMedium,
        borderColor = if (rank == 1) appColors.goldAccent.copy(alpha = 0.35f) else null,
        shape = AnalyticsCardShape16,
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("wrapped_track_rank_$rank")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = if (rank == 1) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                shape = CircleShape,
                modifier = Modifier.size(30.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "$rank",
                        color = if (rank == 1) appColors.primary else appColors.textSecondary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(46.dp)
                    .graphicsLayer {
                        shape = AnalyticsRowThumbShape9
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
                contentAlignment = Alignment.Center
            ) {
                if (com.anuj.obsidian.ui.components.hasRealArtwork(track)) {
                    AsyncImage(
                        model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                            coil.request.ImageRequest.Builder(context)
                                .data(track)
                                .memoryCacheKey("analytics_${track.id}_${track.albumArtUrl.hashCode()}")
                                .size(160)
                                .allowRgb565(true)
                                .precision(coil.size.Precision.INEXACT)
                                .crossfade(false)
                                .build()
                        },
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    com.anuj.obsidian.ui.components.TrackArtworkPlaceholder(
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 9.dp,
                        iconSize = 20.dp
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                val isHiRes = track.sampleRate.contains("96") || track.sampleRate.contains("192")
                FormatChip(
                    text = track.format.ifBlank { "AUDIO" },
                    color = if (isHiRes) appColors.goldAccent else appColors.primary
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "$playCount plays",
                    color = appColors.primary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
