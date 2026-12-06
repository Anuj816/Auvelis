package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private fun distinctQueueEntriesFast(entries: List<QueueEntry>): List<QueueEntry> {
    val size = entries.size
    if (size <= 1) return entries
    val seen = HashSet<String>(size * 2)
    var hasDuplicate = false
    for (i in 0 until size) {
        if (!seen.add(entries[i].entryId)) {
            hasDuplicate = true
            break
        }
    }
    if (!hasDuplicate) return entries
    val deduped = ArrayList<QueueEntry>(size)
    seen.clear()
    for (i in 0 until size) {
        val entry = entries[i]
        if (seen.add(entry.entryId)) deduped.add(entry)
    }
    return deduped
}

/**
 * Obsidian Inline Queue & 4-Pill Material 3 Hero Controls Row:
 * - Optional scrollable top header slot (used by QueueScreen so its title, action buttons, and search bar scroll with the list)
 * - Compact Now-Playing Header: [52.dp Art] + [Title / Artist] + [Star Favorite] + [More ⋮]
 * - 4-Pill Control Row: [AudioMix] [Shuffle] [Repeat] [Infinity ∞] with Material 3 tonal switch animations
 * - "Continue Playing" header with total song count & "Clear" button
 * - Full scrollable & drag-reorderable queue + upcoming song list inside one unified LazyColumn
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ObsidianInlineQueueView(
    currentTrack: DownloadedTrack?,
    isPlaying: Boolean,
    queueEntries: List<QueueEntry>,
    upcomingEntries: List<QueueEntry>,
    isShuffle: Boolean,
    autoplayMode: AutoplayMode,
    isAudioMixEnabled: Boolean,
    audioMixDurationSec: Float,
    accentColor: Color,
    showCompactHeader: Boolean = true,
    onHeaderArtworkClick: () -> Unit = {},
    onToggleFavorite: (DownloadedTrack) -> Unit = {},
    onOpenTagInspector: (DownloadedTrack) -> Unit = {},
    onToggleAudioMix: (Boolean, Float) -> Unit = { _, _ -> },
    onToggleShuffle: () -> Unit = {},
    onLongClickShuffle: () -> Unit = {},
    onCycleRepeat: () -> Unit = {},
    onToggleInfinityAutoplay: () -> Unit = {},
    onPlayQueueIndex: (Int) -> Unit = {},
    onPlayUpcomingTrack: (DownloadedTrack) -> Unit = {},
    onMoveQueueTrack: (Int, Int) -> Unit = { _, _ -> },
    onReorderUpcomingTrack: (Int, Int) -> Unit = { _, _ -> },
    onCommitQueueOrder: ((List<QueueEntry>) -> Unit)? = null,
    onCommitUpcomingOrder: ((List<QueueEntry>) -> Unit)? = null,
    onRemoveQueueTrack: (Int) -> Unit = {},
    onClearAll: () -> Unit = {},
    onAddSongsClick: (() -> Unit)? = null,
    onReshuffle: (() -> Unit)? = null,
    shuffleModeLabel: String? = null,
    estimatedFinishTime: String? = null,
    estimatedFinishTimeState: State<String?>? = null,
    queueUndoLabel: String? = null,
    onUndoQueueAction: (() -> Unit)? = null,
    onDismissQueueUndo: (() -> Unit)? = null,
    onCloseInlineQueue: (() -> Unit)? = null,
    searchQuery: String = "",
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    onReorderDraggingChanged: (Boolean) -> Unit = {},
    topHeaderSlot: (@Composable () -> Unit)? = null,
    bottomContentPadding: Dp = if (showCompactHeader) 60.dp else 20.dp,
    isQueueLocked: Boolean = false,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    val safeQueueEntries = remember(queueEntries) { distinctQueueEntriesFast(queueEntries) }
    val safeUpcomingEntries = remember(upcomingEntries) { distinctQueueEntriesFast(upcomingEntries) }

    var localQueue by remember { mutableStateOf(safeQueueEntries) }
    var localUpcoming by remember { mutableStateOf(safeUpcomingEntries) }
    var activeDragSection by remember { mutableStateOf<String?>(null) }
    var awaitingQueueSync by remember { mutableStateOf(false) }
    var awaitingUpcomingSync by remember { mutableStateOf(false) }
    var showAudioMixDialog by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }

    val latestOnReorderDraggingChanged by rememberUpdatedState(onReorderDraggingChanged)
    LaunchedEffect(activeDragSection) {
        latestOnReorderDraggingChanged(activeDragSection != null)
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnReorderDraggingChanged(false)
        }
    }

    LaunchedEffect(safeQueueEntries, activeDragSection, awaitingQueueSync) {
        if (activeDragSection != "queue") {
            if (awaitingQueueSync) {
                if (safeQueueEntries == localQueue) {
                    awaitingQueueSync = false
                } else {
                    delay(240L)
                    awaitingQueueSync = false
                    localQueue = safeQueueEntries
                }
            } else {
                localQueue = safeQueueEntries
            }
        }
    }
    LaunchedEffect(safeUpcomingEntries, activeDragSection, awaitingUpcomingSync) {
        if (activeDragSection != "upcoming") {
            if (awaitingUpcomingSync) {
                if (safeUpcomingEntries == localUpcoming) {
                    awaitingUpcomingSync = false
                } else {
                    delay(240L)
                    awaitingUpcomingSync = false
                    localUpcoming = safeUpcomingEntries
                }
            } else {
                localUpcoming = safeUpcomingEntries
            }
        }
    }

    val lazyListState = listState
    val sectionCoroutineScope = rememberCoroutineScope()
    val isQueueScrolling = remember(lazyListState) {
        derivedStateOf { lazyListState.isScrollInProgress }
    }
    val isQueueScrollingProvider = remember(isQueueScrolling) {
        { isQueueScrolling.value }
    }

    // Ensure reshuffling the active queue/upcoming list starts cleanly at the top (index 0)
    // instead of keeping the viewport anchored down mid-list, while never interrupting an active drag/scroll.
    val previousHeadKeysRef = remember { arrayOfNulls<String>(4) } // [queue0, queue1, up0, up1]
    LaunchedEffect(localQueue, localUpcoming, searchQuery, activeDragSection, awaitingQueueSync, awaitingUpcomingSync) {
        val curQ0 = localQueue.getOrNull(0)?.entryId
        val curQ1 = localQueue.getOrNull(1)?.entryId
        val curU0 = localUpcoming.getOrNull(0)?.entryId
        val curU1 = localUpcoming.getOrNull(1)?.entryId
        val prevQ0 = previousHeadKeysRef[0]
        val prevQ1 = previousHeadKeysRef[1]
        val prevU0 = previousHeadKeysRef[2]
        val prevU1 = previousHeadKeysRef[3]
        previousHeadKeysRef[0] = curQ0
        previousHeadKeysRef[1] = curQ1
        previousHeadKeysRef[2] = curU0
        previousHeadKeysRef[3] = curU1

        val isIdle = activeDragSection == null &&
            !awaitingQueueSync &&
            !awaitingUpcomingSync &&
            searchQuery.isBlank() &&
            !lazyListState.isScrollInProgress
        if (isIdle) {
            val upcomingReshuffled = prevU0 != null && curU0 != null &&
                curU0 != prevU0 && curU0 != prevU1
            val queueReshuffled = prevQ0 != null && curQ0 != null &&
                curQ0 != prevQ0 && curQ0 != prevQ1
            if ((upcomingReshuffled || queueReshuffled) &&
                (lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 0)
            ) {
                runCatching { lazyListState.scrollToItem(0) }
            }
        }
    }
    val latestLocalQueue by androidx.compose.runtime.rememberUpdatedState(localQueue)
    val latestLocalUpcoming by androidx.compose.runtime.rememberUpdatedState(localUpcoming)
    val latestOnPlayQueueIndex by androidx.compose.runtime.rememberUpdatedState(onPlayQueueIndex)
    val latestOnRemoveQueueTrack by androidx.compose.runtime.rememberUpdatedState(onRemoveQueueTrack)
    val latestOnCommitQueueOrder by androidx.compose.runtime.rememberUpdatedState(onCommitQueueOrder)
    val latestOnCommitUpcomingOrder by androidx.compose.runtime.rememberUpdatedState(onCommitUpcomingOrder)
    val latestIsQueueLocked by androidx.compose.runtime.rememberUpdatedState(isQueueLocked)
    val onQueueDragStarted = remember(haptic) {
        {
            if (!latestIsQueueLocked) {
                activeDragSection = "queue"
                haptic.safePerform(HapticFeedbackType.LongPress)
            }
        }
    }
    val onQueueDragStopped = remember {
        {
            if (activeDragSection == "queue") {
                val commit = latestOnCommitQueueOrder
                if (commit != null) {
                    awaitingQueueSync = true
                    commit(latestLocalQueue)
                }
                activeDragSection = null
            }
        }
    }
    val onUpcomingDragStarted = remember(haptic) {
        {
            if (!latestIsQueueLocked) {
                activeDragSection = "upcoming"
                haptic.safePerform(HapticFeedbackType.LongPress)
            }
        }
    }
    val onUpcomingDragStopped = remember {
        {
            if (activeDragSection == "upcoming") {
                val commit = latestOnCommitUpcomingOrder
                if (commit != null) {
                    awaitingUpcomingSync = true
                    commit(latestLocalUpcoming)
                }
                activeDragSection = null
            }
        }
    }
    LaunchedEffect(lazyListState) {
        androidx.compose.runtime.snapshotFlow { lazyListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                DevicePerformanceManager.setListScrolling(scrolling)
            }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            DevicePerformanceManager.setListScrolling(false)
        }
    }

    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        if (latestIsQueueLocked) return@rememberReorderableLazyListState
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState

        if (fromKey.startsWith("m_queue_") && toKey.startsWith("m_queue_")) {
            val fromId = fromKey.removePrefix("m_queue_")
            val toId = toKey.removePrefix("m_queue_")
            val fromIdx = localQueue.indexOfFirst { it.entryId == fromId }
            val toIdx = localQueue.indexOfFirst { it.entryId == toId }
            if (fromIdx in localQueue.indices && toIdx in localQueue.indices && fromIdx != toIdx) {
                val mut = localQueue.toMutableList()
                val moved = mut.removeAt(fromIdx)
                val safeTo = toIdx.coerceIn(0, mut.size)
                mut.add(safeTo, moved)
                localQueue = mut
                if (onCommitQueueOrder == null) {
                    onMoveQueueTrack(fromIdx, safeTo)
                }
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
            }
        } else if (fromKey.startsWith("m_upcoming_") && toKey.startsWith("m_upcoming_")) {
            val fromId = fromKey.removePrefix("m_upcoming_")
            val toId = toKey.removePrefix("m_upcoming_")
            val fromIdx = localUpcoming.indexOfFirst { it.entryId == fromId }
            val toIdx = localUpcoming.indexOfFirst { it.entryId == toId }
            if (fromIdx in localUpcoming.indices && toIdx in localUpcoming.indices && fromIdx != toIdx) {
                val mut = localUpcoming.toMutableList()
                val moved = mut.removeAt(fromIdx)
                val safeTo = toIdx.coerceIn(0, mut.size)
                mut.add(safeTo, moved)
                localUpcoming = mut
                if (onCommitUpcomingOrder == null) {
                    onReorderUpcomingTrack(fromIdx, safeTo)
                }
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    if (showAudioMixDialog) {
        ObsidianAudioMixDialog(
            enabled = isAudioMixEnabled,
            durationSec = audioMixDurationSec,
            accentColor = accentColor,
            onUpdate = { newEnabled, newDuration ->
                onToggleAudioMix(newEnabled, newDuration)
            },
            onDismiss = { showAudioMixDialog = false }
        )
    }

    // Whole Scrollable & Drag-Reorderable Queue + Upcoming List (zero wrapper allocations when unfiltered;
    // offloads filtering to Dispatchers.Default for queues > 150 items so typing stays 60fps smooth)
    val isSearchFiltering = searchQuery.isNotBlank()
    val useAsyncQueueFilter = isSearchFiltering && (localQueue.size + localUpcoming.size > 150)
    val syncFilteredPair = remember(localQueue, localUpcoming, searchQuery, isSearchFiltering, useAsyncQueueFilter) {
        if (!isSearchFiltering || useAsyncQueueFilter) {
            Pair(emptyList<IndexedQueueEntry>(), emptyList<IndexedQueueEntry>())
        } else {
            Pair(
                QueueFilterHelper.filterIndexed(localQueue, searchQuery),
                QueueFilterHelper.filterIndexed(localUpcoming, searchQuery)
            )
        }
    }
    val asyncFilteredPair by produceState(
        initialValue = Pair(emptyList<IndexedQueueEntry>(), emptyList<IndexedQueueEntry>()),
        localQueue,
        localUpcoming,
        searchQuery,
        useAsyncQueueFilter
    ) {
        value = if (!useAsyncQueueFilter) {
            Pair(emptyList(), emptyList())
        } else {
            withContext(Dispatchers.Default) {
                Pair(
                    QueueFilterHelper.filterIndexed(localQueue, searchQuery),
                    QueueFilterHelper.filterIndexed(localUpcoming, searchQuery)
                )
            }
        }
    }
    val filteredPair = if (useAsyncQueueFilter) asyncFilteredPair else syncFilteredPair
    val filteredQueueIndexed = filteredPair.first
    val filteredUpcomingIndexed = filteredPair.second
    val visibleQueueCount = if (isSearchFiltering) filteredQueueIndexed.size else localQueue.size
    val visibleUpcomingCount = if (isSearchFiltering) filteredUpcomingIndexed.size else localUpcoming.size
    val totalRemainingCount = localQueue.size + localUpcoming.size
    val isReducedMotion = isObsidianReducedMotion()
    val animateQueueRows = !isReducedMotion && !isSearchFiltering && activeDragSection == "queue" && visibleQueueCount <= 40
    val animateUpcomingRows = !isReducedMotion && !isSearchFiltering && activeDragSection == "upcoming" && visibleUpcomingCount <= 40
    val shouldTrimQueueMemory = (visibleQueueCount + visibleUpcomingCount) > 80
    val canDragReorder = !isSearchFiltering && !isQueueLocked

    LazyColumn(
        state = lazyListState,
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        contentPadding = PaddingValues(bottom = bottomContentPadding)
    ) {
        // 0. Optional scrollable top header slot (e.g. QueueScreen title, action buttons & search bar)
        if (topHeaderSlot != null) {
            item(key = "queue_screen_top_slot", contentType = "queue_screen_top_slot") {
                topHeaderSlot()
            }
        }

        // 1. Obsidian Compact Now-Playing Header (scrolls seamlessly with queue)
        if (showCompactHeader && currentTrack != null) {
            item(key = "queue_compact_now_playing", contentType = "queue_compact_now_playing") {
                InlineQueueCompactNowPlayingHeader(
                    currentTrack = currentTrack,
                    isPlaying = isPlaying,
                    accentColor = accentColor,
                    isQueueScrollingProvider = isQueueScrollingProvider,
                    showHeaderMenu = showHeaderMenu,
                    onShowHeaderMenuChange = { showHeaderMenu = it },
                    onHeaderArtworkClick = onHeaderArtworkClick,
                    onToggleFavorite = onToggleFavorite,
                    onOpenAudioMixDialog = { showAudioMixDialog = true },
                    onOpenTagInspector = onOpenTagInspector,
                    onAddSongsClick = onAddSongsClick,
                    onCloseInlineQueue = onCloseInlineQueue
                )
            }
        }

        // 2. Obsidian 4-Pill Material 3 Hero Switch Row: [AudioMix] [Shuffle] [Repeat] [Infinity ∞]
        item(key = "queue_four_pill_controls", contentType = "queue_four_pill_controls") {
            ObsidianFourPillControlStrip(
                isAudioMixEnabled = isAudioMixEnabled,
                audioMixDurationSec = audioMixDurationSec,
                isShuffle = isShuffle,
                autoplayMode = autoplayMode,
                accentColor = accentColor,
                onToggleAudioMix = onToggleAudioMix,
                onOpenAudioMixDialog = { showAudioMixDialog = true },
                onToggleShuffle = onToggleShuffle,
                onLongClickShuffle = onLongClickShuffle,
                onCycleRepeat = onCycleRepeat,
                onToggleInfinityAutoplay = onToggleInfinityAutoplay
            )
        }

        // 3. "Continue Playing" Section Header + Song Count + Shuffle/Autoplay Status + Actions
        item(key = "queue_continue_header", contentType = "queue_continue_header") {
            InlineQueueContinueHeader(
                isShuffle = isShuffle,
                autoplayMode = autoplayMode,
                shuffleModeLabel = shuffleModeLabel,
                totalRemainingCount = totalRemainingCount,
                estimatedFinishTime = estimatedFinishTime,
                estimatedFinishTimeState = estimatedFinishTimeState,
                accentColor = accentColor,
                onReshuffleClick = if (onReshuffle != null) {
                    {
                        onReshuffle()
                        sectionCoroutineScope.launch {
                            runCatching { lazyListState.scrollToItem(0) }
                        }
                    }
                } else {
                    null
                },
                onAddSongsClick = onAddSongsClick,
                onClearAll = onClearAll
            )
        }

        if (!queueUndoLabel.isNullOrBlank() && onUndoQueueAction != null) {
            item(key = "queue_undo_banner", contentType = "queue_undo_banner") {
                InlineQueueUndoBanner(
                    queueUndoLabel = queueUndoLabel,
                    accentColor = accentColor,
                    onUndoQueueAction = onUndoQueueAction,
                    onDismissQueueUndo = onDismissQueueUndo
                )
            }
        }

        if (localQueue.isEmpty() && localUpcoming.isEmpty()) {
            item(key = "queue_empty_state", contentType = "queue_empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "No upcoming songs in queue",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Play a playlist, album, or enable ∞ Autoplay to continue playing automatically.",
                            color = Color.White.copy(alpha = 0.48f),
                            fontSize = 12.5.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else if (isSearchFiltering && filteredQueueIndexed.isEmpty() && filteredUpcomingIndexed.isEmpty()) {
            item(key = "queue_search_empty_state", contentType = "queue_search_empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "No songs match \"${searchQuery.trim()}\"",
                            color = Color.White.copy(alpha = 0.80f),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Try searching another song title, artist, or album in your active queue.",
                            color = Color.White.copy(alpha = 0.50f),
                            fontSize = 12.5.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            // Explicit Queue Items
            if (isSearchFiltering) {
                itemsIndexed(
                    items = filteredQueueIndexed,
                    key = { _, indexed -> "m_queue_${indexed.entry.entryId}" },
                    contentType = { _, _ -> "obsidian_queue_row" }
                ) { _, indexed ->
                        val originalIndex = indexed.originalIndex
                        val entry = indexed.entry
                        val track = entry.track
                        val isCurrent = currentTrack?.id == track.id
                        val rowClick = remember(originalIndex, onPlayQueueIndex) {
                            {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                onPlayQueueIndex(originalIndex)
                            }
                        }
                        val rowRemove = remember(originalIndex, onRemoveQueueTrack) {
                            {
                                haptic.safePerform(HapticFeedbackType.LongPress)
                                onRemoveQueueTrack(originalIndex)
                            }
                        }
                        ObsidianQueueSongRow(
                            track = track,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            isDragging = false,
                            accentColor = accentColor,
                            onClick = rowClick,
                            onRemove = rowRemove,
                            dragHandleModifier = Modifier,
                            showDragHandle = false,
                            isScrollingProvider = isQueueScrollingProvider,
                            trimOffscreenMemory = shouldTrimQueueMemory,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (animateQueueRows) {
                                        Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = null,
                                            placementSpec = MotionSpec.SpringSmoothIntOffset
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                        )
                    }
                } else {
                    itemsIndexed(
                        items = localQueue,
                        key = { _, entry -> "m_queue_${entry.entryId}" },
                        contentType = { _, _ -> "obsidian_queue_row" }
                    ) { _, entry ->
                        val track = entry.track
                        val entryId = entry.entryId
                        val itemKey = "m_queue_$entryId"
                        val isCurrent = currentTrack?.id == track.id
                        // Keyed by entryId rather than shifting list index so reordering/removing one row
                        // never recomposes all subsequent visible rows.
                        val rowClick = remember(entryId, haptic) {
                            {
                                val idx = latestLocalQueue.indexOfFirst { it.entryId == entryId }
                                if (idx >= 0) {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    latestOnPlayQueueIndex(idx)
                                }
                            }
                        }
                        val rowRemove = remember(entryId, haptic) {
                            {
                                val idx = latestLocalQueue.indexOfFirst { it.entryId == entryId }
                                if (idx >= 0) {
                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                    latestOnRemoveQueueTrack(idx)
                                }
                            }
                        }

                        ReorderableItem(
                            state = reorderState,
                            key = itemKey
                        ) { isDragging ->
                            val dragScaleState = if (isDragging) {
                                animateFloatAsState(
                                    targetValue = 1.028f,
                                    animationSpec = MotionSpec.SpringMicro,
                                    label = "queue_drag_scale"
                                )
                            } else {
                                null
                            }
                            ObsidianQueueSongRow(
                                track = track,
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && isPlaying,
                                isDragging = isDragging,
                                accentColor = accentColor,
                                onClick = rowClick,
                                onRemove = if (isQueueLocked) null else rowRemove,
                                dragHandleModifier = if (canDragReorder) {
                                    Modifier.draggableHandle(
                                        onDragStarted = { onQueueDragStarted() },
                                        onDragStopped = onQueueDragStopped
                                    )
                                } else {
                                    Modifier
                                },
                                showDragHandle = canDragReorder,
                                isScrollingProvider = isQueueScrollingProvider,
                                trimOffscreenMemory = shouldTrimQueueMemory,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (animateQueueRows) {
                                            Modifier.animateItem(
                                                fadeInSpec = null,
                                                fadeOutSpec = null,
                                                placementSpec = MotionSpec.SpringSmoothIntOffset
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .then(
                                        if (dragScaleState != null) {
                                            Modifier.graphicsLayer {
                                                val s = dragScaleState.value
                                                scaleX = s
                                                scaleY = s
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        }
                    }
                }

                // Full Upcoming Context / Shuffled Library Items (virtualized by LazyColumn — zero artificial truncation)
                if (isSearchFiltering) {
                    itemsIndexed(
                        items = filteredUpcomingIndexed,
                        key = { _, indexed -> "m_upcoming_${indexed.entry.entryId}" },
                        contentType = { _, _ -> "obsidian_upcoming_row" }
                    ) { _, indexed ->
                        val track = indexed.entry.track
                        val isCurrent = currentTrack?.id == track.id
                        val rowClick = remember(track, onPlayUpcomingTrack) {
                            {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                onPlayUpcomingTrack(track)
                            }
                        }
                        ObsidianQueueSongRow(
                            track = track,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            isDragging = false,
                            accentColor = accentColor,
                            onClick = rowClick,
                            onRemove = null,
                            dragHandleModifier = Modifier,
                            showDragHandle = false,
                            isScrollingProvider = isQueueScrollingProvider,
                            trimOffscreenMemory = shouldTrimQueueMemory,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (animateQueueRows) {
                                        Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = null,
                                            placementSpec = MotionSpec.SpringSmoothIntOffset
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                        )
                    }
                } else {
                    itemsIndexed(
                        items = localUpcoming,
                        key = { _, entry -> "m_upcoming_${entry.entryId}" },
                        contentType = { _, _ -> "obsidian_upcoming_row" }
                    ) { _, entry ->
                        val track = entry.track
                        val itemKey = "m_upcoming_${entry.entryId}"
                        val isCurrent = currentTrack?.id == track.id
                        val rowClick = remember(track, onPlayUpcomingTrack) {
                            {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                onPlayUpcomingTrack(track)
                            }
                        }

                        ReorderableItem(
                            state = reorderState,
                            key = itemKey
                        ) { isDragging ->
                            val dragScaleState = if (isDragging) {
                                animateFloatAsState(
                                    targetValue = 1.028f,
                                    animationSpec = MotionSpec.SpringMicro,
                                    label = "upcomingRowDragScale"
                                )
                            } else {
                                null
                            }
                            ObsidianQueueSongRow(
                                track = track,
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && isPlaying,
                                isDragging = isDragging,
                                accentColor = accentColor,
                                onClick = rowClick,
                                onRemove = null,
                                dragHandleModifier = if (canDragReorder) {
                                    Modifier.draggableHandle(
                                        onDragStarted = { onUpcomingDragStarted() },
                                        onDragStopped = onUpcomingDragStopped
                                    )
                                } else {
                                    Modifier
                                },
                                showDragHandle = canDragReorder,
                                isScrollingProvider = isQueueScrollingProvider,
                                trimOffscreenMemory = shouldTrimQueueMemory,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (animateUpcomingRows) {
                                            Modifier.animateItem(
                                                fadeInSpec = null,
                                                fadeOutSpec = null,
                                                placementSpec = MotionSpec.SpringSmoothIntOffset
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .then(
                                        if (dragScaleState != null) {
                                            Modifier.graphicsLayer {
                                                val s = dragScaleState.value
                                                scaleX = s
                                                scaleY = s
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        }
                    }
                }

            if (showCompactHeader) {
                item(key = "queue_made_by_anuj_footer", contentType = "made_by_anuj_footer") {
                    MadeByAnujFooter(
                        title = "AUVELIS QUEUE",
                        accentColor = accentColor,
                        modifier = Modifier.padding(top = 12.dp, bottom = 12.dp)
                    )
                }
            }
        }
    }
}

