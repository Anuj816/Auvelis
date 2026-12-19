package com.anuj.obsidian.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.components.mornye.MornyeTextField
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val SelectableTrackRowShape = ObsidianShapes.Dp10
private val SelectableArtShape = ObsidianShapes.Dp8
private val SelectedBadgeShape = ObsidianShapes.Dp12
private val SheetDragHandleShape = ObsidianShapes.Dp2

private fun selectionKeyFor(track: DownloadedTrack): String =
    if (track.id > 0L) "id:${track.id}" else "path:${track.localFilePath}:${track.title}:${track.artist}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectSongsForQueueSheet(
    allTracks: List<DownloadedTrack>,
    onAddNext: (List<DownloadedTrack>) -> Unit,
    onAddEnd: (List<DownloadedTrack>) -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val allowRgb565 = remember {
        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565
    }
    var searchQuery by remember { mutableStateOf("") }
    var selectedTrackKeys by remember { mutableStateOf(setOf<String>()) }

    val useAsyncFilter = allTracks.size > 200
    val syncFilterBundle = remember(allTracks, searchQuery, useAsyncFilter) {
        if (useAsyncFilter) {
            null
        } else {
            val q = searchQuery.trim()
            val tracks = if (q.isEmpty()) {
                allTracks
            } else {
                allTracks.filter {
                    it.title.contains(q, ignoreCase = true) ||
                        it.artist.contains(q, ignoreCase = true) ||
                        it.album.contains(q, ignoreCase = true)
                }
            }
            val keySet = HashSet<String>(tracks.size).apply {
                for (i in tracks.indices) add(selectionKeyFor(tracks[i]))
            }
            val lazyKeys = com.anuj.obsidian.ui.screens.buildUniqueHomeLazyKeys(tracks) { track ->
                "qsel_${selectionKeyFor(track)}"
            }
            Triple(tracks, keySet, lazyKeys)
        }
    }
    var asyncFilterBundle by remember {
        mutableStateOf(
            Triple(emptyList<DownloadedTrack>(), emptySet<String>(), emptyList<String>())
        )
    }
    LaunchedEffect(allTracks, searchQuery, useAsyncFilter) {
        if (useAsyncFilter) {
            val computed = withContext(Dispatchers.Default) {
                val q = searchQuery.trim()
                val tracks = if (q.isEmpty()) {
                    allTracks
                } else {
                    allTracks.filter {
                        it.title.contains(q, ignoreCase = true) ||
                            it.artist.contains(q, ignoreCase = true) ||
                            it.album.contains(q, ignoreCase = true)
                    }
                }
                val keySet = HashSet<String>(tracks.size).apply {
                    for (i in tracks.indices) add(selectionKeyFor(tracks[i]))
                }
                val lazyKeys = com.anuj.obsidian.ui.screens.buildUniqueHomeLazyKeys(tracks) { track ->
                    "qsel_${selectionKeyFor(track)}"
                }
                Triple(tracks, keySet, lazyKeys)
            }
            asyncFilterBundle = computed
        }
    }
    val effectiveBundle = syncFilterBundle ?: asyncFilterBundle
    val filteredTracks = effectiveBundle.first
    val filteredKeysSet = effectiveBundle.second
    val selectableTrackKeys = effectiveBundle.third
    val allSelected by remember(filteredKeysSet) {
        derivedStateOf {
            filteredKeysSet.isNotEmpty() &&
                selectedTrackKeys.size >= filteredKeysSet.size &&
                selectedTrackKeys.containsAll(filteredKeysSet)
        }
    }
    val selectedCount = selectedTrackKeys.size

    @OptIn(ExperimentalFoundationApi::class)
    val sheetListPrefetch = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
    @OptIn(ExperimentalFoundationApi::class)
    val sheetListState = rememberLazyListState(prefetchStrategy = sheetListPrefetch)
    LaunchedEffect(sheetListState) {
        snapshotFlow { sheetListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false)
        }
    }

    MornyeModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = appColors.textPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 44.dp, height = 4.dp)
                    .graphicsLayer {
                        shape = SheetDragHandleShape
                        clip = true
                    }
                    .background(appColors.surfaceBorder)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "SELECT FOR NEXT QUEUE",
                        color = appColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Text(
                        text = "Add Songs to Queue",
                        color = appColors.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                MornyeIconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = appColors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

            // Search Bar
            MornyeTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text("Search songs by title or artist...", color = appColors.textMuted, fontSize = 13.sp)
                },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        MornyeIconButton(onClick = { searchQuery = "" }) {
                            Icon(imageVector = Icons.Default.Close, contentDescription = "Clear", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
                    keyboardController?.hide()
                    focusManager.clearFocus(force = true)
                }),
                singleLine = true,
                shape = ObsidianShapes.Dp12,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = appColors.surfaceBorder,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary,
                    focusedContainerColor = appColors.surfaceElevated,
                    unfocusedContainerColor = appColors.surfaceElevated
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Quick Selection Row (Select All / Counter)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable {
                        selectedTrackKeys = if (allSelected) {
                            selectedTrackKeys - filteredKeysSet
                        } else {
                            selectedTrackKeys + filteredKeysSet
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.SelectAll,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (allSelected) "Deselect All" else "Select All (${filteredTracks.size})",
                        color = appColors.primary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Surface(
                    color = Color.Transparent,
                    shape = SelectedBadgeShape,
                    modifier = Modifier.obsidianMaterialSurface(
                        shape = SelectedBadgeShape,
                        containerColor = appColors.surfaceElevated,
                        borderColor = if (selectedCount > 0) appColors.primary else appColors.surfaceBorder,
                        elevated = selectedCount > 0,
                        accentTint = if (selectedCount > 0) appColors.primary else null,
                        accentBlend = 0.14f
                    )
                ) {
                    Text(
                        text = "$selectedCount selected",
                        color = if (selectedCount > 0) appColors.primary else appColors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Track Selection List
            LazyColumn(
                state = sheetListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(
                    items = filteredTracks,
                    key = { index, track ->
                        selectableTrackKeys.getOrElse(index) { "qsel_${selectionKeyFor(track)}" }
                    },
                    contentType = { _, _ -> "selectable_track" }
                ) { _, track ->
                    val trackKey = remember(track.id, track.localFilePath, track.title, track.artist) {
                        selectionKeyFor(track)
                    }
                    val hasArt = remember(track.id, track.albumArtUrl, track.localFilePath) {
                        hasRealArtwork(track)
                    }
                    val isSelected = trackKey in selectedTrackKeys
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = SelectableTrackRowShape,
                                containerColor = appColors.surfaceElevated,
                                borderColor = if (isSelected) appColors.primary else appColors.surfaceBorder,
                                elevated = isSelected,
                                accentTint = if (isSelected) appColors.primary else null,
                                accentBlend = 0.12f
                            )
                            .clickable {
                                selectedTrackKeys = if (isSelected) {
                                    selectedTrackKeys - trackKey
                                } else {
                                    selectedTrackKeys + trackKey
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { checked ->
                                selectedTrackKeys = if (checked) {
                                    selectedTrackKeys + trackKey
                                } else {
                                    selectedTrackKeys - trackKey
                                }
                            },
                            colors = CheckboxDefaults.colors(
                                checkedColor = appColors.primary,
                                checkmarkColor = appColors.onPrimary,
                                uncheckedColor = appColors.textMuted
                            ),
                            modifier = Modifier.size(28.dp)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .graphicsLayer {
                                    shape = SelectableArtShape
                                    clip = true
                                }
                                .background(appColors.surfaceCard)
                                .obsidianMaterialSurface(
                                    shape = SelectableArtShape,
                                    containerColor = appColors.surfaceCard,
                                    borderColor = appColors.surfaceBorder.copy(alpha = 0.55f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (hasArt) {
                                AsyncImage(
                                    model = remember(track.id, track.albumArtUrl, track.localFilePath, allowRgb565) {
                                        ImageRequest.Builder(context)
                                            .data(track)
                                            .memoryCacheKey("thumb_${track.id}_${track.localFilePath.hashCode()}")
                                            .size(128)
                                            .allowRgb565(allowRgb565)
                                            .precision(coil.size.Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                TrackArtworkPlaceholder(
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 8.dp,
                                    iconSize = 16.dp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = if (isSelected) appColors.primary else appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${track.artist} • ${track.format.uppercase()}",
                                color = appColors.textSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            text = formatSecToTime(track.durationSeconds),
                            color = appColors.textMuted,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Action Buttons Row (Play Next vs Add to Queue)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Play Next Button (Highest priority)
                MornyeButton(
                    onClick = {
                        if (selectedTrackKeys.isNotEmpty()) {
                            val resolved = allTracks.filter { selectionKeyFor(it) in selectedTrackKeys }
                            if (resolved.isNotEmpty()) {
                                onAddNext(resolved)
                                onDismiss()
                            }
                        }
                    },
                    enabled = selectedCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary,
                        disabledContainerColor = appColors.surfaceBorder,
                        disabledContentColor = appColors.textMuted
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("play_next_selected_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Play Next ($selectedCount)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                }

                // Add to End of Queue Button
                MornyeButton(
                    onClick = {
                        if (selectedTrackKeys.isNotEmpty()) {
                            val resolved = allTracks.filter { selectionKeyFor(it) in selectedTrackKeys }
                            if (resolved.isNotEmpty()) {
                                onAddEnd(resolved)
                                onDismiss()
                            }
                        }
                    },
                    enabled = selectedCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.surfaceElevated,
                        contentColor = appColors.textPrimary,
                        disabledContainerColor = appColors.surfaceBorder,
                        disabledContentColor = appColors.textMuted
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("add_to_queue_selected_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Add to Queue ($selectedCount)",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}
