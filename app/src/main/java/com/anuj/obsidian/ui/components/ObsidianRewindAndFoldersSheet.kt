package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anuj.obsidian.ui.components.mornye.MornyeListeningStats
import com.anuj.obsidian.ui.components.mornye.MornyeRewind
import com.anuj.obsidian.ui.components.mornye.MornyeRewindStory
import com.anuj.obsidian.ui.components.mornye.MornyeStatsEntry
import com.anuj.obsidian.ui.components.mornye.RewindAlbumTotal
import com.anuj.obsidian.ui.components.mornye.RewindArtistTotal
import com.anuj.obsidian.ui.components.mornye.RewindTrack
import com.anuj.obsidian.ui.components.mornye.RewindTrackTotal
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import com.anuj.obsidian.data.repository.MusicDirectoryFolder
import com.anuj.obsidian.data.repository.RewindAnalyticsReport
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val RewindBarCornerRadius = CornerRadius(4f, 4f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsidianRewindSheet(
    libraryTracks: List<DownloadedTrack>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val useAsyncRewind = libraryTracks.size > 200
    val syncReport = remember(libraryTracks, useAsyncRewind) {
        if (useAsyncRewind) null else ListeningAnalyticsAndFolderManager.buildRewindReport(context, libraryTracks)
    }
    var asyncReport by remember {
        mutableStateOf(
            RewindAnalyticsReport(
                totalListeningMinutes = 0L,
                totalPlaysRecorded = 0,
                losslessPurityPercent = 100,
                personaTitle = "Calculating...",
                personaSubtitle = "Analyzing listening telemetry in background",
                hourlyDistribution = List(24) { 0 },
                topArtists = emptyList(),
                topAlbums = emptyList(),
                topGenres = emptyList(),
                peakHourLabel = "—"
            )
        )
    }
    LaunchedEffect(libraryTracks, useAsyncRewind) {
        if (useAsyncRewind) {
            asyncReport = withContext(Dispatchers.Default) {
                ListeningAnalyticsAndFolderManager.buildRewindReport(context, libraryTracks)
            }
        }
    }
    val report = syncReport ?: asyncReport

    var showStory by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    val storyRewind = remember(report) { report.toMornyeRewind() }
    if (showStory) {
        Dialog(
            onDismissRequest = { showStory = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            MornyeRewindStory(
                rewind = storyRewind,
                onClose = { showStory = false },
                onShare = {
                    val text = ListeningAnalyticsAndFolderManager.buildShareableWrappedText(
                        periodLabel = "All Time",
                        totalMinutes = report.totalListeningMinutes,
                        totalPlays = report.totalPlaysRecorded,
                        topArtist = report.topArtists.firstOrNull()?.first,
                        topTracks = report.topTracks.take(5).map { "${it.title} — ${it.artist}" to it.playCount }
                    )
                    val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "My Auvelis Wrapped")
                        putExtra(android.content.Intent.EXTRA_TEXT, text)
                    }
                    runCatching {
                        context.startActivity(android.content.Intent.createChooser(sendIntent, "Share Auvelis Wrapped"))
                    }
                }
            )
        }
    }
    if (showStats) {
        Dialog(
            onDismissRequest = { showStats = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(androidx.compose.material3.MaterialTheme.colorScheme.background)
            ) {
                MornyeListeningStats(
                    minutes = report.totalListeningMinutes.toInt(),
                    plays = report.totalPlaysRecorded,
                    modifier = Modifier.statusBarsPadding(),
                    onClose = { showStats = false },
                    uniqueTracks = report.uniqueTracksCount,
                    uniqueArtists = report.uniqueArtistsCount,
                    losslessPercent = report.losslessPurityPercent,
                    hourly = report.hourlyDistribution,
                    peakHourLabel = report.peakHourLabel,
                    topArtists = report.topArtists.map { (name, plays) ->
                        MornyeStatsEntry(name, value = "$plays plays")
                    },
                    topTracks = report.topTracks.map { track ->
                        MornyeStatsEntry(track.title, track.artist, value = "${track.playCount} plays")
                    },
                    topAlbums = report.topAlbums.map { (album, plays) ->
                        MornyeStatsEntry(album, value = "$plays plays")
                    },
                    topGenres = report.topGenres.map { (genre, plays) ->
                        MornyeStatsEntry(genre, value = "$plays plays")
                    }
                )
            }
        }
    }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("obsidian_rewind_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                            .background(colors.primary.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Insights,
                            contentDescription = "Auvelis Rewind",
                            tint = colors.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Auvelis Rewind • Studio Analytics",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Sound Without Compromise • Listening DNA",
                            fontSize = 12.sp,
                            color = colors.textSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (report.hasListeningData) {
                        MornyeIconButton(
                            onClick = { showStats = true },
                            modifier = Modifier.testTag("rewind_stats_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.BarChart,
                                contentDescription = "Auvelis listening statistics",
                                tint = colors.primary
                            )
                        }
                        MornyeIconButton(
                            onClick = { showStory = true },
                            modifier = Modifier.testTag("rewind_story_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play Auvelis Rewind story",
                                tint = colors.primary
                            )
                        }
                        MornyeIconButton(
                            onClick = {
                                val text = ListeningAnalyticsAndFolderManager.buildShareableWrappedText(
                                    periodLabel = "All Time",
                                    totalMinutes = report.totalListeningMinutes,
                                    totalPlays = report.totalPlaysRecorded,
                                    topArtist = report.topArtists.firstOrNull()?.first,
                                    topTracks = report.topTracks.take(5).map { "${it.title} — ${it.artist}" to it.playCount }
                                )
                                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_SUBJECT, "My Auvelis Wrapped")
                                    putExtra(android.content.Intent.EXTRA_TEXT, text)
                                }
                                runCatching {
                                    context.startActivity(android.content.Intent.createChooser(sendIntent, "Share Auvelis Wrapped"))
                                }
                            },
                            modifier = Modifier.testTag("share_rewind_sheet_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share Auvelis Wrapped",
                                tint = colors.primary
                            )
                        }
                    }
                    MornyeIconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_rewind_sheet_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Auvelis Rewind",
                            tint = colors.textMuted
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(440.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "rewind_archetype", contentType = "rewind_archetype") {
                    Surface(
                        color = Color.Transparent,
                        shape = ObsidianShapes.Dp16,
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = ObsidianShapes.Dp16,
                                containerColor = colors.surfaceCard,
                                borderColor = colors.primary.copy(alpha = 0.35f),
                                elevated = true,
                                accentTint = colors.primary,
                                accentBlend = 0.08f
                            )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "AUVELIS WRAPPED • LISTENER DNA",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = colors.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = report.personaTitle,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = colors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = report.personaSubtitle,
                                fontSize = 12.sp,
                                color = colors.textSecondary
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                RewindMetricTile(
                                    label = "TOTAL TIME",
                                    value = ListeningAnalyticsAndFolderManager.formatListeningDuration(report.totalListeningMinutes),
                                    countUpTarget = report.totalListeningMinutes,
                                    formatter = { ListeningAnalyticsAndFolderManager.formatListeningDuration(it) }
                                )
                                RewindMetricTile(
                                    label = "HEARD COUNT",
                                    value = "${report.totalPlaysRecorded}",
                                    countUpTarget = report.totalPlaysRecorded.toLong()
                                )
                                RewindMetricTile(
                                    label = "HI-RES PURITY",
                                    value = "${report.losslessPurityPercent}%",
                                    countUpTarget = report.losslessPurityPercent.toLong(),
                                    formatter = { "$it%" }
                                )
                                RewindMetricTile("PEAK WINDOW", report.peakHourLabel.substringBefore(' '))
                            }
                        }
                    }
                }

                if (report.topTracks.isNotEmpty()) {
                    item(key = "rewind_top_tracks", contentType = "rewind_top_tracks") {
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp16,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp16,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "Top 5 Most-Heard Songs",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                report.topTracks.take(5).forEachIndexed { idx, trackStat ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${idx + 1}. ${trackStat.title}",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = trackStat.artist,
                                                fontSize = 11.sp,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "${trackStat.playCount} plays",
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (idx == 0) colors.goldAccent else colors.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (report.hasListeningData) {
                    item(key = "rewind_hourly_chart", contentType = "rewind_hourly_chart") {
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp16,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp16,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "24-Hour Acoustic Activity Distribution",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                val barColor = colors.primary
                                val trackColor = colors.background
                                val chartReduced = isObsidianReducedMotion()
                                val chartGrow = remember { Animatable(if (chartReduced) 1f else 0f) }
                                LaunchedEffect(Unit) {
                                    if (!chartReduced) {
                                        chartGrow.animateTo(
                                            1f,
                                            animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing)
                                        )
                                    }
                                }
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(74.dp)
                                ) {
                                    val maxVal = (report.hourlyDistribution.maxOrNull() ?: 1).coerceAtLeast(1)
                                    val count = 24
                                    val slotW = size.width / count
                                    val barW = (slotW * 0.66f).coerceAtLeast(3f)
                                    val grow = chartGrow.value

                                    for (hr in 0 until count) {
                                        val v = report.hourlyDistribution.getOrElse(hr) { 0 }
                                        val frac = (v.toFloat() / maxVal.toFloat()).coerceIn(0.08f, 1f)
                                        val barH = size.height * frac * grow
                                        val x = hr * slotW + (slotW - barW) * 0.5f

                                        drawRoundRect(
                                            color = trackColor,
                                            topLeft = Offset(x, 0f),
                                            size = Size(barW, size.height),
                                            cornerRadius = RewindBarCornerRadius
                                        )
                                        if (v > 0) {
                                            drawRoundRect(
                                                color = barColor,
                                                topLeft = Offset(x, size.height - barH),
                                                size = Size(barW, barH),
                                                cornerRadius = RewindBarCornerRadius
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("00:00", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                    Text("06:00", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                    Text("12:00", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                    Text("18:00", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                    Text("23:00", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }

                if (report.topArtists.isNotEmpty()) {
                    item(key = "rewind_top_artists", contentType = "rewind_top_artists") {
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp16,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp16,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "Top 5 Rotation Artists",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                report.topArtists.take(5).forEachIndexed { idx, (artist, plays) ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${idx + 1}. $artist",
                                            fontSize = 13.sp,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "$plays plays",
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (report.topAlbums.isNotEmpty()) {
                    item(key = "rewind_top_albums", contentType = "rewind_top_albums") {
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp16,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp16,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "Top 5 Albums",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                report.topAlbums.take(5).forEachIndexed { idx, (album, plays) ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${idx + 1}. $album",
                                            fontSize = 13.sp,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "$plays plays",
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RewindMetricTile(
    label: String,
    value: String,
    countUpTarget: Long? = null,
    formatter: (Long) -> String = { it.toString() }
) {
    val colors = ObsidianTheme.colors
    val target = countUpTarget
    val reducedMotion = isObsidianReducedMotion()
    val countUp = remember { Animatable(0f) }
    LaunchedEffect(target) {
        if (target == null || reducedMotion) {
            countUp.snapTo(1f)
        } else {
            countUp.snapTo(0f)
            countUp.animateTo(1f, animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing))
        }
    }
    Column {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textMuted
        )
        Spacer(modifier = Modifier.height(2.dp))
        // The animated read lives in the leaf so per-frame count-up updates never
        // recompose the label or the surrounding card.
        RewindMetricValue(
            countUp = if (target == null) null else countUp,
            target = target ?: 0L,
            value = value,
            formatter = formatter,
            color = colors.textPrimary
        )
    }
}

@Composable
private fun RewindMetricValue(
    countUp: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>?,
    target: Long,
    value: String,
    formatter: (Long) -> String,
    color: Color
) {
    Text(
        text = if (countUp == null) value else formatter((target * countUp.value).toLong()),
        fontSize = 12.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        color = color
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectoryFolderBrowserSheet(
    libraryTracks: List<DownloadedTrack>,
    onPlayFolderQueue: (List<DownloadedTrack>, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val useAsyncFolders = libraryTracks.size > 200
    val syncFolders = remember(libraryTracks, useAsyncFolders) {
        if (useAsyncFolders) null else ListeningAnalyticsAndFolderManager.buildFolderHierarchy(libraryTracks)
    }
    var asyncFolders by remember { mutableStateOf<List<MusicDirectoryFolder>>(emptyList()) }
    LaunchedEffect(libraryTracks, useAsyncFolders) {
        if (useAsyncFolders) {
            asyncFolders = withContext(Dispatchers.Default) {
                ListeningAnalyticsAndFolderManager.buildFolderHierarchy(libraryTracks)
            }
        }
    }
    val folders = syncFolders ?: asyncFolders

    var selectedFolder by remember { mutableStateOf<MusicDirectoryFolder?>(null) }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("directory_folder_browser_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectedFolder != null) {
                        MornyeIconButton(
                            onClick = { selectedFolder = null },
                            modifier = Modifier.testTag("folder_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to All Folders",
                                tint = colors.primary
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .graphicsLayer {
                                    shape = CircleShape
                                    clip = true
                                }
                                .background(colors.primary.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = "Storage Folders",
                                tint = colors.primary
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                    Column {
                        Text(
                            text = selectedFolder?.folderName ?: "Directory Tree Browser",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = selectedFolder?.folderPath ?: "${folders.size} storage folders indexed",
                            fontSize = 11.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_folder_browser_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Directory Browser",
                        tint = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val foldersListState = rememberLazyListState()
            val activeFolder = selectedFolder
            if (activeFolder == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                ) {
                    LazyColumn(
                        state = foldersListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            end = if (folders.size >= 8) 24.dp else 0.dp,
                            bottom = 24.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                    itemsIndexed(
                        folders,
                        key = { index, f -> "folder_${f.folderPath}_$index" },
                        contentType = { _, _ -> "folder_row" }
                    ) { idx, folder ->
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp14,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp14,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                                .clickable { selectedFolder = folder }
                                .testTag("folder_row_$idx")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = folder.folderName,
                                        tint = colors.primary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = folder.folderName,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = folder.folderPath,
                                            fontSize = 11.sp,
                                            color = colors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${folder.tracks.size} tracks • ${formatFixed(folder.totalSizeMb, 1)} MB • ${folder.primaryFormatBadge}",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                                MornyeIconButton(
                                    onClick = {
                                        onPlayFolderQueue(folder.tracks, 0)
                                        onDismiss()
                                    },
                                    modifier = Modifier.testTag("play_folder_$idx")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Play Folder",
                                        tint = colors.primary
                                    )
                                }
                            }
                        }
                    }
                    }

                    ObsidianVerticalFastScroller(
                        listState = foldersListState,
                        itemCount = folders.size,
                        proportionalLabelAt = { idx -> "#${idx + 1}" },
                        bottomClearance = 16.dp,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            } else {
                MornyeButton(
                    onClick = {
                        onPlayFolderQueue(activeFolder.tracks, 0)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.background
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("play_entire_folder_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play All in Folder",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Play Entire Folder (${activeFolder.tracks.size} Tracks)",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val folderTracksListState = remember(activeFolder.folderPath) { LazyListState() }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(370.dp)
                ) {
                    LazyColumn(
                        state = folderTracksListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            end = if (activeFolder.tracks.size >= 8) 24.dp else 0.dp,
                            bottom = 24.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                    itemsIndexed(
                        activeFolder.tracks,
                        key = { index, t ->
                            if (t.id > 0L) "folder_tr_${t.id}_$index" else "folder_tr_${t.localFilePath.ifBlank { "${t.title}_${t.artist}" }}_$index"
                        },
                        contentType = { _, _ -> "folder_track_row" }
                    ) { idx, track ->
                        Surface(
                            color = Color.Transparent,
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp12,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                                .clickable {
                                    onPlayFolderQueue(activeFolder.tracks, idx)
                                    onDismiss()
                                }
                                .testTag("folder_track_$idx")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${idx + 1}. ${track.title}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${track.artist} • ${track.album}",
                                        fontSize = 11.sp,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                    ObsidianVerticalFastScroller(
                        listState = folderTracksListState,
                        itemCount = activeFolder.tracks.size,
                        proportionalLabelAt = { idx -> "#${idx + 1}" },
                        bottomClearance = 16.dp,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }
        }
    }
}

/** Auvelis's analytics as the data a Mornye-style Rewind story needs. */
private fun RewindAnalyticsReport.toMornyeRewind(): MornyeRewind = MornyeRewind(
    year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR),
    minutes = totalListeningMinutes.toInt(),
    plays = totalPlaysRecorded,
    tracks = topTracks.map { stat ->
        RewindTrackTotal(
            track = RewindTrack(stat.title, stat.artist),
            plays = stat.playCount,
            milliseconds = stat.totalListeningMinutes * 60_000L
        )
    },
    artists = topArtists.map { (name, plays) ->
        RewindArtistTotal(name = name, milliseconds = 0L, plays = plays)
    },
    albums = topAlbums.map { (album, plays) ->
        RewindAlbumTotal(album = album, artist = "", artwork = null, milliseconds = 0L, plays = plays)
    },
    peakHourLabel = peakHourLabel
)
