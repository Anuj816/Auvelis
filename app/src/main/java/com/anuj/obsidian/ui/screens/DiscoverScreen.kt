package com.anuj.obsidian.ui.screens

import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.MaterialTheme
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.DesignTokens
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.HomeChartSkeleton
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.TrackListSkeleton
import com.anuj.obsidian.ui.components.ObsidianEmptyState
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.components.ObsidianPullToRefreshIndicator
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.data.model.DownloadedTrack
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.QualityBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.Locale

import kotlinx.coroutines.flow.StateFlow
import com.anuj.obsidian.ui.theme.AppThemePalette
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.ObsidianTheme

/**
 * Discover tab: the online highlights from Home gathered on one page —
 * Featured This Week, Trending in India, Top Picks, Made For You, the
 * playlist/album hub and YouTube playlists. Each section is the same
 * self-contained slot Home uses, so behavior stays identical.
 */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun DiscoverScreen(
    viewModel: ObsidianViewModel,
    isActivePage: Boolean = true
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val isRefreshingHome by viewModel.isRefreshingHome.collectAsStateWithLifecycle()
    val trendingCharts by viewModel.trendingCharts.collectAsStateWithLifecycle()
    val isChartsLoading by viewModel.isChartsLoading.collectAsStateWithLifecycle()
    val selectedChartId by viewModel.selectedChartId.collectAsStateWithLifecycle()
    val chartLastUpdatedAt by viewModel.chartLastUpdatedAt.collectAsStateWithLifecycle()
    val currentChart = remember(trendingCharts, selectedChartId) {
        trendingCharts.find { it.id == selectedChartId } ?: trendingCharts.firstOrNull()
    }
    val currentChartUpdatedAtMs = currentChart?.let { chartLastUpdatedAt[it.id] } ?: 0L
    var freshnessNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(currentChartUpdatedAtMs) {
        if (currentChartUpdatedAtMs > 0L) {
            while (true) {
                freshnessNowMs = System.currentTimeMillis()
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }
    val chartTrackKeys = remember(currentChart) {
        val tracks = currentChart?.tracks.orEmpty()
        buildUniqueHomeLazyKeys(tracks) { "ct_${it.provider}_${it.id}" }
    }
    val isReducedMotion = isObsidianReducedMotion()
    val onRefreshHomeData = remember(viewModel) { { viewModel.refreshHomeData(); Unit } }
    val downloadedIndexState: State<com.anuj.obsidian.util.DownloadedTrackIndex> =
        viewModel.downloadedTrackIndex.collectAsStateWithLifecycle()
    var showOnlineTrackPlaylistPicker by remember { mutableStateOf(false) }
    var isRandomLoading by remember { mutableStateOf(false) }
    var onlineTrackToAddToPlaylist by remember { mutableStateOf<PlaylistOnlineTrack?>(null) }
    val onAddToQueueDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            viewModel.addSearchResultToQueue(item)
            android.widget.Toast.makeText(context, "Added '${item.title}' to Queue", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val onStartArtistRadioDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            viewModel.startArtistRadio(item.artist, item.title)
            android.widget.Toast.makeText(context, "Starting Artist Radio for ${item.artist}...", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val onAddToPlaylistDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            val onlineTrack = PlaylistOnlineTrack(
                playlistId = 0L,
                identityKey = "${item.provider}:${item.id}",
                title = item.title,
                artist = item.artist,
                album = item.album,
                durationSeconds = item.durationSeconds,
                albumArtUrl = item.coverUrl,
                provider = item.provider,
                searchId = item.id,
                isrc = item.isrc,
                artistId = item.artistId,
                trackNumber = item.trackNumber,
                orderIndex = 0
            )
            onlineTrackToAddToPlaylist = onlineTrack
            showOnlineTrackPlaylistPicker = true
        }
    }
    val onPlayRecommendedMix = remember(viewModel) { { viewModel.playRecommendedMix() } }
    val onPlayRecommendedTrack = remember(viewModel) {
        { track: DownloadedTrack, _: List<DownloadedTrack> -> viewModel.playRecommendedMix(track) }
    }
    val onPlayListTrack = remember(viewModel) {
        { track: DownloadedTrack, list: List<DownloadedTrack> -> viewModel.playTrackFromList(track, list) }
    }
    val onStartRadio = remember(viewModel) {
        { track: DownloadedTrack -> viewModel.playTrackRadio(track) }
    }
    val onNotInterested = remember(viewModel) {
        { track: DownloadedTrack -> viewModel.markTrackNotInterested(track) }
    }
    // Saveable list state: pager pages dispose when offscreen, so without
    // this the Discover scroll position reset on every tab round-trip.
    val discoverListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    // Register scroll activity so the nav glass backdrop refreshes while
    // this list moves behind it.
    LaunchedEffect(discoverListState) {
        snapshotFlow { discoverListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                DevicePerformanceManager.setListScrolling(discoverListState, scrolling)
            }
    }
    DisposableEffect(discoverListState) {
        onDispose {
            DevicePerformanceManager.setListScrolling(discoverListState, false)
        }
    }
    val onPlayDiscoveryItem = remember(viewModel) {
        { item: SearchResultItem ->
            viewModel.playSearchResult(item, openFullPlayer = true)
        }
    }
    val onDownloadDiscoveryItem = remember(viewModel) {
        { item: SearchResultItem -> viewModel.downloadSingle(item) }
    }
    LazyColumn(
        state = discoverListState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("discover_screen"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 20.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        discoverItem(key = "discover_header", contentType = "discover_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .homeSectionEntrance(0)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "Discover",
                        color = appColors.textPrimary,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.6).sp
                    )
                    Text(
                        text = "Fresh releases, charts and picks from across providers",
                        color = appColors.textSecondary,
                        fontSize = 13.sp
                    )
                }
                Surface(
                    onClick = {
                        if (!isRandomLoading) {
                            isRandomLoading = true
                            viewModel.playRandomOnlineSong { isRandomLoading = false }
                        }
                    },
                    shape = CircleShape,
                    color = appColors.primary.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .testTag("discover_random_song_btn")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isRandomLoading) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                color = appColors.primary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Shuffle,
                                contentDescription = "Random song",
                                tint = appColors.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = if (isRandomLoading) "Rolling…" else "Random",
                            color = appColors.primary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        discoverItem(key = "discover_featured_week", contentType = "carousel") {
          Box(modifier = Modifier.homeSectionEntrance(1)) {
            DiscoverCarouselLeaf(
                viewModel = viewModel,
                itemsFlow = viewModel.featuredThisWeek,
                title = "Featured This Week",
                subtitle = "Live new releases & global highlights",
                liveBadge = "LIVE",
                syncingBadge = "SYNCING...",
                appColors = appColors,
                onPlayItem = onPlayDiscoveryItem,
                onDownloadItem = onDownloadDiscoveryItem
            )
          }
        }

        discoverItem(key = "discover_trending_india", contentType = "carousel") {
          Box(modifier = Modifier.homeSectionEntrance(2)) {
            DiscoverCarouselLeaf(
                viewModel = viewModel,
                itemsFlow = viewModel.trendingInIndia,
                title = "Trending in India",
                subtitle = "Live Bollywood, Punjabi & Indian Top Hits",
                liveBadge = "INDIA LIVE",
                syncingBadge = "SYNCING...",
                appColors = appColors,
                onPlayItem = onPlayDiscoveryItem,
                onDownloadItem = onDownloadDiscoveryItem
            )
          }
        }

        discoverItem(key = "discover_top_picks", contentType = "top_picks") {
            HomeTopPicksSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        discoverItem(key = "discover_made_for_you_header", contentType = "for_you_header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.FlashOn,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    HomeSectionTitle(text = "Made For You")
                }
                HomeSongRadioHeaderPill(viewModel = viewModel, appColors = appColors)
            }
        }

        discoverItem(key = "discover_recommended_for_you", contentType = "for_you_slot") {
            HomeRecommendedForYouSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayRecommendedMix = onPlayRecommendedMix,
                onPlayRecommendedTrack = onPlayRecommendedTrack,
                onStartRadio = onStartRadio,
                onNotInterested = onNotInterested
            )
        }

        discoverItem(key = "discover_daily_mix", contentType = "for_you_slot") {
            HomeDailyMixSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayListTrack = onPlayListTrack
            )
        }

        discoverItem(key = "discover_because_you_listen", contentType = "for_you_slot") {
            HomeBecauseYouListenSlots(
                viewModel = viewModel,
                appColors = appColors,
                onStartRadio = onStartRadio,
                onNotInterested = onNotInterested
            )
        }

        discoverItem(key = "discover_hidden_gems", contentType = "for_you_slot") {
            HomeHiddenGemsSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayListTrack = onPlayListTrack,
                onStartRadio = onStartRadio,
                onNotInterested = onNotInterested
            )
        }

        discoverItem(key = "discover_recently_played", contentType = "for_you_slot") {
            HomeRecentlyPlayedSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayListTrack = onPlayListTrack,
                onStartRadio = onStartRadio
            )
        }

        discoverItem(key = "discover_on_repeat", contentType = "for_you_slot") {
            HomeOnRepeatSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayListTrack = onPlayListTrack,
                onStartRadio = onStartRadio
            )
        }

        discoverItem(key = "discover_forgotten_favorites", contentType = "for_you_slot") {
            HomeForgottenFavoritesSlot(
                viewModel = viewModel,
                appColors = appColors,
                onPlayListTrack = onPlayListTrack,
                onStartRadio = onStartRadio
            )
        }

        discoverItem(key = "discover_playlist_hub", contentType = "playlist_hub") {
            HomePlaylistAlbumHub(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        discoverItem(key = "discover_youtube_playlists", contentType = "youtube_playlists") {
            HomeYouTubePlaylistsSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        // Trending Charts (moved from Home)
            if (isChartsLoading && trendingCharts.isEmpty()) {
                discoverItem(key = "discover_charts_skeleton", contentType = "skeleton") {
                    HomeChartSkeleton()
                }
            } else {
                // Trending Charts — Premium Spotify-style hero header
                discoverItem(key = "discover_charts_header", contentType = "charts_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.BottomStart
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.TrendingUp,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    HomeSectionTitle(text = "Trending Charts")
                                }
                                Surface(
                                    shape = HomeRefreshChipShape,
                                    color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                    tonalElevation = 0.dp,
                                    border = BorderStroke(
                                        0.75.dp,
                                        androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    ),
                                    modifier = Modifier
                                        .pressSpring(scaleDown = 0.92f, shape = HomeRefreshChipShape)
                                        .clickable(
                                            enabled = !isRefreshingHome && !isChartsLoading,
                                            onClick = onRefreshHomeData
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isRefreshingHome || isChartsLoading) {
                                            ObsidianLoadingSpinner(
                                                size = 11.dp,
                                                color = appColors.primary,
                                                strokeWidth = 1.5.dp
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "Updating...",
                                                color = appColors.textPrimary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        } else {
                                            Text(
                                                text = "Refresh Live",
                                                color = appColors.textPrimary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Chart Categories Horizontal Scroll
                    val chartKeys = remember(trendingCharts) {
                        buildUniqueHomeLazyKeys(trendingCharts) { "chart_${it.id}" }
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            items = trendingCharts,
                            key = { index, _ -> chartKeys.getOrElse(index) { "chart_fallback_$index" } },
                            contentType = { _, _ -> "trending_chart" }
                        ) { _, chart ->
                            val isSelected = chart.id == selectedChartId
                            val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                            val chipContainerColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    appColors.primary.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                                },
                                animationSpec = colorSpec,
                                label = "home_chart_chip_bg_${chart.id}"
                            )
                            val chipBorderColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    appColors.primary.copy(alpha = 0.30f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                },
                                animationSpec = colorSpec,
                                label = "home_chart_chip_border_${chart.id}"
                            )
                            val chipTextColor by animateColorAsState(
                                targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                                animationSpec = colorSpec,
                                label = "home_chart_chip_text_${chart.id}"
                            )
                            Surface(
                                shape = HomeGlassShape20,
                                color = chipContainerColor,
                                border = BorderStroke(0.75.dp, chipBorderColor),
                                modifier = Modifier
                                    .bounceClickable(scaleDown = 0.94f) { viewModel.selectChart(chart.id) }
                                    .semantics { selected = isSelected }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(text = chart.iconEmoji, fontSize = 13.sp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = chart.title,
                                        color = chipTextColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Selected Chart Header & Action Row
                    if (currentChart != null) {
                        Surface(
                            shape = HomeGlassShape14,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            tonalElevation = 0.dp,
                            border = BorderStroke(
                                0.75.dp,
                                androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = currentChart.title,
                                        color = appColors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = currentChart.subtitle,
                                        color = appColors.textMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (currentChartUpdatedAtMs > 0L) {
                                        Text(
                                            text = com.anuj.obsidian.util.formatUpdatedAgo(
                                                lastUpdatedMs = currentChartUpdatedAtMs,
                                                nowMs = freshnessNowMs
                                            ),
                                            color = appColors.textMuted.copy(alpha = 0.75f),
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (currentChart.tracks.isNotEmpty()) {
                                        Button(
                                            onClick = {
                                                currentChart.tracks.firstOrNull()?.let { first ->
                                                    viewModel.playSearchResult(first, openFullPlayer = true)
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = appColors.primary.copy(alpha = 0.22f),
                                                contentColor = appColors.primary
                                            ),
                                            shape = HomeChartActionBtnShape,
                                            modifier = Modifier.height(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text(
                                                text = "Play All",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Button(
                                        onClick = { viewModel.downloadTrendingChart(currentChart) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(currentChart.badgeColorHex).copy(alpha = 0.25f),
                                            contentColor = Color(currentChart.badgeColorHex)
                                        ),
                                        shape = HomeChartActionBtnShape,
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Get Chart (${currentChart.tracks.size})",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Trending Chart Tracks
            if (currentChart != null) {
                itemsIndexed(
                    items = currentChart.tracks,
                    key = { index, _ -> chartTrackKeys.getOrElse(index) { "ct_fallback_$index" } },
                    contentType = { _, _ -> "chart_track" }
                ) { index, item ->
                    HomeSearchResultItemRow(
                        item = item,
                        rank = index + 1,
                        downloadedIndexState = downloadedIndexState,
                        onPlayItem = onPlayDiscoveryItem,
                        onAddToQueueItem = onAddToQueueDiscoveryItem,
                        onStartArtistRadioItem = onStartArtistRadioDiscoveryItem,
                        onDownloadItem = onDownloadDiscoveryItem,
                        onAddToPlaylistItem = onAddToPlaylistDiscoveryItem
                    )
                }
            }
            }

        discoverItem(key = "discover_footer_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
    if (showOnlineTrackPlaylistPicker && onlineTrackToAddToPlaylist != null) {
        val track = onlineTrackToAddToPlaylist!!
        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
        var newPlaylistName by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = {
                showOnlineTrackPlaylistPicker = false
                onlineTrackToAddToPlaylist = null
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "Add to Playlist",
                    color = appColors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = track.title,
                    color = appColors.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp, bottom = 12.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        placeholder = { Text("New playlist name...", color = appColors.textMuted, fontSize = 13.sp) },
                        singleLine = true,
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = newPlaylistName.trim()
                            if (clean.isNotBlank()) {
                                viewModel.createPlaylistAndAddOnlineTracks(clean, listOf(track))
                                showOnlineTrackPlaylistPicker = false
                                onlineTrackToAddToPlaylist = null
                                android.widget.Toast.makeText(context, "Created \"$clean\"", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = newPlaylistName.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Create", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (playlists.isEmpty()) {
                    Text(
                        text = "No playlists yet. Create one above.",
                        color = appColors.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Surface(
                        shape = ObsidianShapes.Dp16,
                        color = Color.Transparent,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            itemsIndexed(
                                items = playlists,
                                key = { idx, pl -> "pl_${pl.id}_$idx" }
                            ) { _, pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .pressSpring(scaleDown = 0.98f)
                                        .clickable {
                                            viewModel.addOnlineTrackToPlaylist(pl.id, track)
                                            showOnlineTrackPlaylistPicker = false
                                            onlineTrackToAddToPlaylist = null
                                            android.widget.Toast.makeText(context, "Added to \"${pl.name}\"", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = pl.name,
                                            color = appColors.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Playlist",
                                            color = appColors.textSecondary,
                                            fontSize = 11.5.sp,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Icon(
                                        imageVector = Icons.Default.NavigateNext,
                                        contentDescription = null,
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(16.dp)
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


/** Discover list item with smooth placement animation for data-driven moves. */
private fun LazyListScope.discoverItem(
    key: String,
    contentType: String,
    content: @Composable LazyItemScope.() -> Unit
) {
    // POTATO tier: skip placement animation entirely (17 animated items
    // during a data refresh is real jank on weak hardware); items just appear.
    val placementSpec = if (DevicePerformanceManager.currentBudget.tier == DevicePerformanceTier.POTATO) {
        null
    } else {
        com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
    }
    item(key = key, contentType = contentType) {
        Box(
            modifier = Modifier.animateItem(
                fadeInSpec = null,
                fadeOutSpec = null,
                placementSpec = placementSpec
            )
        ) {
            content()
        }
    }
}

/**
 * Per-carousel leaf: collects the refresh flag locally so a refresh toggle
 * recomposes only this carousel's badge, not the whole Discover list.
 */
@Composable
private fun DiscoverCarouselLeaf(
    viewModel: ObsidianViewModel,
    itemsFlow: StateFlow<List<SearchResultItem>>,
    title: String,
    subtitle: String,
    liveBadge: String,
    syncingBadge: String,
    appColors: AppThemePalette,
    onPlayItem: (SearchResultItem) -> Unit,
    onDownloadItem: (SearchResultItem) -> Unit
) {
    val isRefreshingHome by viewModel.isRefreshingHome.collectAsStateWithLifecycle()
    HomeDiscoveryCarouselSlot(
        itemsFlow = itemsFlow,
        title = title,
        subtitle = subtitle,
        badgeText = if (isRefreshingHome) syncingBadge else liveBadge,
        isRefreshingHome = isRefreshingHome,
        appColors = appColors,
        onPlayItem = onPlayItem,
        onDownloadItem = onDownloadItem
    )
}
