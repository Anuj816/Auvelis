package com.anuj.obsidian.ui.screens

import androidx.compose.material3.MaterialTheme
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    viewModel: ObsidianViewModel,
    isActivePage: Boolean = true,
    onOpenFolderExplorer: () -> Unit = {},
    onManageFolders: () -> Unit = {},
    onOpenLibraryHealth: () -> Unit = {},
    onOpenGlobalSearch: () -> Unit = {},
    onModalOrOverlayActiveChanged: (Boolean) -> Unit = {}
) {
    // Hoist scroll/category/drill-down state above offscreen gate so swiping between tabs restores exact position
    var selectedCategory by remember { mutableStateOf(LibraryCategory.SONGS) }
    val songListPrefetchStrategy = remember {
        androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 0)
    }
    val songListState = androidx.compose.foundation.lazy.rememberLazyListState(
        prefetchStrategy = songListPrefetchStrategy
    )
    val overlayState = rememberLibraryControlsOverlayState()
    val headerState = rememberLibraryCollapsibleHeaderState()
    // Combined connection: overlay auto-collapse observes every scroll delta
    // first (side-effect only, consumes nothing), then the header consumes
    // the remainder to collapse/expand with the list.
    val combinedNestedScrollConnection = remember(overlayState, headerState) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
            ): androidx.compose.ui.geometry.Offset {
                overlayState.nestedScrollConnection.onPreScroll(available, source)
                return headerState.nestedScrollConnection.onPreScroll(available, source)
            }

            override suspend fun onPostFling(
                consumed: androidx.compose.ui.unit.Velocity,
                available: androidx.compose.ui.unit.Velocity
            ): androidx.compose.ui.unit.Velocity =
                headerState.nestedScrollConnection.onPostFling(consumed, available)
        }
    }

    var isSearchActive by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var selectedAlbum by remember { mutableStateOf<AlbumInfo?>(null) }
    var selectedArtist by remember { mutableStateOf<ArtistInfo?>(null) }
    var selectedGenre by remember { mutableStateOf<GenreInfo?>(null) }
    var selectedPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var activeOptionsTrack by remember { mutableStateOf<DownloadedTrack?>(null) }
    var playlistPickerTracks by remember { mutableStateOf<List<DownloadedTrack>>(emptyList()) }
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedTrackKeysState = remember { mutableStateOf<Set<String>>(emptySet()) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showImportPlaylistDialog by remember { mutableStateOf(false) }
    var showRewindSheet by remember { mutableStateOf(false) }
    var showFolderTreeSheet by remember { mutableStateOf(false) }
    var showLibraryDoctorSheet by remember { mutableStateOf(false) }

    val hasBlockingModalOrOverlay by remember(isActivePage, overlayState) {
        derivedStateOf {
            isActivePage && (
                overlayState.isExpanded ||
                    isSelectionMode ||
                    showSortMenu ||
                    showRewindSheet ||
                    showFolderTreeSheet ||
                    showLibraryDoctorSheet ||
                    showCreatePlaylistDialog ||
                    showImportPlaylistDialog ||
                    activeOptionsTrack != null ||
                    playlistPickerTracks.isNotEmpty()
                )
        }
    }
    val latestOnModalChanged by androidx.compose.runtime.rememberUpdatedState(onModalOrOverlayActiveChanged)
    androidx.compose.runtime.LaunchedEffect(hasBlockingModalOrOverlay) {
        latestOnModalChanged(hasBlockingModalOrOverlay)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            latestOnModalChanged(false)
        }
    }

    if (!isActivePage) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val appColors = ObsidianTheme.colors
    val context = LocalContext.current

    val totalTracksCount by remember(viewModel) {
        viewModel.tracks.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size)
    val filtered by viewModel.filteredLibraryTracks.collectAsStateWithLifecycle()
    val detectedFolders by viewModel.detectedLibraryFolders.collectAsStateWithLifecycle()
    val isSongsTab = selectedCategory == LibraryCategory.SONGS
    val playingIdentity by remember(viewModel, isSongsTab) {
        if (!isSongsTab) {
            kotlinx.coroutines.flow.flowOf(null to null)
        } else {
            viewModel.playerState
                .map { it.currentTrack?.id to it.currentTrack?.localFilePath }
                .distinctUntilChanged()
        }
    }.collectAsStateWithLifecycle(
        initialValue = if (isSongsTab) {
            viewModel.playerState.value.let { it.currentTrack?.id to it.currentTrack?.localFilePath }
        } else {
            null to null
        }
    )
    val staticRenderFlags by remember {
        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
            .map { Triple(it.allowRgb565, it.isReducedMotion, it.tier) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.let {
            Triple(it.allowRgb565, it.isReducedMotion, it.tier)
        }
    )
    val allowRgb565 = staticRenderFlags.first
    val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current || staticRenderFlags.second
    val perfTier = staticRenderFlags.third
    // Keep the top bar pinned open while the user is interacting with it
    // (controls drawer, sort menu, selection mode); otherwise it collapses
    // away with list scroll and returns on scroll-up.
    val prevHeaderLocked = remember { mutableStateOf(false) }
    androidx.compose.runtime.SideEffect {
        val locked = overlayState.isExpanded || showSortMenu || isSelectionMode
        if (locked != prevHeaderLocked.value) {
            prevHeaderLocked.value = locked
            headerState.isLockedExpanded = locked
            // Animate open on lock engage — never snap (teleport) the bar.
            if (locked) headerState.expandAnimated()
        }
    }
    val isExtracting by remember(viewModel) {
        viewModel.libraryExtractionStatus.map { it.isExtracting }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.libraryExtractionStatus.value.isExtracting)

    val searchFilter by viewModel.librarySearchFilter.collectAsStateWithLifecycle()

    val currentSortModeName by viewModel.librarySortMode.collectAsStateWithLifecycle()
    val currentSortMode = remember(currentSortModeName) {
        runCatching { SortMode.valueOf(currentSortModeName) }.getOrDefault(SortMode.DATE_ADDED)
    }
    val isDescending by viewModel.librarySortDescending.collectAsStateWithLifecycle()

    val selectedFolderFilter by viewModel.libraryFolderFilter.collectAsStateWithLifecycle()
    val quickFilter by viewModel.libraryQuickFilter.collectAsStateWithLifecycle()
    val libraryScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    val selectedKeysProvider = remember(selectedTrackKeysState) { { selectedTrackKeysState.value } }

    val currentFilteredRef by androidx.compose.runtime.rememberUpdatedState(filtered)
    val currentPlayingIdentityRef by androidx.compose.runtime.rememberUpdatedState(playingIdentity)
    val (currentPlayingId, currentPlayingPath) = playingIdentity
    val playingIndexInList by remember(isSongsTab) {
        derivedStateOf {
            val (playingId, playingPath) = currentPlayingIdentityRef
            val list = currentFilteredRef
            if (!isSongsTab || (playingId == null && playingPath.isNullOrBlank())) {
                -1
            } else {
                list.indexOfFirst { track ->
                    (playingId != null && playingId == track.id) ||
                        (!playingPath.isNullOrBlank() && playingPath == track.localFilePath)
                }
            }
        }
    }
    val onEnterSelectionWithKeyStable = remember {
        { key: String ->
            isSelectionMode = true
            selectedTrackKeysState.value = selectedTrackKeysState.value + key
        }
    }
    val onToggleSelectedKeyStable = remember {
        { key: String ->
            val cur = selectedTrackKeysState.value
            selectedTrackKeysState.value = if (key in cur) cur - key else cur + key
        }
    }
    val onExitSelectionModeStable = remember {
        {
            isSelectionMode = false
            selectedTrackKeysState.value = emptySet()
        }
    }
    val onOpenTrackOptionsStable = remember {
        { track: DownloadedTrack -> activeOptionsTrack = track }
    }
    val onDismissTrackOptionsStable = remember {
        { activeOptionsTrack = null }
    }
    val onViewAlbumFromTrackStable = remember {
        { album: AlbumInfo ->
            selectedAlbum = album
            selectedCategory = LibraryCategory.ALBUMS
        }
    }
    val onViewArtistFromTrackStable = remember {
        { artist: ArtistInfo ->
            selectedArtist = artist
            selectedCategory = LibraryCategory.ARTISTS
        }
    }
    val onOpenPlaylistPickerStable = remember {
        { tracks: List<DownloadedTrack> -> playlistPickerTracks = tracks }
    }
    androidx.compose.runtime.LaunchedEffect(songListState) {
        androidx.compose.runtime.snapshotFlow { songListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling) activeOptionsTrack = null
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(songListState, scrolling)
            }
    }
    var hasInitializedSortScroll by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(currentSortMode, isDescending) {
        if (!hasInitializedSortScroll) {
            hasInitializedSortScroll = true
        } else if (filtered.isNotEmpty()) {
            runCatching { songListState.scrollToItem(0) }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(songListState, false)
        }
    }

    val hasLibrarySubNavigation by remember(overlayState, selectedFolderFilter) {
        derivedStateOf {
            overlayState.isExpanded ||
                isSelectionMode ||
                selectedAlbum != null ||
                selectedArtist != null ||
                selectedGenre != null ||
                selectedPlaylist != null ||
                selectedFolderFilter != null ||
                isSearchActive ||
                selectedCategory != LibraryCategory.SONGS
        }
    }

    BackHandler(enabled = hasLibrarySubNavigation) {
        when {
            overlayState.isExpanded -> overlayState.collapse()
            isSelectionMode -> {
                isSelectionMode = false
                selectedTrackKeysState.value = emptySet()
            }
            selectedAlbum != null -> selectedAlbum = null
            selectedArtist != null -> selectedArtist = null
            selectedGenre != null -> selectedGenre = null
            selectedPlaylist != null -> selectedPlaylist = null
            selectedFolderFilter != null -> viewModel.setLibraryFolderFilter(null)
            isSearchActive -> {
                isSearchActive = false
                viewModel.setLibrarySearchFilter("")
            }
            selectedCategory != LibraryCategory.SONGS -> {
                selectedCategory = LibraryCategory.SONGS
            }
        }
    }

    LibraryModalsHost(
        viewModel = viewModel,
        appColors = appColors,
        showRewindSheet = showRewindSheet,
        onDismissRewind = { showRewindSheet = false },
        showFolderTreeSheet = showFolderTreeSheet,
        onDismissFolderTree = { showFolderTreeSheet = false },
        showLibraryDoctorSheet = showLibraryDoctorSheet,
        onDismissLibraryDoctor = { showLibraryDoctorSheet = false },
        showCreatePlaylistDialog = showCreatePlaylistDialog,
        onDismissCreatePlaylist = { showCreatePlaylistDialog = false },
        showImportPlaylistDialog = showImportPlaylistDialog,
        onDismissImportPlaylist = { showImportPlaylistDialog = false },
        playlistPickerTracks = playlistPickerTracks,
        onOpenPlaylistPicker = { tracks -> playlistPickerTracks = tracks },
        onDismissPlaylistPicker = { playlistPickerTracks = emptyList() },
        isSelectionMode = isSelectionMode,
        onExitSelectionMode = {
            isSelectionMode = false
            selectedTrackKeysState.value = emptySet()
        }
    )

    val quickFilterOptions = remember {
        listOf(
            "ALL" to "All",
            "FAVORITES" to "Favorites",
            "LOSSLESS" to "Lossless",
            "LYRICS" to "With Lyrics"
        )
    }

    val hiddenFoldersCount by remember(viewModel) {
        viewModel.settings.map { it.hiddenLibraryFolders.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.hiddenLibraryFolders.size)
    val activeFilterCount by remember(selectedFolderFilter, quickFilter, hiddenFoldersCount) {
        derivedStateOf {
            (if (selectedFolderFilter != null) 1 else 0) +
                (if (selectedCategory == LibraryCategory.SONGS && quickFilter != "ALL") 1 else 0) +
                (if (hiddenFoldersCount > 0) 1 else 0)
        }
    }
    val chevronRotationState = animateFloatAsState(
        targetValue = if (overlayState.isExpanded) 180f else 0f,
        animationSpec = if (isReducedMotion) {
            com.anuj.obsidian.ui.animation.ObsidianMotion.Micro.QuickFadeTween
        } else {
            com.anuj.obsidian.ui.animation.ObsidianMotion.Micro.ChevronRotate
        },
        label = "library_controls_chevron_rot"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(combinedNestedScrollConnection)
    ) {
      // Top bar (category strip + status/sort bar) scrolls away with the
      // list and returns on scroll-up. POTATO tier skips the alpha fade
      // (reduced-motion path) to save overdraw on weak hardware.
      Column(
          modifier = Modifier.collapsibleLibraryHeader(
              state = headerState,
              reducedMotion = isReducedMotion ||
                  perfTier == com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO
          )
      ) {
        // 1. Compact Primary Category Strip (Isolated slot keeps category counts out of LibraryScreen root)
        LibraryCategoryStripSlot(
            viewModel = viewModel,
            selectedCategory = selectedCategory,
            totalTracksCount = totalTracksCount,
            detectedFoldersCount = detectedFolders.size,
            isReducedMotion = isReducedMotion,
            appColors = appColors,
            onSelectCategory = { cat ->
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                overlayState.collapse()
                headerState.expandAnimated()
                selectedCategory = cat
                selectedAlbum = null
                selectedArtist = null
                selectedGenre = null
                selectedPlaylist = null
                if (cat == LibraryCategory.FOLDERS) {
                    onOpenFolderExplorer()
                }
            }
        )

        LibraryStatusAndSortBarSlot(
            viewModel = viewModel,
            appColors = appColors,
            haptic = haptic,
            selectedCategory = selectedCategory,
            isSelectionMode = isSelectionMode,
            filtered = filtered,
            selectedKeysProvider = selectedKeysProvider,
            onUpdateSelectedKeys = { next -> selectedTrackKeysState.value = next },
            onExitSelectionMode = onExitSelectionModeStable,
            onEnterSelectionMode = { isSelectionMode = true },
            overlayState = overlayState,
            activeFilterCount = activeFilterCount,
            chevronRotationState = chevronRotationState,
            currentSortMode = currentSortMode,
            isDescending = isDescending,
            detectedFoldersCount = detectedFolders.size,
            songListState = songListState,
            playingIndexInList = playingIndexInList,
            onJumpToPlaying = { songsHeaderOffset ->
                if (playingIndexInList in currentFilteredRef.indices) {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    overlayState.collapse()
                    val targetLazyIndex = playingIndexInList + songsHeaderOffset
                    libraryScope.launch {
                        runCatching { songListState.animateScrollToItem(targetLazyIndex, animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Component.Smooth) }
                    }
                }
            },
            isSearchActive = isSearchActive,
            searchFilter = searchFilter,
            onToggleSearch = { isSearchActive = !isSearchActive },
            onOpenGlobalSearch = onOpenGlobalSearch,
            showSortMenu = showSortMenu,
            onShowSortMenuChanged = { showSortMenu = it }
        )

      }

        // 3. Content + Anchored Zero-Shift Collapsible Controls Overlay Container
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                val linkedFoldersForRecovery by remember(viewModel) {
                    viewModel.settings.map { it.linkedMusicFolders }.distinctUntilChanged()
                }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.linkedMusicFolders)
                com.anuj.obsidian.ui.components.PermissionRecoveryBanner(
                    viewModel = viewModel,
                    localTrackCount = totalTracksCount,
                    linkedMusicFolders = linkedFoldersForRecovery,
                    modifier = Modifier.padding(horizontal = DesignTokens.Spacing.md, vertical = 6.dp)
                )

        // Search Bar Collapsible View
        AnimatedVisibility(
            visible = isSearchActive,
            enter = com.anuj.obsidian.ui.animation.MotionSpec.ExpandPanelEnter,
            exit = com.anuj.obsidian.ui.animation.MotionSpec.ExpandPanelExit
        ) {
            OutlinedTextField(
                value = searchFilter,
                onValueChange = { viewModel.setLibrarySearchFilter(it) },
                placeholder = { Text("Filter by title, artist, album...", color = appColors.textMuted, fontSize = DesignTokens.Type.body) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary) },
                trailingIcon = {
                    if (searchFilter.isNotBlank()) {
                        IconButton(onClick = { viewModel.setLibrarySearchFilter("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear", tint = appColors.textMuted)
                        }
                    }
                },
                singleLine = true,
                shape = ObsidianShapes.Dp14,
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary,
                    focusedContainerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    unfocusedContainerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.xs)
            )
        }

        // Live Paced 1-by-1 Extraction Progress Pill (isolated slot stops per-track root recompositions)
        LibraryExtractionBannerSlot(
            viewModel = viewModel,
            appColors = appColors
        )

        // Category Content Switcher (Zero-Relayout Directional Spring Slide)
        AnimatedContent(
            targetState = selectedCategory,
            contentAlignment = Alignment.TopStart,
            transitionSpec = {
                val transform = if (isReducedMotion) {
                    com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
                        .togetherWith(com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut)
                } else {
                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                    val slideSpring = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
                    (slideInHorizontally(slideSpring) { dir * it / 5 } +
                        fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring))
                        .togetherWith(
                            slideOutHorizontally(slideSpring) { -dir * it / 6 } +
                                fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring)
                        )
                }
                transform.using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> androidx.compose.animation.core.snap() })
            },
            label = "LibraryCategorySwitcher",
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) { activeCategory ->
            when (activeCategory) {
                LibraryCategory.SONGS -> {
                    LibrarySongsTab(
                        viewModel = viewModel,
                        appColors = appColors,
                        filtered = filtered,
                        songListState = songListState,
                        currentSortMode = currentSortMode,
                        searchFilter = searchFilter,
                        quickFilter = quickFilter,
                        selectedFolderFilter = selectedFolderFilter,
                        currentPlayingId = currentPlayingId,
                        currentPlayingPath = currentPlayingPath,
                        allowRgb565 = allowRgb565,
                        isReducedMotion = isReducedMotion,
                        isSelectionMode = isSelectionMode,
                        selectedKeysProvider = selectedKeysProvider,
                        onEnterSelectionWithKey = onEnterSelectionWithKeyStable,
                        onToggleSelectedKey = onToggleSelectedKeyStable,
                        onExitSelectionMode = onExitSelectionModeStable,
                        onOpenTrackOptions = onOpenTrackOptionsStable,
                        activeOptionsTrack = activeOptionsTrack,
                        onDismissOptionsTrack = onDismissTrackOptionsStable,
                        onViewAlbumFromTrack = onViewAlbumFromTrackStable,
                        onViewArtistFromTrack = onViewArtistFromTrackStable,
                        onOpenPlaylistPicker = onOpenPlaylistPickerStable
                    )
                }

            LibraryCategory.ALBUMS -> {
                AnimatedContent(
                    targetState = selectedAlbum,
                    transitionSpec = {
                        if (isReducedMotion) {
                            com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
                                .togetherWith(com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut)
                        } else if (targetState != null) {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        } else {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        }
                    },
                    label = "albumDetailDrillDown"
                ) { activeAlbum ->
                    if (activeAlbum != null) {
                        AlbumDetailView(
                            album = activeAlbum,
                            onBack = { selectedAlbum = null },
                            viewModel = viewModel
                        )
                    } else {
                        val albumsList by viewModel.libraryAlbums.collectAsStateWithLifecycle()
                        val onSelectAlbumStable = remember { { album: AlbumInfo -> selectedAlbum = album } }
                        AlbumGrid(
                            albums = albumsList,
                            onSelectAlbum = onSelectAlbumStable
                        )
                    }
                }
            }

            LibraryCategory.ARTISTS -> {
                AnimatedContent(
                    targetState = selectedArtist,
                    transitionSpec = {
                        if (isReducedMotion) {
                            com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
                                .togetherWith(com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut)
                        } else if (targetState != null) {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        } else {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        }
                    },
                    label = "artistDetailDrillDown"
                ) { activeArtist ->
                    if (activeArtist != null) {
                        ArtistDetailView(
                            artist = activeArtist,
                            onBack = { selectedArtist = null },
                            viewModel = viewModel
                        )
                    } else {
                        val artistsList by viewModel.libraryArtists.collectAsStateWithLifecycle()
                        val onSelectArtistStable = remember { { artist: ArtistInfo -> selectedArtist = artist } }
                        ArtistGrid(
                            artists = artistsList,
                            onSelectArtist = onSelectArtistStable
                        )
                    }
                }
            }

            LibraryCategory.GENRES -> {
                AnimatedContent(
                    targetState = selectedGenre,
                    transitionSpec = {
                        if (isReducedMotion) {
                            com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
                                .togetherWith(com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut)
                        } else if (targetState != null) {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        } else {
                            (slideInHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                (slideOutHorizontally(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                                    fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring))
                        }
                    },
                    label = "genreDetailDrillDown"
                ) { activeGenre ->
                    if (activeGenre != null) {
                        GenreDetailView(
                            genre = activeGenre,
                            onBack = { selectedGenre = null },
                            viewModel = viewModel
                        )
                    } else {
                        val genresList by viewModel.libraryGenres.collectAsStateWithLifecycle()
                        val onSelectGenreStable = remember { { genre: GenreInfo -> selectedGenre = genre } }
                        GenreGrid(
                            genres = genresList,
                            onSelectGenre = onSelectGenreStable
                        )
                    }
                }
            }

            LibraryCategory.PLAYLISTS -> {
                LibraryPlaylistsTab(
                    viewModel = viewModel,
                    appColors = appColors,
                    isReducedMotion = isReducedMotion,
                    selectedPlaylist = selectedPlaylist,
                    onSelectPlaylist = { selectedPlaylist = it },
                    onOpenCreatePlaylistDialog = { showCreatePlaylistDialog = true },
                    onOpenImportPlaylistDialog = { showImportPlaylistDialog = true }
                )
            }

            LibraryCategory.ONLINE_PLAYLISTS -> {
                LibraryOnlinePlaylistsTab(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }

            LibraryCategory.FOLDERS -> {
                FolderHierarchyScreen(
                    viewModel = viewModel,
                    onBack = { selectedCategory = LibraryCategory.SONGS }
                )
            }

            LibraryCategory.ANALYTICS -> {
                AnalyticsScreen(
                    viewModel = viewModel,
                    onBack = { selectedCategory = LibraryCategory.SONGS }
                )
            }
        }
        }
            }

            LibraryToolsOverlayPanel(
                viewModel = viewModel,
                appColors = appColors,
                overlayState = overlayState,
                isReducedMotion = isReducedMotion,
                isExtracting = isExtracting,
                activeFilterCount = activeFilterCount,
                selectedCategory = selectedCategory,
                selectedFolderFilter = selectedFolderFilter,
                quickFilter = quickFilter,
                quickFilterOptions = quickFilterOptions,
                totalTracksCount = totalTracksCount,
                detectedFolders = detectedFolders,
                onManageFolders = onManageFolders,
                onOpenFolderExplorer = onOpenFolderExplorer,
                onOpenFolderTreeSheet = { showFolderTreeSheet = true },
                onOpenRewindSheet = { showRewindSheet = true },
                onOpenLibraryDoctorSheet = { onOpenLibraryHealth() }
            )
        }
    }
}


