package com.anuj.obsidian.ui.screens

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
fun DiscoverScreen(
    viewModel: ObsidianViewModel,
    isActivePage: Boolean = true
) {
    val appColors = ObsidianTheme.colors
    // Saveable list state: pager pages dispose when offscreen, so without
    // this the Discover scroll position reset on every tab round-trip.
    val discoverListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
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
        item(key = "discover_header", contentType = "discover_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Discover",
                    color = appColors.textPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Fresh releases, charts and picks from across providers",
                    color = appColors.textSecondary,
                    fontSize = 13.sp
                )
            }
        }

        item(key = "discover_featured_week", contentType = "carousel") {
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

        item(key = "discover_trending_india", contentType = "carousel") {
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

        item(key = "discover_top_picks", contentType = "top_picks") {
            HomeTopPicksSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        item(key = "discover_made_for_you", contentType = "for_you_section") {
            HomeMadeForYouSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        item(key = "discover_playlist_hub", contentType = "playlist_hub") {
            HomePlaylistAlbumHub(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        item(key = "discover_youtube_playlists", contentType = "youtube_playlists") {
            HomeYouTubePlaylistsSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        item(key = "discover_footer_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(24.dp))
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
