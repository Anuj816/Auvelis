package com.anuj.obsidian.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val LibraryCategoryChipShape = ObsidianShapes.Dp22

enum class LibraryCategory(val label: String) {
    SONGS("Tracks"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    GENRES("Genres"),
    PLAYLISTS("Playlists"),
    ONLINE_PLAYLISTS("Online"),
    FOLDERS("Folders"),
    ANALYTICS("Analytics")
}

enum class SortMode(val label: String) {
    DATE_ADDED("Date Added"),
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    DURATION("Duration")
}

@Composable
internal fun LibraryCategoryStripSlot(
    viewModel: ObsidianViewModel,
    selectedCategory: LibraryCategory,
    totalTracksCount: Int,
    detectedFoldersCount: Int,
    isReducedMotion: Boolean,
    appColors: AppThemePalette,
    onSelectCategory: (LibraryCategory) -> Unit
) {
    val albumsCount by remember(viewModel) {
        viewModel.libraryAlbums.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.libraryAlbums.value.size)
    val artistsCount by remember(viewModel) {
        viewModel.libraryArtists.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.libraryArtists.value.size)
    val genresCount by remember(viewModel) {
        viewModel.libraryGenres.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.libraryGenres.value.size)
    val playlistsCount by remember(viewModel) {
        viewModel.playlists.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playlists.value.size)

    val colorScheme = MaterialTheme.colorScheme
    val selectedChipContainer = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
    val unselectedChipContainer = remember(colorScheme) { colorScheme.surfaceContainerHigh.copy(alpha = 0.48f) }
    val selectedChipBorderColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.30f) }
    val unselectedChipBorderColor = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LibraryCategory.entries.forEach { cat ->
            val count = when (cat) {
                LibraryCategory.SONGS -> totalTracksCount
                LibraryCategory.ALBUMS -> albumsCount
                LibraryCategory.ARTISTS -> artistsCount
                LibraryCategory.GENRES -> genresCount
                LibraryCategory.PLAYLISTS -> playlistsCount
                LibraryCategory.ONLINE_PLAYLISTS -> 0
                LibraryCategory.FOLDERS -> detectedFoldersCount
                LibraryCategory.ANALYTICS -> 0
            }
            val isSelected = selectedCategory == cat
            val label = if (cat == LibraryCategory.ANALYTICS || cat == LibraryCategory.ONLINE_PLAYLISTS) {
                cat.label
            } else {
                "${cat.label} ($count)"
            }

            val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) selectedChipContainer else unselectedChipContainer,
                animationSpec = colorSpec,
                label = "lib_cat_bg_${cat.name}"
            )
            val labelColor by animateColorAsState(
                targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                animationSpec = colorSpec,
                label = "lib_cat_label_${cat.name}"
            )
            val borderColor by animateColorAsState(
                targetValue = if (isSelected) selectedChipBorderColor else unselectedChipBorderColor,
                animationSpec = colorSpec,
                label = "lib_cat_border_${cat.name}"
            )
            Surface(
                onClick = { onSelectCategory(cat) },
                shape = LibraryCategoryChipShape,
                color = containerColor,
                border = BorderStroke(0.75.dp, borderColor),
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .pressSpring(scaleDown = 0.94f, shape = LibraryCategoryChipShape)
                    .semantics { selected = isSelected }
            ) {
                Text(
                    text = label,
                    color = labelColor,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp)
                )
            }
        }
    }
}

@Composable
internal fun LibrarySummaryTextSlot(
    viewModel: ObsidianViewModel,
    selectedCategory: LibraryCategory,
    filteredSize: Int,
    currentSortLabel: String,
    detectedFoldersCount: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    val summaryText = when (selectedCategory) {
        LibraryCategory.SONGS -> "$filteredSize tracks • $currentSortLabel"
        LibraryCategory.ALBUMS -> {
            val count by remember(viewModel) {
                viewModel.libraryAlbums.map { it.size }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.libraryAlbums.value.size)
            "Albums • $count"
        }
        LibraryCategory.ARTISTS -> {
            val count by remember(viewModel) {
                viewModel.libraryArtists.map { it.size }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.libraryArtists.value.size)
            "Artists • $count"
        }
        LibraryCategory.GENRES -> {
            val count by remember(viewModel) {
                viewModel.libraryGenres.map { it.size }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.libraryGenres.value.size)
            "Genres • $count"
        }
        LibraryCategory.PLAYLISTS -> {
            val count by remember(viewModel) {
                viewModel.playlists.map { it.size }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.playlists.value.size)
            "Playlists • $count"
        }
        LibraryCategory.ONLINE_PLAYLISTS -> "Online Playlists"
        LibraryCategory.FOLDERS -> "Folders • $detectedFoldersCount"
        LibraryCategory.ANALYTICS -> "Library Analytics"
    }
    Text(
        text = summaryText,
        color = color,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
internal fun LibraryStatusAndSortBarSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    haptic: HapticFeedback,
    selectedCategory: LibraryCategory,
    isSelectionMode: Boolean,
    filtered: List<DownloadedTrack>,
    selectedKeysProvider: () -> Set<String>,
    onUpdateSelectedKeys: (Set<String>) -> Unit,
    onExitSelectionMode: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    overlayState: LibraryControlsOverlayState,
    activeFilterCount: Int,
    chevronRotationState: State<Float>,
    currentSortMode: SortMode,
    isDescending: Boolean,
    detectedFoldersCount: Int,
    songListState: LazyListState,
    playingIndexInList: Int,
    onJumpToPlaying: (Int) -> Unit,
    isSearchActive: Boolean,
    searchFilter: String,
    onToggleSearch: () -> Unit,
    onOpenGlobalSearch: () -> Unit,
    showSortMenu: Boolean,
    onShowSortMenuChanged: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp)
            .testTag("library_status_sort_row"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectedCategory == LibraryCategory.SONGS && isSelectionMode) {
            LibrarySelectionStatusActions(
                filtered = filtered,
                selectedKeysProvider = selectedKeysProvider,
                appColors = appColors,
                onUpdateSelectedKeys = onUpdateSelectedKeys,
                onExitSelection = onExitSelectionMode
            )
        } else {
            // Anchored Collapsible Tools & Filters Trigger Pill
            Surface(
                onClick = {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    overlayState.toggle()
                },
                shape = ObsidianShapes.Dp14,
                color = if (overlayState.isExpanded || activeFilterCount > 0) {
                    appColors.primary.copy(alpha = 0.14f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
                },
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (overlayState.isExpanded || activeFilterCount > 0) {
                        appColors.primary.copy(alpha = 0.30f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    }
                ),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(vertical = 4.dp)
                    .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp14)
                    .testTag("library_header_collapse_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Toggle Library Controls",
                        tint = if (overlayState.isExpanded || activeFilterCount > 0) appColors.primary else appColors.textSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    LibrarySummaryTextSlot(
                        viewModel = viewModel,
                        selectedCategory = selectedCategory,
                        filteredSize = filtered.size,
                        currentSortLabel = currentSortMode.label,
                        detectedFoldersCount = detectedFoldersCount,
                        color = if (overlayState.isExpanded) appColors.textPrimary else appColors.textSecondary,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (activeFilterCount > 0) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer {
                                    shape = CircleShape
                                    clip = true
                                }
                                .background(appColors.primary)
                        ) {
                            Text(
                                text = "$activeFilterCount",
                                color = appColors.onPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = if (overlayState.isExpanded) "Collapse Controls" else "Expand Controls",
                        tint = if (overlayState.isExpanded || activeFilterCount > 0) appColors.primary else appColors.textSecondary,
                        modifier = Modifier
                            .size(17.dp)
                            .graphicsLayer { rotationZ = chevronRotationState.value }
                    )
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                if (selectedCategory == LibraryCategory.SONGS) {
                    val songsHeaderOffset = if (!isSelectionMode && filtered.isNotEmpty()) 1 else 0
                    LibraryJumpToPlayingButton(
                        songListState = songListState,
                        playingIndexInList = playingIndexInList,
                        headerOffset = songsHeaderOffset,
                        isSelectionMode = isSelectionMode,
                        primaryColor = appColors.primary,
                        onJump = { onJumpToPlaying(songsHeaderOffset) }
                    )

                    if (filtered.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                overlayState.collapse()
                                onEnterSelectionMode()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("library_multi_select_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Checklist,
                                contentDescription = "Select Multiple Tracks",
                                tint = appColors.textSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            overlayState.collapse()
                            onOpenGlobalSearch()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("library_search_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search Online",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            overlayState.collapse()
                            viewModel.setGlobalSearchFilter(GlobalSearchFilter.ARTISTS)
                            onOpenGlobalSearch()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("library_artist_search")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Person,
                            contentDescription = "Search Artists",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            overlayState.collapse()
                            onToggleSearch()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("library_local_filter_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FilterList,
                            contentDescription = if (isSearchActive) "Hide Library Filter" else "Filter Library",
                            tint = if (isSearchActive || searchFilter.isNotBlank()) appColors.primary else appColors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box {
                            Surface(
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    overlayState.collapse()
                                    onShowSortMenuChanged(true)
                                },
                                shape = ObsidianShapes.Dp10,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(
                                    0.75.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp10)
                                    .testTag("library_sort_menu_btn")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = currentSortMode.label,
                                        color = appColors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { onShowSortMenuChanged(false) },
                                // One menu surface language across the app.
                                shape = ObsidianShapes.Dp14,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                    .copy(alpha = com.anuj.obsidian.ui.theme.DesignTokens.Alpha.glassStrong),
                                tonalElevation = 0.dp,
                                shadowElevation = 8.dp
                            ) {
                                val directionMenuLabel = when (currentSortMode) {
                                    SortMode.DATE_ADDED -> if (isDescending) {
                                        "Order: Newest First • Switch to Oldest"
                                    } else {
                                        "Order: Oldest First • Switch to Newest"
                                    }
                                    SortMode.DURATION -> if (isDescending) {
                                        "Order: Longest First • Switch to Shortest"
                                    } else {
                                        "Order: Shortest First • Switch to Longest"
                                    }
                                    else -> if (isDescending) {
                                        "Order: Descending (Z → A) • Switch to A → Z"
                                    } else {
                                        "Order: Ascending (A → Z) • Switch to Z → A"
                                    }
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = directionMenuLabel,
                                            color = appColors.primary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        viewModel.setLibrarySortDescending(!isDescending)
                                        onShowSortMenuChanged(false)
                                    }
                                )
                                SortMode.entries.forEach { mode ->
                                    val selectedMode = mode == currentSortMode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (selectedMode) "✓ ${mode.label}" else mode.label,
                                                color = if (selectedMode) appColors.primary else appColors.textPrimary,
                                                fontWeight = if (selectedMode) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                            if (selectedMode) {
                                                viewModel.setLibrarySortDescending(!isDescending)
                                            } else {
                                                viewModel.setLibrarySortMode(mode.name)
                                            }
                                            onShowSortMenuChanged(false)
                                        }
                                    )
                                }
                            }
                        }

                        // Dedicated 1-tap Ascending / Descending sort direction toggle
                        val directionPillLabel = when (currentSortMode) {
                            SortMode.DATE_ADDED -> if (isDescending) "↓ NEW" else "↑ OLD"
                            SortMode.DURATION -> if (isDescending) "↓ LONG" else "↑ SHORT"
                            else -> if (isDescending) "↓ Z-A" else "↑ A-Z"
                        }
                        Surface(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                overlayState.collapse()
                                viewModel.setLibrarySortDescending(!isDescending)
                            },
                            shape = ObsidianShapes.Dp10,
                            color = appColors.primary.copy(alpha = 0.16f),
                            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp10)
                                .testTag("library_sort_direction_btn")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = directionPillLabel,
                                    color = appColors.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryExtractionBannerSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val extractionStatus by viewModel.libraryExtractionStatus.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = extractionStatus.isExtracting,
        enter = MotionSpec.ExpandPanelEnter,
        exit = MotionSpec.ExpandPanelExit
    ) {
        val targetProgress = if (extractionStatus.totalCount > 0) {
            (extractionStatus.processedCount.toFloat() / extractionStatus.totalCount.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val smoothProgressState = animateFloatAsState(
            targetValue = targetProgress,
            animationSpec = MotionSpec.SpringProgress,
            label = "library_extraction_progress"
        )
        Surface(
            shape = ObsidianShapes.Dp14,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .testTag("library_extraction_banner")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = extractionStatus.currentLabel.ifBlank { extractionStatus.phase },
                            color = appColors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    val countLabel = if (extractionStatus.totalCount > 0) {
                        "${extractionStatus.processedCount}/${extractionStatus.totalCount}"
                    } else {
                        extractionStatus.phase
                    }
                    Text(
                        text = countLabel,
                        color = appColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (extractionStatus.totalCount > 0) {
                    LinearProgressIndicator(
                        progress = { smoothProgressState.value },
                        color = appColors.primary,
                        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                    )
                } else {
                    LinearProgressIndicator(
                        color = appColors.primary,
                        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                    )
                }
            }
        }
    }
}
