package com.anuj.obsidian.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.FastScrollSection
import com.anuj.obsidian.ui.components.MadeByAnujFooter
import com.anuj.obsidian.ui.components.MadeByAnujPill
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildAlphabeticalSections
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.util.TrackShareHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal fun trackSelectionKey(track: DownloadedTrack): String =
    if (track.id > 0L) "id:${track.id}" else "path:${track.localFilePath}:${track.title}"

@Composable
internal fun RowScope.LibrarySelectionStatusActions(
    filtered: List<DownloadedTrack>,
    selectedKeysProvider: () -> Set<String>,
    appColors: AppThemePalette,
    onUpdateSelectedKeys: (Set<String>) -> Unit,
    onExitSelection: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val selectedKeys = selectedKeysProvider()
    val allSelected = filtered.isNotEmpty() && selectedKeys.size >= filtered.size
    Text(
        text = "${selectedKeys.size} selected",
        color = appColors.primary,
        fontSize = DesignTokens.Type.body,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.weight(1f)
    )
    TextButton(
        onClick = {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
            onUpdateSelectedKeys(
                if (allSelected) {
                    emptySet()
                } else {
                    filtered.mapTo(LinkedHashSet(filtered.size)) { trackSelectionKey(it) }
                }
            )
        },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("library_select_all_btn")
    ) {
        Text(
            text = if (allSelected) "Clear All" else "Select All",
            color = appColors.primary,
            fontSize = DesignTokens.Type.caption,
            fontWeight = FontWeight.Bold
        )
    }
    IconButton(
        onClick = onExitSelection,
        modifier = Modifier
            .size(48.dp)
            .testTag("library_exit_selection_btn")
    ) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Exit Selection Mode",
            tint = appColors.textSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
internal fun LibrarySongsTab(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    filtered: List<DownloadedTrack>,
    songListState: LazyListState,
    currentSortMode: SortMode,
    searchFilter: String,
    quickFilter: String,
    selectedFolderFilter: String?,
    currentPlayingId: Long?,
    currentPlayingPath: String?,
    allowRgb565: Boolean,
    isReducedMotion: Boolean,
    isSelectionMode: Boolean,
    selectedKeysProvider: () -> Set<String>,
    onEnterSelectionWithKey: (String) -> Unit,
    onToggleSelectedKey: (String) -> Unit,
    onExitSelectionMode: () -> Unit,
    onOpenTrackOptions: (DownloadedTrack) -> Unit,
    activeOptionsTrack: DownloadedTrack?,
    onDismissOptionsTrack: () -> Unit,
    onViewAlbumFromTrack: (AlbumInfo) -> Unit,
    onViewArtistFromTrack: (ArtistInfo) -> Unit,
    onOpenPlaylistPicker: (List<DownloadedTrack>) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    // Register scroll activity so the nav glass backdrop refreshes while
    // this list moves behind it (mirrors LyricsSheet/Home registration).
    LaunchedEffect(songListState) {
        snapshotFlow { songListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(songListState, scrolling)
            }
    }
    DisposableEffect(songListState) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(songListState, false)
        }
    }
    val currentFilteredRef by rememberUpdatedState(filtered)
    val currentSelectionMode by rememberUpdatedState(isSelectionMode)
    val currentSelectedKeysProvider by rememberUpdatedState(selectedKeysProvider)
    var showBatchActionsSheet by remember { mutableStateOf(false) }
    var batchActionTracks by remember { mutableStateOf<List<DownloadedTrack>>(emptyList()) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Top
    ) {
        if (filtered.isEmpty()) {
            val hiddenFoldersCount by remember(viewModel) {
                viewModel.settings
                    .map { it.hiddenLibraryFolders.size }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.hiddenLibraryFolders.size)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = when {
                            searchFilter.isNotBlank() -> "No matching tracks found."
                            quickFilter == "FAVORITES" -> "No favorite tracks yet. Tap the heart on any song."
                            quickFilter == "LOSSLESS" -> "No lossless/Hi-Res tracks in this view."
                            quickFilter == "LYRICS" -> "No tracks with saved lyrics in this view."
                            hiddenFoldersCount > 0 -> "All songs are currently in hidden folders ($hiddenFoldersCount hidden)."
                            else -> "No tracks in library."
                        },
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.body
                    )
                    if (quickFilter != "ALL" || searchFilter.isNotBlank() || selectedFolderFilter != null || hiddenFoldersCount > 0) {
                        TextButton(
                            onClick = {
                                viewModel.setLibraryQuickFilter("ALL")
                                viewModel.setLibrarySearchFilter("")
                                viewModel.setLibraryFolderFilter(null)
                                if (hiddenFoldersCount > 0) {
                                    viewModel.showAllHiddenFolders()
                                }
                            }
                        ) {
                            Text(
                                text = if (hiddenFoldersCount > 0 && quickFilter == "ALL" && searchFilter.isBlank() && selectedFolderFilter == null) {
                                    "Show Hidden Folders ($hiddenFoldersCount)"
                                } else {
                                    "Reset Filters"
                                },
                                color = appColors.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    MadeByAnujPill(
                        compact = true,
                        accentColor = appColors.primary
                    )
                }
            }
        } else {
            val onSelectSong = remember(viewModel, onToggleSelectedKey) {
                { selected: DownloadedTrack ->
                    if (currentSelectionMode) {
                        onToggleSelectedKey(trackSelectionKey(selected))
                    } else {
                        viewModel.playTrackFromList(selected, currentFilteredRef)
                    }
                }
            }
            val onLongPressSong = remember(onEnterSelectionWithKey, onToggleSelectedKey) {
                { selected: DownloadedTrack ->
                    haptic.safePerform(HapticFeedbackType.LongPress)
                    val key = trackSelectionKey(selected)
                    if (!currentSelectionMode) {
                        onEnterSelectionWithKey(key)
                    } else {
                        onToggleSelectedKey(key)
                    }
                }
            }
            val onToggleSongFavorite = remember(viewModel) {
                { selected: DownloadedTrack -> viewModel.toggleFavorite(selected) }
            }
            val onOpenSongOptions = remember(onOpenTrackOptions) {
                { selected: DownloadedTrack -> onOpenTrackOptions(selected) }
            }
            val onSwipePlayNextSong = remember(viewModel, context) {
                { selected: DownloadedTrack ->
                    viewModel.playNext(selected)
                    Toast.makeText(context, "Playing next: ${selected.title}", Toast.LENGTH_SHORT).show()
                }
            }
            val onSwipeAddToQueueSong = remember(viewModel, context) {
                { selected: DownloadedTrack ->
                    viewModel.addToQueue(selected)
                    Toast.makeText(context, "Added to queue: ${selected.title}", Toast.LENGTH_SHORT).show()
                }
            }

            // Lazily resolve selected tracks ONLY when a batch action button is clicked — avoids O(N) list copy on every checkbox toggle
            val resolveSelectedTracks = remember {
                {
                    val keys = currentSelectedKeysProvider()
                    if (keys.isEmpty()) emptyList() else currentFilteredRef.filter { trackSelectionKey(it) in keys }
                }
            }

            val isAlphaSort = currentSortMode == SortMode.TITLE ||
                currentSortMode == SortMode.ARTIST ||
                currentSortMode == SortMode.ALBUM
            val headerOffset = if (!isSelectionMode && filtered.isNotEmpty()) 1 else 0

            val syncFastScrollSections = remember(filtered, currentSortMode, isAlphaSort, headerOffset) {
                if (!isAlphaSort || filtered.isEmpty() || filtered.size > 200) {
                    emptyList()
                } else {
                    buildAlphabeticalSections(
                        itemCount = filtered.size,
                        headerOffset = headerOffset,
                        labelAt = { idx ->
                            val tr = filtered[idx]
                            when (currentSortMode) {
                                SortMode.ARTIST -> tr.artist
                                SortMode.ALBUM -> tr.album
                                else -> tr.title
                            }
                        }
                    )
                }
            }
            var asyncFastScrollSections by remember { mutableStateOf<List<FastScrollSection>>(emptyList()) }
            LaunchedEffect(filtered, currentSortMode, isAlphaSort, headerOffset) {
                if (!isAlphaSort || filtered.size <= 200) {
                    if (asyncFastScrollSections.isNotEmpty()) {
                        asyncFastScrollSections = emptyList()
                    }
                    return@LaunchedEffect
                }
                val snapshot = filtered
                val sortMode = currentSortMode
                val offset = headerOffset
                asyncFastScrollSections = withContext(Dispatchers.Default) {
                    buildAlphabeticalSections(
                        itemCount = snapshot.size,
                        headerOffset = offset,
                        labelAt = { idx ->
                            val tr = snapshot[idx]
                            when (sortMode) {
                                SortMode.ARTIST -> tr.artist
                                SortMode.ALBUM -> tr.album
                                else -> tr.title
                            }
                        }
                    )
                }
            }
            val fastScrollSections = if (filtered.size > 200) asyncFastScrollSections else syncFastScrollSections
            val dateBubbleFormatter = remember {
                java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault())
            }
            val dateBubbleBuffer = remember { java.util.Date() }
            val proportionalLabelProvider = remember(currentSortMode, dateBubbleFormatter, dateBubbleBuffer) {
                { idx: Int ->
                    val tr = currentFilteredRef.getOrNull(idx)
                    when {
                        tr == null -> "#${idx + 1}"
                        currentSortMode == SortMode.DURATION -> formatSecToTime(tr.durationSeconds)
                        currentSortMode == SortMode.DATE_ADDED && tr.dateAddedTimestamp > 0L -> {
                            dateBubbleBuffer.time = tr.dateAddedTimestamp
                            dateBubbleFormatter.format(dateBubbleBuffer)
                        }
                        else -> "#${idx + 1}"
                    }
                }
            }

            val songRowKeys = remember(filtered) {
                val size = filtered.size
                val seenIds = HashSet<Long>(size.coerceAtLeast(16))
                var seenStr: HashMap<String, Int>? = null
                val keys = ArrayList<Any>(size)
                for (i in 0 until size) {
                    val tr = filtered[i]
                    if (tr.id > 0L && seenIds.add(tr.id)) {
                        keys.add(tr.id)
                    } else {
                        val map = seenStr ?: HashMap<String, Int>(16).also { seenStr = it }
                        val base = if (tr.id > 0L) {
                            "id_${tr.id}"
                        } else {
                            "p_${tr.localFilePath.ifBlank { "${tr.title}_${tr.artist}_${tr.durationSeconds}" }}"
                        }
                        val count = map[base] ?: 0
                        map[base] = count + 1
                        keys.add(if (count == 0 && tr.id <= 0L) base else "${base}_dup_${count + 1}")
                    }
                }
                keys
            }
            val shouldTrimOffscreenSongArt = filtered.size > 100

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                LazyColumn(
                    state = songListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = DesignTokens.Spacing.md,
                        end = if (filtered.size >= 8) 24.dp else DesignTokens.Spacing.md,
                        top = 2.dp,
                        bottom = 6.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (!isSelectionMode && filtered.isNotEmpty()) {
                        item(key = "library_editorial_play_shuffle_bar", contentType = "library_action_bar") {
                            val onPlayAllClick = remember(viewModel, haptic) {
                                {
                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                    viewModel.playTrackFromList(
                                        track = currentFilteredRef.firstOrNull(),
                                        list = currentFilteredRef,
                                        forceShuffle = false
                                    )
                                }
                            }
                            val onShuffleAllClick = remember(viewModel, haptic) {
                                {
                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                    viewModel.playTrackFromList(
                                        track = null,
                                        list = currentFilteredRef,
                                        forceShuffle = true
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, bottom = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onPlayAllClick,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = appColors.primary,
                                        contentColor = appColors.onPrimary
                                    ),
                                    shape = ObsidianShapes.Dp16,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp16)
                                        .testTag("library_play_all_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(19.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Play",
                                        fontFamily = ObsidianTheme.displayFont,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Surface(
                                    onClick = onShuffleAllClick,
                                    shape = ObsidianShapes.Dp16,
                                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp16)
                                        .testTag("library_shuffle_all_btn")
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Shuffle,
                                            contentDescription = null,
                                            tint = appColors.textPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Shuffle",
                                            color = appColors.textPrimary,
                                            fontFamily = ObsidianTheme.displayFont,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    itemsIndexed(
                        items = filtered,
                        key = { index, track ->
                            songRowKeys.getOrElse(index) { "${trackSelectionKey(track)}_$index" }
                        },
                        contentType = { _, _ -> "library_song_card" }
                    ) { _, track ->
                        val isPlaying = (currentPlayingId != null && currentPlayingId == track.id) ||
                            (!currentPlayingPath.isNullOrBlank() && currentPlayingPath == track.localFilePath)
                        val rowSelected = if (!isSelectionMode) {
                            false
                        } else {
                            val rowKey = remember(track.id, track.localFilePath, track.title) {
                                trackSelectionKey(track)
                            }
                            remember(rowKey, selectedKeysProvider) {
                                derivedStateOf { rowKey in selectedKeysProvider() }
                            }.value
                        }
                        // The popup anchors to the pressed row: only that row composes the menu.
                        val optionsTarget = activeOptionsTrack
                        val isOptionsTarget = optionsTarget != null &&
                            optionsTarget.id == track.id &&
                            (
                                optionsTarget.id > 0L ||
                                    (
                                        optionsTarget.localFilePath == track.localFilePath &&
                                            optionsTarget.title == track.title
                                        )
                                )
                        val optionsMenu: (@Composable () -> Unit)? = if (isOptionsTarget) {
                            {
                                TrackOptionsMenu(
                                    track = track,
                                    viewModel = viewModel,
                                    appColors = appColors,
                                    onDismiss = onDismissOptionsTrack,
                                    onViewAlbum = onViewAlbumFromTrack,
                                    onViewArtist = onViewArtistFromTrack,
                                    onOpenPlaylistPicker = onOpenPlaylistPicker
                                )
                            }
                        } else {
                            null
                        }
                        ObsidianSongCard(
                            track = track,
                            isPlaying = isPlaying,
                            allowRgb565 = allowRgb565,
                            isReducedMotion = isReducedMotion,
                            inSelectionMode = isSelectionMode,
                            isSelected = rowSelected,
                            onSelectTrack = onSelectSong,
                            onLongPressTrack = onLongPressSong,
                            onToggleFavorite = onToggleSongFavorite,
                            onOptionsClicked = onOpenSongOptions,
                            optionsMenu = optionsMenu,
                            onSwipePlayNext = onSwipePlayNextSong,
                            onSwipeAddToQueue = onSwipeAddToQueueSong,
                            trimOffscreenMemory = shouldTrimOffscreenSongArt,
                            modifier = if (isReducedMotion) {
                                Modifier
                            } else {
                                Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    placementSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
                                )
                            }
                        )
                    }

                    item(key = "library_made_by_anuj_footer", contentType = "made_by_anuj_footer") {
                        MadeByAnujFooter(
                            title = "AUVELIS LIBRARY",
                            subtitle = "${filtered.size} tracks · Offline Audiophile Engine",
                            accentColor = appColors.primary,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }

                    // Page inset already clears mini-player/nav; keep only a small
                    // end gap so list-end has no long blank scroll tail.
                    item(key = "library_songs_bottom_spacer", contentType = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }

                ObsidianVerticalFastScroller(
                    listState = songListState,
                    itemCount = filtered.size,
                    headerOffset = headerOffset,
                    sections = fastScrollSections,
                    proportionalLabelAt = proportionalLabelProvider,
                    // Library page already carries bottomBarInset (nav + mini-player
                    // spacer), so clearances only cover dock/bar heights from here.
                    bottomClearance = if (isSelectionMode) 84.dp else 8.dp
                )

                androidx.compose.animation.AnimatedVisibility(
                    visible = isSelectionMode,
                    enter = fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                        slideInVertically(animationSpec = MotionSpec.SpringExpressiveIntOffset) { it / 2 },
                    exit = fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                        slideOutVertically(animationSpec = MotionSpec.SpringSmoothIntOffset) { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.md)
                        // Just above the mini-player: the page inset below already
                        // clears nav + mini-player, so only a small gap is needed.
                        .padding(bottom = 10.dp)
                ) {
                    val hasSelected by remember(selectedKeysProvider) {
                        derivedStateOf { selectedKeysProvider().isNotEmpty() }
                    }
                    Surface(
                        shape = ObsidianShapes.Dp22,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("library_batch_action_dock")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BatchActionDockItem(
                                icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                                label = "Next",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    val chosen = resolveSelectedTracks()
                                    if (chosen.isNotEmpty()) {
                                        viewModel.addTracksToNextQueue(chosen)
                                        Toast.makeText(
                                            context,
                                            "Playing ${chosen.size} tracks next",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    onExitSelectionMode()
                                }
                            )
                            BatchActionDockItem(
                                icon = Icons.AutoMirrored.Filled.QueueMusic,
                                label = "Queue",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    val chosen = resolveSelectedTracks()
                                    if (chosen.isNotEmpty()) {
                                        viewModel.addTracksToQueue(chosen, playNext = false)
                                        Toast.makeText(
                                            context,
                                            "Added ${chosen.size} tracks to queue",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    onExitSelectionMode()
                                }
                            )
                            BatchActionDockItem(
                                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                                label = "Playlist",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    val chosen = resolveSelectedTracks()
                                    if (chosen.isNotEmpty()) {
                                        onOpenPlaylistPicker(chosen)
                                    }
                                }
                            )
                            BatchActionDockItem(
                                icon = Icons.Default.Favorite,
                                label = "Favorite",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    val chosen = resolveSelectedTracks()
                                    if (chosen.isNotEmpty()) {
                                        viewModel.setFavoriteBatch(chosen, isFavorite = true)
                                    }
                                    onExitSelectionMode()
                                }
                            )
                            BatchActionDockItem(
                                icon = Icons.Default.Share,
                                label = "Share",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("library_batch_share_btn"),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    val chosen = resolveSelectedTracks()
                                    if (chosen.isNotEmpty()) {
                                        TrackShareHelper.shareTracks(context, chosen)
                                    }
                                    onExitSelectionMode()
                                }
                            )
                            BatchActionDockItem(
                                icon = Icons.Default.MoreHoriz,
                                label = "More",
                                enabled = hasSelected,
                                accentColor = appColors.primary,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("library_batch_more_btn"),
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    batchActionTracks = resolveSelectedTracks()
                                    showBatchActionsSheet = true
                                }
                            )
                        }
                    }
                }
            }

            if (showBatchActionsSheet) {
                val chosenTracks = batchActionTracks
                com.anuj.obsidian.ui.screens.library.LibraryBatchActionsSheet(
                    tracks = chosenTracks,
                    onDismiss = { showBatchActionsSheet = false },
                    onPlayNow = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.playTrackFromList(chosenTracks.first(), chosenTracks)
                            Toast.makeText(
                                context,
                                "Playing ${chosenTracks.size} selected tracks",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        onExitSelectionMode()
                    },
                    onPlayNext = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.addTracksToNextQueue(chosenTracks)
                            Toast.makeText(
                                context,
                                "Playing ${chosenTracks.size} tracks next",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        onExitSelectionMode()
                    },
                    onAddToQueue = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.addTracksToQueue(chosenTracks)
                            Toast.makeText(
                                context,
                                "Added ${chosenTracks.size} tracks to queue",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        onExitSelectionMode()
                    },
                    onAddToPlaylist = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            onOpenPlaylistPicker(chosenTracks)
                        }
                    },
                    onFavorite = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.setFavoriteBatch(chosenTracks, isFavorite = true)
                            Toast.makeText(
                                context,
                                "Added ${chosenTracks.size} tracks to favorites",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        onExitSelectionMode()
                    },
                    onUnfavorite = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.setFavoriteBatch(chosenTracks, isFavorite = false)
                            Toast.makeText(
                                context,
                                "Removed ${chosenTracks.size} tracks from favorites",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        onExitSelectionMode()
                    },
                    onShare = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            TrackShareHelper.shareTracks(context, chosenTracks)
                        }
                        onExitSelectionMode()
                    },
                    onRemoveFromLibrary = {
                        showBatchActionsSheet = false
                        if (chosenTracks.isNotEmpty()) {
                            viewModel.removeTracksFromLibrary(chosenTracks) { onExitSelectionMode() }
                        } else {
                            onExitSelectionMode()
                        }
                    }
                )
            }
        }
    }
}

/**
 * Anchored track-options popup for a library song row. Same actions as the old
 * Mornye action sheet, themed with the app palette instead of the player glass.
 */
@Composable
private fun TrackOptionsMenu(
    track: DownloadedTrack,
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onDismiss: () -> Unit,
    onViewAlbum: (AlbumInfo) -> Unit,
    onViewArtist: (ArtistInfo) -> Unit,
    onOpenPlaylistPicker: (List<DownloadedTrack>) -> Unit
) {
    val context = LocalContext.current
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        shape = ObsidianShapes.Dp20,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        tonalElevation = 0.dp,
        modifier = Modifier.widthIn(max = 320.dp)
    ) {
        TrackOptionsMenuItem(
            label = "Play Next",
            icon = Icons.AutoMirrored.Filled.QueueMusic,
            iconTint = appColors.primary,
            onClick = {
                viewModel.playNext(track)
                Toast.makeText(context, "Playing next", Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "Add to Queue",
            icon = Icons.Default.Add,
            iconTint = appColors.primary,
            onClick = {
                viewModel.addToQueue(track)
                Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "Add to Playlist...",
            icon = Icons.AutoMirrored.Filled.PlaylistAdd,
            iconTint = appColors.primary,
            onClick = {
                onDismiss()
                onOpenPlaylistPicker(listOf(track))
            }
        )
        TrackOptionsMenuItem(
            label = "Share Song",
            icon = Icons.Default.Share,
            iconTint = appColors.primary,
            onClick = {
                TrackShareHelper.shareTrack(context, track)
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "Start Song Radio",
            icon = Icons.Default.GraphicEq,
            iconTint = appColors.primary,
            onClick = {
                viewModel.playTrackRadio(track)
                Toast.makeText(context, "Starting ${track.title} Radio", Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = if (track.isFavorite) "Remove from Favorites" else "Add to Favorites",
            icon = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            iconTint = if (track.isFavorite) appColors.primary else appColors.textSecondary,
            onClick = {
                viewModel.toggleFavorite(track)
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "View Album (${track.album})",
            icon = Icons.Default.Album,
            iconTint = appColors.primary,
            onClick = {
                val cachedAlbum = viewModel.libraryAlbums.value.firstOrNull {
                    it.title.equals(track.album.ifBlank { "Unknown Album" }, ignoreCase = true)
                }
                val resolvedAlbum = cachedAlbum ?: run {
                    val albumTracks = viewModel.tracks.value.filter { it.album.equals(track.album, ignoreCase = true) }
                    AlbumInfo(
                        title = track.album.ifBlank { "Unknown Album" },
                        artist = track.artist,
                        coverArtUrl = track.albumArtUrl,
                        year = track.releaseDate.ifBlank { "2024" },
                        tracks = albumTracks.ifEmpty { listOf(track) }
                    )
                }
                onViewAlbum(resolvedAlbum)
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "View Artist (${track.artist})",
            icon = Icons.Default.Person,
            iconTint = appColors.primary,
            onClick = {
                val cachedArtist = viewModel.libraryArtists.value.firstOrNull {
                    it.name.equals(track.artist.ifBlank { "Unknown Artist" }, ignoreCase = true)
                }
                val resolvedArtist = cachedArtist ?: run {
                    val artistTracks = viewModel.tracks.value.filter { it.artist.equals(track.artist, ignoreCase = true) }
                    val distinctAlbums = HashSet<String>(minOf(artistTracks.size, 8))
                    for (t in artistTracks) distinctAlbums.add(t.album)
                    ArtistInfo(
                        name = track.artist.ifBlank { "Unknown Artist" },
                        albumCount = distinctAlbums.size.coerceAtLeast(1),
                        tracks = artistTracks.ifEmpty { listOf(track) }
                    )
                }
                onViewArtist(resolvedArtist)
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "Edit Tags & Metadata",
            icon = Icons.Default.Edit,
            iconTint = appColors.primary,
            onClick = {
                viewModel.openTagInspector(track)
                onDismiss()
            }
        )
        TrackOptionsMenuItem(
            label = "Delete Track",
            icon = Icons.Default.Delete,
            iconTint = ErrorRed,
            destructive = true,
            onClick = {
                viewModel.deleteTrack(track)
                Toast.makeText(context, "Track deleted", Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        )
    }
}

@Composable
private fun TrackOptionsMenuItem(
    label: String,
    icon: ImageVector,
    iconTint: Color,
    onClick: () -> Unit,
    destructive: Boolean = false
) {
    val appColors = ObsidianTheme.colors
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                color = if (destructive) ErrorRed else appColors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        },
        onClick = onClick
    )
}

@Composable
internal fun LibraryJumpToPlayingButton(
    songListState: LazyListState,
    playingIndexInList: Int,
    headerOffset: Int = 0,
    isSelectionMode: Boolean,
    primaryColor: Color,
    onJump: () -> Unit
) {
    val showJumpToPlaying by remember(songListState, playingIndexInList, headerOffset) {
        derivedStateOf {
            if (playingIndexInList < 0) {
                false
            } else {
                val visible = songListState.layoutInfo.visibleItemsInfo
                if (visible.isEmpty()) {
                    false
                } else {
                    val targetLazyIndex = playingIndexInList + headerOffset
                    val firstIdx = visible.first().index
                    val lastIdx = visible.last().index
                    targetLazyIndex < firstIdx || targetLazyIndex > lastIdx
                }
            }
        }
    }
    AnimatedVisibility(
        visible = !isSelectionMode && showJumpToPlaying,
        enter = fadeIn(ObsidianMotion.PlayerFadeEnterSpring) + expandHorizontally(),
        exit = fadeOut(ObsidianMotion.PlayerFadeExitSpring) + shrinkHorizontally()
    ) {
        IconButton(
            onClick = onJump,
            modifier = Modifier
                .size(48.dp)
                .testTag("library_jump_now_playing")
        ) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = "Jump to Now Playing",
                tint = primaryColor,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}
