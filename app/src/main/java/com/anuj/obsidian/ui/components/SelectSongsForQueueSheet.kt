package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor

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
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(sheetListState, scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(sheetListState, false)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        contentColor = appColors.textPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .graphicsLayer {
                        shape = SheetDragHandleShape
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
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
                        color = appColors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.05.sp
                    )
                    Text(
                        text = "Add Songs to Queue",
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.4).sp
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = appColors.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

            // Search Bar
            OutlinedTextField(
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
                        IconButton(onClick = { searchQuery = "" }) {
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
                shape = ObsidianShapes.Dp14,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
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
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp10)
                        .clickable {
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
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Surface(
                    shape = SelectedBadgeShape,
                    color = if (selectedCount > 0) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(
                        0.75.dp,
                        if (selectedCount > 0) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Text(
                        text = "$selectedCount selected",
                        color = if (selectedCount > 0) appColors.primary else appColors.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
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
                    Surface(
                        shape = SelectableTrackRowShape,
                        color = if (isSelected) appColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                        border = if (isSelected) BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressSpring(scaleDown = 0.98f, shape = SelectableTrackRowShape)
                            .clickable {
                                selectedTrackKeys = if (isSelected) {
                                    selectedTrackKeys - trackKey
                                } else {
                                    selectedTrackKeys + trackKey
                                }
                            }
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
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
                                checkmarkColor = computeContrastOnColor(appColors.primary),
                                uncheckedColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            ),
                            modifier = Modifier.size(28.dp)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Surface(
                            shape = SelectableArtShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.size(42.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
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
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = if (isSelected) appColors.primary else appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 14.sp,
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
                Button(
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
                        contentColor = computeContrastOnColor(appColors.primary),
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        disabledContentColor = appColors.textMuted
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp12)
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
                        fontSize = 13.sp
                    )
                }

                // Add to End of Queue Button
                Button(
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
                        containerColor = appColors.primary.copy(alpha = 0.16f),
                        contentColor = appColors.primary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        disabledContentColor = appColors.textMuted
                    ),
                    border = BorderStroke(
                        0.75.dp,
                        appColors.primary.copy(alpha = 0.30f)
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp12)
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
