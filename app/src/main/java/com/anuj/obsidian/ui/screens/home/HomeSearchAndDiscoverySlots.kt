package com.anuj.obsidian.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun HomeOfflineBannerSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val isOfflineMode by remember(viewModel) {
        viewModel.settings.map { it.offlineMode }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.offlineMode)
    if (!isOfflineMode) return
    Spacer(modifier = Modifier.height(10.dp))
    Surface(
        shape = ObsidianShapes.Dp12,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = "Offline Mode",
                    tint = appColors.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Offline Mode Active",
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Playing & searching local Room DB and device storage only",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
            Button(
                onClick = { viewModel.setOfflineMode(false) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = appColors.onPrimary
                ),
                shape = ObsidianShapes.Dp8,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Disable", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun HomeAutocompleteSuggestionsSlot(
    viewModel: ObsidianViewModel,
    query: String,
    appColors: AppThemePalette,
    onSelectSuggestion: (String) -> Unit
) {
    val onlineSearchSuggestions by viewModel.onlineSearchSuggestions.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = query.trim().length >= 2 && onlineSearchSuggestions.isNotEmpty(),
        enter = MotionSpec.ExpandPanelEnter,
        exit = MotionSpec.ExpandPanelExit
    ) {
        Column {
            Spacer(modifier = Modifier.height(6.dp))
            val suggestionKeys = remember(onlineSearchSuggestions) {
                buildUniqueHomeLazyKeys(onlineSearchSuggestions) { "sug_$it" }
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(
                    items = onlineSearchSuggestions,
                    key = { index, _ -> suggestionKeys.getOrElse(index) { "sug_fallback_$index" } },
                    contentType = { _, _ -> "online_search_suggestion" }
                ) { index, suggestion ->
                    Surface(
                        shape = HomeGlassShape20,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        border = BorderStroke(
                            0.75.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .staggeredListItemEnter(index = index)
                            .pressSpring(scaleDown = 0.94f, shape = HomeGlassShape20)
                            .clickable { onSelectSuggestion(suggestion) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = suggestion,
                                color = appColors.textPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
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

@Composable
internal fun HomeSearchScopeChipsSlot(
    viewModel: ObsidianViewModel,
    visible: Boolean,
    searchResults: List<SearchResultItem>,
    selectedSearchScope: HomeSearchScope,
    onSelectScope: (HomeSearchScope) -> Unit,
    appColors: AppThemePalette
) {
    val isReducedMotion = isObsidianReducedMotion()
    val colorScheme = MaterialTheme.colorScheme
    val selectedChipContainer = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
    val unselectedChipContainer = remember(colorScheme) { colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong) }
    val selectedChipBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.30f) }
    val unselectedChipBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }

    AnimatedVisibility(
        visible = visible,
        enter = MotionSpec.ExpandPanelEnter,
        exit = MotionSpec.ExpandPanelExit
    ) {
        val downloadedTracksCount by remember(viewModel) {
            viewModel.tracks.map { it.size }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size)
        val (distinctAlbumCount, distinctArtistCount) = remember(searchResults) {
            if (searchResults.isEmpty()) {
                0 to 0
            } else {
                val albums = HashSet<String>(searchResults.size)
                val artists = HashSet<String>(searchResults.size)
                for (item in searchResults) {
                    albums.add(item.album)
                    artists.add(item.artist)
                }
                albums.size to artists.size
            }
        }
        Column {
            Spacer(modifier = Modifier.height(6.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(
                    items = HomeSearchScope.entries,
                    key = { it.name },
                    contentType = { "home_search_scope" }
                ) { scope ->
                    val isSelected = selectedSearchScope == scope
                    val countSuffix = when (scope) {
                        HomeSearchScope.ALL -> if (searchResults.isNotEmpty()) " (${searchResults.size})" else ""
                        HomeSearchScope.TRACKS -> if (searchResults.isNotEmpty()) " (${searchResults.size})" else ""
                        HomeSearchScope.ALBUM -> if (distinctAlbumCount > 0) " ($distinctAlbumCount)" else ""
                        HomeSearchScope.ARTIST -> if (distinctArtistCount > 0) " ($distinctArtistCount)" else ""
                        HomeSearchScope.DOWNLOADED -> if (downloadedTracksCount > 0) " ($downloadedTracksCount)" else ""
                    }
                    val icon = when (scope) {
                        HomeSearchScope.ALL -> Icons.Default.Search
                        HomeSearchScope.TRACKS -> Icons.Default.MusicNote
                        HomeSearchScope.ALBUM -> Icons.Default.Album
                        HomeSearchScope.ARTIST -> Icons.Default.Person
                        HomeSearchScope.DOWNLOADED -> Icons.Default.Download
                    }
                    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                    val chipContainerColor by animateColorAsState(
                        targetValue = if (isSelected) selectedChipContainer else unselectedChipContainer,
                        animationSpec = colorSpec,
                        label = "home_search_scope_bg_${scope.name}"
                    )
                    val chipBorderColor by animateColorAsState(
                        targetValue = if (isSelected) selectedChipBorder else unselectedChipBorder,
                        animationSpec = colorSpec,
                        label = "home_search_scope_border_${scope.name}"
                    )
                    val chipTextColor by animateColorAsState(
                        targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                        animationSpec = colorSpec,
                        label = "home_search_scope_text_${scope.name}"
                    )
                    val chipIconColor by animateColorAsState(
                        targetValue = if (isSelected) appColors.primary else appColors.textSecondary,
                        animationSpec = colorSpec,
                        label = "home_search_scope_icon_${scope.name}"
                    )
                    Surface(
                        onClick = { onSelectScope(scope) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                            .staggeredListItemEnter(index = scope.ordinal)
                            .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp20)
                            .semantics { selected = isSelected },
                        shape = ObsidianShapes.Dp20,
                        color = chipContainerColor,
                        border = BorderStroke(0.75.dp, chipBorderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = chipIconColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${scope.label}$countSuffix",
                                color = chipTextColor,
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeRecentSearchesSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    if (searchHistory.isEmpty()) return
    val historyKeys = remember(searchHistory) {
        buildUniqueHomeLazyKeys(searchHistory) { "hist_${it.query}" }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                HomeSectionTitle(text = "Recent Searches")
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier
                    .pressSpring(scaleDown = 0.94f, shape = CircleShape)
                    .clickable { viewModel.clearSearchHistory() }
            ) {
                Text(
                    text = "Clear All",
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = searchHistory,
                key = { index, _ -> historyKeys.getOrElse(index) { "hist_fallback_$index" } },
                contentType = { _, _ -> "recent_search_chip" }
            ) { index, historyItem ->
                Surface(
                    shape = HomeGlassShape20,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(
                        0.75.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .staggeredListItemEnter(index = index)
                        .pressSpring(scaleDown = 0.94f, shape = HomeGlassShape20)
                        .clickable {
                            viewModel.onQueryChange(historyItem.query)
                            viewModel.executeSearch()
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = historyItem.query,
                            color = appColors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove",
                            tint = appColors.textMuted,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { viewModel.removeSearchHistory(historyItem.query) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeDiscoveryCarouselSlot(
    itemsFlow: StateFlow<List<SearchResultItem>>,
    title: String,
    subtitle: String,
    badgeText: String,
    isRefreshingHome: Boolean,
    appColors: AppThemePalette,
    onPlayItem: (SearchResultItem) -> Unit,
    onDownloadItem: (SearchResultItem) -> Unit
) {
    val items by itemsFlow.collectAsStateWithLifecycle()
    CategoryArtworkCarousel(
        title = title,
        subtitle = subtitle,
        badgeText = badgeText,
        items = items,
        isLoading = isRefreshingHome && items.isEmpty(),
        appColors = appColors,
        onPlayItem = onPlayItem,
        onDownloadItem = onDownloadItem
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomePopularSearchQueriesSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val onlineSearchSuggestions by viewModel.onlineSearchSuggestions.collectAsStateWithLifecycle()
    Column(modifier = Modifier.padding(bottom = 4.dp)) {
        HomeSectionTitle(
            text = "Popular Search Queries",
            modifier = Modifier.padding(top = 16.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            onlineSearchSuggestions.forEach { suggestion ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(
                        0.75.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    shape = HomeGlassShape20,
                    modifier = Modifier
                        .pressSpring(scaleDown = 0.94f, shape = HomeGlassShape20)
                        .clickable {
                            viewModel.onQueryChange(suggestion)
                            viewModel.executeSearch()
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = suggestion,
                            color = appColors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
