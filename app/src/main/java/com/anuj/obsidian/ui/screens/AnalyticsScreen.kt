package com.anuj.obsidian.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.WrappedPeriod
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.mornye.MornyeGlassSurface
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.viewmodel.AnalyticsViewModel
import java.util.Locale

private val AnalyticsPillShape = RoundedCornerShape(DesignTokens.Radius.control)
private val AnalyticsHeroShape = RoundedCornerShape(DesignTokens.Radius.card)
private val AnalyticsSpotlightShape = RoundedCornerShape(DesignTokens.Radius.card)
private val AnalyticsCardShape = RoundedCornerShape(DesignTokens.Radius.card)
private val AnalyticsThumbShape = RoundedCornerShape(DesignTokens.Radius.chip)
private val AnalyticsRowThumbShape = RoundedCornerShape(DesignTokens.Radius.chip)
private val AnalyticsBadgeShape = CircleShape
private val AnalyticsHourlyAxisLabels = listOf("00:00", "06:00", "12:00", "18:00", "23:00")
/** Tabular figures keep counters from jittering as values change. */
private val TabularFigures = TextStyle(fontFeatureSettings = "tnum")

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
    var showAllTopTracks by remember { mutableStateOf(false) }
    var showWrappedStory by rememberSaveable { mutableStateOf(false) }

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
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${selectedPeriod.label.uppercase(Locale.ROOT)} · 100% ON-DEVICE",
                            color = appColors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = DesignTokens.Type.micro,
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
                                tint = appColors.textPrimary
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
            // Period Selector Pills (Always accessible, one animated indicator)
            WrappedPeriodSelector(
                selectedPeriod = selectedPeriod,
                onSelect = analyticsViewModel::selectPeriod
            )

            if (!analytics.hasEnoughData) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(DesignTokens.Spacing.xxl),
                    contentAlignment = Alignment.Center
                ) {
                    com.anuj.obsidian.ui.components.ObsidianEmptyState(
                        icon = Icons.Default.Analytics,
                        title = "No ${selectedPeriod.label} Listening History Yet",
                        subtitle = "Play something in Auvelis and your listening time, top songs, artists and genres appear here - measured on your device, never in the cloud.",
                        actionLabel = "Explore Music Library",
                        actionIcon = Icons.Default.LibraryMusic,
                        onActionClick = onBack,
                        modifier = Modifier.testTag("analytics_explore_library_btn")
                    )
                }
            } else {
                // Derived, not recomputed per frame: the expansion toggle and period data are the only inputs.
                val displayedTracks by remember(analytics.topTracks) {
                    derivedStateOf {
                        if (showAllTopTracks) analytics.topTracks else analytics.topTracks.take(5)
                    }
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
                val peakHourShort = remember(analytics.peakListeningHourLabel) {
                    analytics.peakListeningHourLabel.substringBefore(' ')
                }

                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 960.dp)
                        .fillMaxSize()
                        .padding(horizontal = DesignTokens.Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg),
                    contentPadding = PaddingValues(
                        top = DesignTokens.Spacing.sm,
                        // Clear the mini player + nav dock overlays so the share CTA is never hidden.
                        bottom = 120.dp
                    )
                ) {
                    // 1. Hero Wrapped Summary Card
                    item(key = "wrapped_hero_banner", contentType = "wrapped_hero") {
                        val heroGlow = remember(appColors.primary) {
                            Brush.verticalGradient(
                                listOf(appColors.primary.copy(alpha = 0.20f), Color.Transparent)
                            )
                        }
                        MornyeGlassSurface(
                            shape = AnalyticsHeroShape,
                            color = mornyeTokens.glassSurfaceHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .staggeredListItemEnter(index = 0)
                                .testTag("wrapped_hero_card")
                        ) {
                            // Gradient hero: an accent scrim that fades into the glass.
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .drawBehind { drawRect(heroGlow) }
                            )
                            Column(
                                modifier = Modifier.padding(DesignTokens.Spacing.xl),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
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
                                        fontSize = DesignTokens.Type.caption,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.1.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (analytics.personaTitle.isNotBlank()) {
                                        Surface(
                                            color = appColors.primary.copy(alpha = 0.16f),
                                            shape = CircleShape
                                        ) {
                                            Text(
                                                text = analytics.personaTitle,
                                                color = appColors.primary,
                                                fontFamily = ObsidianTheme.monoFont,
                                                fontSize = DesignTokens.Type.micro,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(
                                                    horizontal = DesignTokens.Spacing.sm,
                                                    vertical = DesignTokens.Spacing.xs
                                                )
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = formattedDuration,
                                            color = appColors.textPrimary,
                                            fontFamily = ObsidianTheme.displayFont,
                                            fontSize = 28.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = (-0.5).sp,
                                            style = TabularFigures,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Total Listened (${analytics.totalListeningDurationMinutes} mins)",
                                            color = appColors.textSecondary,
                                            fontSize = DesignTokens.Type.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(DesignTokens.Spacing.md))

                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "${analytics.totalPlays}",
                                            color = appColors.primary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = 28.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = (-0.5).sp,
                                            style = TabularFigures,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Total Heard Count",
                                            color = appColors.textSecondary,
                                            fontSize = DesignTokens.Type.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                HorizontalDivider(color = mornyeTokens.dividerHairline)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    WrappedMiniMetric("SONGS", "${analytics.uniqueTracksPlayed}", appColors.textPrimary)
                                    WrappedMiniMetric("ARTISTS", "${analytics.uniqueArtistsPlayed}", appColors.textPrimary)
                                    WrappedMiniMetric("PEAK", peakHourShort, appColors.textPrimary)
                                    PurityRing(percent = analytics.losslessPurityPercent)
                                }

                                if (analytics.personaSubtitle.isNotBlank()) {
                                    Text(
                                        text = analytics.personaSubtitle,
                                        color = appColors.textSecondary,
                                        fontSize = DesignTokens.Type.caption,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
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
                                dailyPlaysLast14 = analytics.dailyPlaysLast14,
                                modifier = Modifier.staggeredListItemEnter(index = 1)
                            )
                        }
                    }

                    // 1b. Most played, one by one - Mornye Wrapped story treatment, embedded as a card.
                    if (analytics.topTracks.isNotEmpty()) {
                        item(key = "wrapped_most_played_story", contentType = "wrapped_story") {
                            MostPlayedStoryCard(
                                tracks = analytics.topTracks.take(10),
                                onPlay = { played -> viewModel.playTrack(played) },
                                modifier = Modifier.staggeredListItemEnter(index = 2)
                            )
                        }
                    }

                    // 2. #1 Most-Heard Track Spotlight
                    analytics.topTrack?.let { (topTrack, topTrackPlays) ->
                        item(key = "wrapped_most_heard_track", contentType = "wrapped_spotlight") {
                            MostHeardTrackSpotlightCard(
                                track = topTrack,
                                playCount = topTrackPlays,
                                onPlay = { viewModel.playTrack(topTrack) },
                                modifier = Modifier.staggeredListItemEnter(index = 2)
                            )
                        }
                    }

                    // 3. #1 Artist & #1 Genre / Album Highlights
                    item(key = "wrapped_top_highlights", contentType = "wrapped_highlights") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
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
                                accent = appColors.textSecondary,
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
                                    fontSize = DesignTokens.Type.caption,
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
                                            fontSize = DesignTokens.Type.caption,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        itemsIndexed(
                            items = displayedTracks,
                            // Stable across the Top 5 <-> Show All expansion: identity, not position.
                            key = { _, (track, _) ->
                                "top_track_${track.id}_${track.title}_${track.artist}"
                            },
                            contentType = { index, _ ->
                                if (index < 3) "wrapped_track_row_top3" else "wrapped_track_row"
                            }
                        ) { index, (track, plays) ->
                            TrackStatItem(
                                rank = index + 1,
                                track = track,
                                playCount = plays,
                                modifier = Modifier.staggeredListItemEnter(
                                    index = 4 + index
                                ),
                                onClick = { viewModel.playTrack(track) }
                            )
                        }
                    }

                    // 5. Top 5 Artists Ranking
                    if (topArtistEntries.isNotEmpty()) {
                        item(key = "wrapped_top_artists", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 ARTISTS",
                                entries = topArtistEntries,
                                modifier = Modifier.staggeredListItemEnter(index = 5)
                            )
                        }
                    }

                    // 6. Top 5 Albums Ranking
                    if (topAlbumEntries.isNotEmpty()) {
                        item(key = "wrapped_top_albums", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 ALBUMS",
                                entries = topAlbumEntries,
                                modifier = Modifier.staggeredListItemEnter(index = 6)
                            )
                        }
                    }

                    // 7. Top 5 Genres Ranking
                    if (topGenreEntries.isNotEmpty()) {
                        item(key = "wrapped_top_genres", contentType = "wrapped_ranked_card") {
                            WrappedRankedBarCard(
                                header = "TOP 5 GENRES",
                                entries = topGenreEntries,
                                modifier = Modifier.staggeredListItemEnter(index = 7)
                            )
                        }
                    }

                    // 8. 24-Hour Listening Rhythm
                    if (analytics.hourlyDistribution.size == 24 && analytics.hourlyDistribution.any { it > 0 }) {
                        item(key = "wrapped_hourly_rhythm", contentType = "wrapped_hourly_chart") {
                            val reducedMotion = isObsidianReducedMotion()
                            // Bars grow once in the draw phase; geometry stays cached, no recomposition per frame.
                            val growth = remember { Animatable(if (reducedMotion) 1f else 0f) }
                            LaunchedEffect(reducedMotion) {
                                if (reducedMotion) {
                                    growth.snapTo(1f)
                                } else {
                                    growth.animateTo(1f, MotionSpec.SpringProgress)
                                }
                            }
                            MornyeGlassSurface(
                                color = LocalMornyeTokens.current.glassSurfaceMedium,
                                shape = AnalyticsCardShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .staggeredListItemEnter(index = 8)
                            ) {
                                Column(modifier = Modifier.padding(DesignTokens.Spacing.lg)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "24-HOUR LISTENING RHYTHM",
                                            color = appColors.textSecondary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = DesignTokens.Type.caption,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                        Text(
                                            text = "Peak ${analytics.peakListeningHourLabel}",
                                            color = appColors.primary,
                                            fontFamily = ObsidianTheme.monoFont,
                                            fontSize = DesignTokens.Type.micro,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.sm))
                                    val barColor = appColors.primary
                                    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)
                                    // Normalize once per data revision; the draw block only reads cached floats.
                                    val hourlyFractions = remember(analytics.hourlyDistribution) {
                                        val distribution = analytics.hourlyDistribution
                                        val maxVal = (distribution.maxOrNull() ?: 1).coerceAtLeast(1)
                                        FloatArray(24) { hr ->
                                            val v = distribution[hr]
                                            if (v <= 0) 0f else (v.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
                                        }
                                    }
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(68.dp)
                                            .drawWithCache {
                                                val slotW = size.width / 24f
                                                val barW = (slotW * 0.64f).coerceAtLeast(3f)
                                                val inset = (slotW - barW) * 0.5f
                                                val fullHeight = size.height
                                                val xs = FloatArray(24) { it * slotW + inset }
                                                val heights = FloatArray(24) { hourlyFractions[it] * fullHeight }
                                                val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                                                onDrawBehind {
                                                    val grow = growth.value
                                                    for (hr in 0 until 24) {
                                                        drawRoundRect(
                                                            color = trackColor,
                                                            topLeft = Offset(xs[hr], 0f),
                                                            size = Size(barW, fullHeight),
                                                            cornerRadius = radius
                                                        )
                                                        val grownHeight = heights[hr] * grow
                                                        if (grownHeight > 0f) {
                                                            drawRoundRect(
                                                                color = barColor,
                                                                topLeft = Offset(xs[hr], fullHeight - grownHeight),
                                                                size = Size(barW, grownHeight),
                                                                cornerRadius = radius
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                    )
                                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.xs))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        AnalyticsHourlyAxisLabels.forEach { label ->
                                            Text(
                                                text = label,
                                                color = appColors.textMuted,
                                                fontFamily = ObsidianTheme.monoFont,
                                                fontSize = DesignTokens.Type.micro
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 9. Play Recap - the entry into the full-screen Wrapped story.
                    item(key = "wrapped_story_entry", contentType = "wrapped_story_entry") {
                        OutlinedButton(
                            onClick = { showWrappedStory = true },
                            shape = AnalyticsCardShape,
                            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .staggeredListItemEnter(index = 9)
                                .testTag("wrapped_play_recap_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                            Text(
                                text = "Play Recap",
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // 9. Share Wrapped CTA - the one primary action of the screen.
                    item(key = "wrapped_share_cta", contentType = "wrapped_share_cta") {
                        Button(
                            onClick = shareWrappedSummary,
                            shape = AnalyticsCardShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = onPrimaryContrast
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .staggeredListItemEnter(index = 9)
                                .testTag("wrapped_share_cta_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                            Text(
                                text = "Share My ${selectedPeriod.label} Wrapped",
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWrappedStory && analytics.hasEnoughData) {
        Dialog(
            onDismissRequest = { showWrappedStory = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            WrappedStoryScreen(
                summary = analytics,
                onClose = { showWrappedStory = false },
                onShare = shareWrappedSummary,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun WrappedPeriodSelector(
    selectedPeriod: WrappedPeriod,
    onSelect: (WrappedPeriod) -> Unit
) {
    val appColors = ObsidianTheme.colors
    val onPrimaryContrast = remember(appColors.primary) { computeContrastOnColor(appColors.primary) }
    val reducedMotion = isObsidianReducedMotion()
    val periods = WrappedPeriod.entries
    val selectedIndex = periods.indexOf(selectedPeriod).coerceAtLeast(0)
    // One indicator animates between pills; the pills themselves only swap text color.
    val indicatorPosition by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reducedMotion) snap() else MotionSpec.SpringSmooth,
        label = "wrapped_period_indicator"
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.sm)
            .height(48.dp)
    ) {
        val gap = DesignTokens.Spacing.sm
        val count = periods.size
        val pillWidth = (maxWidth - gap * (count - 1).toFloat()) / count.toFloat()
        Box(
            modifier = Modifier
                .width(pillWidth)
                .fillMaxHeight()
                // Draw-phase read: the indicator slides without recomposing the row.
                .graphicsLayer {
                    translationX = indicatorPosition * (pillWidth + gap).toPx()
                }
                .clip(AnalyticsPillShape)
                .background(appColors.primary)
        )
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            periods.forEach { period ->
                val isSelected = period == selectedPeriod
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(AnalyticsPillShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { onSelect(period) }
                        )
                        .testTag("wrapped_period_${period.name.lowercase(Locale.ROOT)}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = period.label,
                        color = if (isSelected) onPrimaryContrast else appColors.textSecondary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.caption,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedMiniMetric(label: String, value: String, valueColor: Color) {
    val appColors = ObsidianTheme.colors
    Column {
        Text(
            text = label,
            color = appColors.textMuted,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = value,
            color = valueColor,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.headline,
            fontWeight = FontWeight.ExtraBold,
            style = TabularFigures
        )
    }
}

/** Radial Hi-Res share: one arc, geometry cached per size, draw-phase growth. */
@Composable
private fun PurityRing(percent: Int) {
    val appColors = ObsidianTheme.colors
    val safePercent = percent.coerceIn(0, 100)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)
    val reducedMotion = isObsidianReducedMotion()
    val growth = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) growth.snapTo(1f) else growth.animateTo(1f, MotionSpec.SpringProgress)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            Spacer(
                modifier = Modifier
                    .size(40.dp)
                    .drawWithCache {
                        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                        val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
                        val topLeft = Offset(stroke.width / 2f, stroke.width / 2f)
                        val sweep = safePercent / 100f * 360f
                        onDrawBehind {
                            drawArc(
                                color = trackColor,
                                startAngle = -90f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = stroke
                            )
                            val grownSweep = sweep * growth.value
                            if (grownSweep > 0f) {
                                drawArc(
                                    color = appColors.primary,
                                    startAngle = -90f,
                                    sweepAngle = grownSweep,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = stroke
                                )
                            }
                        }
                    }
            )
            Text(
                text = "$safePercent%",
                color = appColors.primary,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = DesignTokens.Type.caption,
                fontWeight = FontWeight.ExtraBold,
                style = TabularFigures
            )
        }
        Text(
            text = "HI-RES",
            color = appColors.textMuted,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ListeningHabitCard(
    currentStreakDays: Int,
    listeningDaysLast30: Int,
    playsLast30Days: Int,
    minutesLast30Days: Long,
    dailyPlaysLast14: List<Int>,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val listenedLabel = remember(minutesLast30Days) {
        ListeningAnalyticsAndFolderManager.formatListeningDuration(minutesLast30Days)
    }
    val dailyMax = remember(dailyPlaysLast14) {
        (dailyPlaysLast14.maxOrNull() ?: 1).coerceAtLeast(1)
    }
    val hasDailyActivity = remember(dailyPlaysLast14) { dailyPlaysLast14.any { it > 0 } }
    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceMedium,
        shape = AnalyticsSpotlightShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("wrapped_listening_habit_card")
    ) {
        Column(
            modifier = Modifier.padding(DesignTokens.Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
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
                    fontSize = DesignTokens.Type.caption,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "TRAILING 30 DAYS",
                    color = appColors.textMuted,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = DesignTokens.Type.micro,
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
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(appColors.primary.copy(alpha = 0.16f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = if (currentStreakDays == 1) "1 day" else "$currentStreakDays days",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.4).sp,
                            style = TabularFigures
                        )
                        Text(
                            text = "CURRENT STREAK",
                            color = appColors.textMuted,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = DesignTokens.Type.micro,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = listenedLabel,
                        color = appColors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.headline,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "LISTENED",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                }
            }

            HorizontalDivider(color = LocalMornyeTokens.current.dividerHairline)

            Row(modifier = Modifier.fillMaxWidth()) {
                WrappedMiniMetric("PLAYS · 30D", "$playsLast30Days", appColors.textPrimary)
                Spacer(modifier = Modifier.weight(1f))
                WrappedMiniMetric("ACTIVE DAYS · 30D", "$listeningDaysLast30", appColors.textPrimary)
                Spacer(modifier = Modifier.weight(1f))
                WrappedMiniMetric("TODAY", "${dailyPlaysLast14.lastOrNull() ?: 0}", appColors.primary)
            }

            if (hasDailyActivity) {
                val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)
                val todayColor = appColors.primary
                val pastColor = appColors.primary.copy(alpha = 0.55f)
                // Static bars with cached geometry: reduced-motion users see the same chart, no per-frame work.
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .drawWithCache {
                            val count = dailyPlaysLast14.size
                            val slotW = size.width / count
                            val barW = (slotW * 0.62f).coerceAtLeast(3f)
                            val inset = (slotW - barW) * 0.5f
                            val fullHeight = size.height
                            val xs = FloatArray(count) { it * slotW + inset }
                            val heights = FloatArray(count) { i ->
                                val v = dailyPlaysLast14[i]
                                if (v <= 0) 0f else fullHeight * (v.toFloat() / dailyMax.toFloat()).coerceIn(0.1f, 1f)
                            }
                            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                            onDrawBehind {
                                for (i in 0 until count) {
                                    drawRoundRect(
                                        color = trackColor,
                                        topLeft = Offset(xs[i], 0f),
                                        size = Size(barW, fullHeight),
                                        cornerRadius = radius
                                    )
                                    if (heights[i] > 0f) {
                                        drawRoundRect(
                                            color = if (i == count - 1) todayColor else pastColor,
                                            topLeft = Offset(xs[i], fullHeight - heights[i]),
                                            size = Size(barW, heights[i]),
                                            cornerRadius = radius
                                        )
                                    }
                                }
                            }
                        }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "14 DAYS AGO",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro
                    )
                    Text(
                        text = "TODAY",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro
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
    onPlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val estMinutes = ((track.durationSeconds.coerceAtLeast(60).toLong() * playCount) / 60L).coerceAtLeast(1L)

    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceHigh,
        borderColor = appColors.goldAccent.copy(alpha = DesignTokens.Alpha.glassSoft),
        shape = AnalyticsSpotlightShape,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .testTag("wrapped_most_heard_track_card")
    ) {
        Column(
            modifier = Modifier.padding(DesignTokens.Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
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
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
                Surface(
                    color = appColors.goldAccent.copy(alpha = 0.16f),
                    shape = AnalyticsBadgeShape
                ) {
                    Text(
                        text = "$playCount plays · ${estMinutes}m",
                        color = appColors.goldAccent,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(
                            horizontal = DesignTokens.Spacing.sm,
                            vertical = DesignTokens.Spacing.xxs
                        )
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .graphicsLayer {
                            shape = AnalyticsThumbShape
                            clip = true
                        }
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)),
                    contentAlignment = Alignment.Center
                ) {
                    if (com.anuj.obsidian.ui.components.hasRealArtwork(track)) {
                        AsyncImage(
                            model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                coil.request.ImageRequest.Builder(context)
                                    .data(track)
                                    // Role-suffixed key: rows/hero decode at different sizes and
                                    // must not share one bitmap (interceptor prefix still matches).
                                    .memoryCacheKey("analytics_spotlight_${track.id}_${track.albumArtUrl.hashCode()}")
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
                            cornerRadius = DesignTokens.Radius.chip,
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
                        fontSize = DesignTokens.Type.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (track.album.isNotBlank() && !track.album.equals("Unknown Album", ignoreCase = true)) {
                        Text(
                            text = track.album,
                            color = appColors.textMuted,
                            fontSize = DesignTokens.Type.caption,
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

/**
 * Most-played tracks one by one, after Mornye's Wrapped top-track slide: segmented story
 * progress on top, eyebrow, big centered artwork, large title, artist, and a plays/minutes
 * pill. Prev/next chevrons (and tapping a segment) move through the ranking; the track
 * itself plays on artwork/play tap. Manual only - no auto-advance timer in an embedded card.
 */
@Composable
private fun MostPlayedStoryCard(
    tracks: List<Pair<DownloadedTrack, Int>>,
    onPlay: (DownloadedTrack) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tracks.isEmpty()) return
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val reducedMotion = isObsidianReducedMotion()
    var index by rememberSaveable(tracks) { mutableIntStateOf(0) }
    var direction by remember { mutableIntStateOf(1) }
    val clampedIndex = index.coerceIn(0, tracks.lastIndex)
    val track = tracks[clampedIndex].first
    val accent = if (clampedIndex == 0) appColors.goldAccent else appColors.primary

    fun goTo(target: Int) {
        val next = target.coerceIn(0, tracks.lastIndex)
        if (next == clampedIndex) return
        direction = if (next > clampedIndex) 1 else -1
        index = next
    }

    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceHigh,
        borderColor = accent.copy(alpha = 0.35f),
        shape = AnalyticsSpotlightShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("wrapped_most_played_story_card")
    ) {
        BoxWithConstraints(modifier = Modifier.padding(DesignTokens.Spacing.lg)) {
            val artSize = (maxWidth * 0.62f).coerceIn(132.dp, 200.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Story progress segments: tap a segment to jump to that rank.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)
                ) {
                    tracks.forEachIndexed { segmentIndex, _ ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .height(28.dp)
                                .clickable { goTo(segmentIndex) },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (segmentIndex <= clampedIndex) accent
                                        else Color.White.copy(alpha = 0.18f)
                                    )
                            )
                        }
                    }
                }

                Text(
                    text = "#${clampedIndex + 1} MOST PLAYED",
                    color = accent,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = DesignTokens.Type.micro,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )

                AnimatedContent(
                    targetState = clampedIndex,
                    transitionSpec = {
                        if (reducedMotion) {
                            (fadeIn(snap()) togetherWith fadeOut(snap()))
                                .using(SizeTransform(clip = false) { _, _ -> snap() })
                        } else {
                            val slideIn = slideInHorizontally(MotionSpec.SpringSmoothIntOffset) { width ->
                                if (direction >= 0) width / 3 else -width / 3
                            }
                            val slideOut = slideOutHorizontally(MotionSpec.SpringSmoothIntOffset) { width ->
                                if (direction >= 0) -width / 3 else width / 3
                            }
                            ((slideIn + fadeIn(MotionSpec.TweenQuick)) togetherWith
                                (slideOut + fadeOut(MotionSpec.TweenQuick)))
                                .using(SizeTransform(clip = false) { _, _ -> snap() })
                        }
                    },
                    label = "wrapped_most_played_story",
                    modifier = Modifier.fillMaxWidth()
                ) { page ->
                    val pageTrack = tracks[page].first
                    val pagePlays = tracks[page].second
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(artSize)
                                .clip(AnalyticsSpotlightShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft))
                                .border(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline), AnalyticsSpotlightShape)
                                .clickable { onPlay(pageTrack) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (com.anuj.obsidian.ui.components.hasRealArtwork(pageTrack)) {
                                AsyncImage(
                                    model = remember(pageTrack.id, pageTrack.albumArtUrl, pageTrack.localFilePath) {
                                        coil.request.ImageRequest.Builder(context)
                                            .data(pageTrack)
                                            // Role-suffixed key (see spotlight call site above).
                                            .memoryCacheKey("analytics_story_${pageTrack.id}_${pageTrack.albumArtUrl.hashCode()}")
                                            .size(400)
                                            .allowRgb565(true)
                                            .crossfade(false)
                                            .build()
                                    },
                                    contentDescription = pageTrack.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                com.anuj.obsidian.ui.components.TrackArtworkPlaceholder(
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = DesignTokens.Radius.card,
                                    iconSize = 44.dp
                                )
                            }
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xxs)
                        ) {
                            Text(
                                text = pageTrack.title.ifBlank { "Unknown Track" },
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.display,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Text(
                                text = pageTrack.artist.ifBlank { "Unknown Artist" },
                                color = appColors.textSecondary,
                                fontSize = DesignTokens.Type.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                        Surface(color = accent.copy(alpha = 0.16f), shape = CircleShape) {
                            Text(
                                text = "$pagePlays plays · ${((pageTrack.durationSeconds.coerceAtLeast(60).toLong() * pagePlays) / 60L).coerceAtLeast(1L)} mins",
                                color = accent,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = DesignTokens.Type.caption,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(
                                    horizontal = DesignTokens.Spacing.md,
                                    vertical = DesignTokens.Spacing.xs
                                )
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { goTo(clampedIndex - 1) },
                        enabled = clampedIndex > 0,
                        modifier = Modifier.size(48.dp).testTag("wrapped_story_prev_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowLeft,
                            contentDescription = "Previous most played song",
                            tint = if (clampedIndex > 0) appColors.textPrimary else appColors.textMuted
                        )
                    }
                    Text(
                        text = "${clampedIndex + 1} of ${tracks.size}",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold
                    )
                    FilledIconButton(
                        onClick = { onPlay(track) },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = appColors.primary,
                            contentColor = computeContrastOnColor(appColors.primary)
                        ),
                        modifier = Modifier.size(48.dp).testTag("wrapped_story_play_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play ${track.title}"
                        )
                    }
                    IconButton(
                        onClick = { goTo(clampedIndex + 1) },
                        enabled = clampedIndex < tracks.lastIndex,
                        modifier = Modifier.size(48.dp).testTag("wrapped_story_next_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowRight,
                            contentDescription = "Next most played song",
                            tint = if (clampedIndex < tracks.lastIndex) appColors.textPrimary else appColors.textMuted
                        )
                    }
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
        shape = AnalyticsCardShape,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(DesignTokens.Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)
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
                    fontSize = DesignTokens.Type.micro,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                    maxLines = 1
                )
            }
            Text(
                text = value,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = DesignTokens.Type.headline,
                fontWeight = FontWeight.Bold,
                style = TabularFigures,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = meta,
                color = accent,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = DesignTokens.Type.caption,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WrappedRankedBarCard(
    header: String,
    entries: List<Triple<String, Int, String>>,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    // Normalized once per data revision; the bars only read precomputed fractions.
    val fractions = remember(entries) {
        val maxPlays = (entries.maxOfOrNull { it.second }?.toFloat() ?: 1f).coerceAtLeast(1f)
        FloatArray(entries.size) { (entries[it].second / maxPlays).coerceIn(0.05f, 1f) }
    }
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)

    MornyeGlassSurface(
        color = LocalMornyeTokens.current.glassSurfaceMedium,
        shape = AnalyticsCardShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(DesignTokens.Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
        ) {
            Text(
                text = header,
                color = appColors.textSecondary,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = DesignTokens.Type.caption,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            entries.forEachIndexed { idx, (name, _, subtitle) ->
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                color = if (idx == 0) appColors.primary else appColors.textMuted,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = DesignTokens.Type.caption,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = name,
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                        Text(
                            text = subtitle,
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = DesignTokens.Type.micro,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    RankedBar(
                        fraction = fractions[idx],
                        activeColor = if (idx == 0) appColors.primary else appColors.primary.copy(alpha = 0.3f),
                        trackColor = trackColor
                    )
                }
            }
        }
    }
}

@Composable
private fun RankedBar(
    fraction: Float,
    activeColor: Color,
    trackColor: Color
) {
    // Static bar: geometry is read from the parameters, nothing is allocated per draw.
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, cornerRadius = radius)
        val activeWidth = size.width * fraction
        if (activeWidth > 0f) {
            drawRoundRect(
                color = activeColor,
                size = Size(activeWidth, size.height),
                cornerRadius = radius
            )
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
    val isTop3 = rank <= 3
    val medalColor = when (rank) {
        1 -> appColors.goldAccent
        2 -> appColors.textSecondary
        3 -> appColors.goldAccent.copy(alpha = 0.62f)
        else -> appColors.textMuted
    }
    val thumbSize = if (isTop3) 46.dp else 38.dp

    MornyeGlassSurface(
        color = if (isTop3) LocalMornyeTokens.current.glassSurfaceHigh else LocalMornyeTokens.current.glassSurfaceMedium,
        borderColor = if (rank == 1) appColors.goldAccent.copy(alpha = DesignTokens.Alpha.glassSoft) else null,
        shape = AnalyticsCardShape,
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("wrapped_track_rank_$rank")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (isTop3) DesignTokens.Spacing.md else DesignTokens.Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                if (isTop3) DesignTokens.Spacing.md else DesignTokens.Spacing.sm
            )
        ) {
            if (isTop3) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(medalColor.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$rank",
                        color = medalColor,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.headline,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            } else {
                Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "$rank",
                        color = appColors.textMuted,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(thumbSize)
                    .graphicsLayer {
                        shape = AnalyticsRowThumbShape
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft)),
                contentAlignment = Alignment.Center
            ) {
                if (com.anuj.obsidian.ui.components.hasRealArtwork(track)) {
                    AsyncImage(
                        model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                            coil.request.ImageRequest.Builder(context)
                                .data(track)
                                .memoryCacheKey("analytics_row_${track.id}_${track.albumArtUrl.hashCode()}")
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
                        cornerRadius = DesignTokens.Radius.chip,
                        iconSize = if (isTop3) 20.dp else 16.dp
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = if (isTop3) DesignTokens.Type.body else DesignTokens.Type.caption,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    color = appColors.textSecondary,
                    fontSize = if (isTop3) DesignTokens.Type.caption else DesignTokens.Type.micro,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                if (isTop3) {
                    val isHiRes = track.sampleRate.contains("96") || track.sampleRate.contains("192")
                    FormatChip(
                        text = track.format.ifBlank { "AUDIO" },
                        color = if (isHiRes) appColors.goldAccent else appColors.primary
                    )
                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
                }
                Text(
                    text = "$playCount plays",
                    color = if (isTop3) appColors.primary else appColors.textSecondary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = DesignTokens.Type.micro,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
