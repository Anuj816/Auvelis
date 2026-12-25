package com.anuj.obsidian.ui.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.TrackShareHelper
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

private fun sameQueueOrder(a: List<QueueEntry>, b: List<QueueEntry>): Boolean {
    if (a.size != b.size) return false
    for (i in a.indices) {
        val ea = a[i]
        val eb = b[i]
        if (ea.entryId == eb.entryId) continue
        val ta = ea.track
        val tb = eb.track
        if (ta.id > 0L && tb.id > 0L) {
            if (ta.id != tb.id) return false
        } else if (ta.localFilePath.isNotBlank() && tb.localFilePath.isNotBlank()) {
            if (ta.localFilePath != tb.localFilePath) return false
        } else if (ta.title != tb.title || ta.artist != tb.artist) {
            return false
        }
    }
    return true
}

private val EmptyFilteredQueuePair: Pair<List<IndexedQueueEntry>, List<IndexedQueueEntry>> =
    Pair(emptyList(), emptyList())

private fun findEntryPairIndices(
    list: List<QueueEntry>,
    firstId: String,
    secondId: String
): Long {
    var firstIdx = -1
    var secondIdx = -1
    for (i in list.indices) {
        val id = list[i].entryId
        if (firstIdx < 0 && id == firstId) {
            firstIdx = i
            if (secondIdx >= 0) break
        }
        if (secondIdx < 0 && id == secondId) {
            secondIdx = i
            if (firstIdx >= 0) break
        }
    }
    return (firstIdx.toLong() shl 32) or (secondIdx.toLong() and 0xFFFFFFFFL)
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
    onRemoveQueueEntries: ((Set<String>) -> Unit)? = null,
    onPromoteUpcomingToPlayNext: ((DownloadedTrack) -> Unit)? = null,
    onShareTracks: ((List<DownloadedTrack>) -> Unit)? = null,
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
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    val safeQueueEntries = remember(queueEntries) { distinctQueueEntriesFast(queueEntries) }
    val safeUpcomingEntries = remember(upcomingEntries) { distinctQueueEntriesFast(upcomingEntries) }

    val localQueueState = remember { mutableStateOf(safeQueueEntries) }
    val localUpcomingState = remember { mutableStateOf(safeUpcomingEntries) }
    var localQueue by localQueueState
    var localUpcoming by localUpcomingState
    val queueDragMutated = remember { mutableStateOf(false) }
    val upcomingDragMutated = remember { mutableStateOf(false) }
    var activeDragSection by remember { mutableStateOf<String?>(null) }
    var awaitingQueueSync by remember { mutableStateOf(false) }
    var awaitingUpcomingSync by remember { mutableStateOf(false) }
    var showAudioMixDialog by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }
    val isSelectionModeState = remember { mutableStateOf(false) }
    val selectedIdsState = remember { mutableStateOf<Set<String>>(emptySet()) }
    var isSelectionMode by isSelectionModeState
    var selectedEntryIds by selectedIdsState
    val playbackArtRevisionState = ArtworkAvailabilityCache.playbackArtworkRevision.collectAsStateWithLifecycle()
    val allowRgb565 = DevicePerformanceManager.currentBudget.allowRgb565

    BackHandler(enabled = isSelectionMode) {
        selectedEntryIds = emptySet()
        isSelectionMode = false
    }

    LaunchedEffect(localQueue, localUpcoming) {
        if (!isSelectionMode && selectedEntryIds.isEmpty()) return@LaunchedEffect
        if (localQueue.isEmpty() && localUpcoming.isEmpty()) {
            isSelectionMode = false
            selectedEntryIds = emptySet()
        } else if (selectedEntryIds.isNotEmpty()) {
            val validIds = HashSet<String>(localQueue.size + localUpcoming.size)
            for (i in localQueue.indices) validIds.add(localQueue[i].entryId)
            for (i in localUpcoming.indices) validIds.add(localUpcoming[i].entryId)
            val pruned = selectedEntryIds.filterTo(HashSet()) { it in validIds }
            if (pruned.size != selectedEntryIds.size) {
                selectedEntryIds = pruned
            }
        }
    }

    val toggleEntrySelection = remember {
        { entryId: String ->
            isSelectionMode = true
            selectedEntryIds = if (entryId in selectedEntryIds) {
                selectedEntryIds - entryId
            } else {
                selectedEntryIds + entryId
            }
        }
    }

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
                if (sameQueueOrder(safeQueueEntries, localQueueState.value)) {
                    awaitingQueueSync = false
                    if (safeQueueEntries != localQueueState.value) {
                        localQueueState.value = safeQueueEntries
                    }
                } else {
                    delay(750L)
                    awaitingQueueSync = false
                    localQueueState.value = safeQueueEntries
                }
            } else {
                localQueueState.value = safeQueueEntries
            }
        }
    }
    LaunchedEffect(safeUpcomingEntries, activeDragSection, awaitingUpcomingSync) {
        if (activeDragSection != "upcoming") {
            if (awaitingUpcomingSync) {
                if (sameQueueOrder(safeUpcomingEntries, localUpcomingState.value)) {
                    awaitingUpcomingSync = false
                    if (safeUpcomingEntries != localUpcomingState.value) {
                        localUpcomingState.value = safeUpcomingEntries
                    }
                } else {
                    delay(750L)
                    awaitingUpcomingSync = false
                    localUpcomingState.value = safeUpcomingEntries
                }
            } else {
                localUpcomingState.value = safeUpcomingEntries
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
    // Keyed only on head IDs and idle status so mid-list drag swaps never cancel/relaunch the coroutine.
    val queueHead0Id = localQueue.getOrNull(0)?.entryId
    val queueHead1Id = localQueue.getOrNull(1)?.entryId
    val upcomingHead0Id = localUpcoming.getOrNull(0)?.entryId
    val upcomingHead1Id = localUpcoming.getOrNull(1)?.entryId
    val isReshuffleScrollIdle = activeDragSection == null &&
        !awaitingQueueSync &&
        !awaitingUpcomingSync &&
        searchQuery.isBlank()
    val previousHeadKeysRef = remember { arrayOfNulls<String>(4) } // [queue0, queue1, up0, up1]
    LaunchedEffect(queueHead0Id, queueHead1Id, upcomingHead0Id, upcomingHead1Id, isReshuffleScrollIdle) {
        val prevQ0 = previousHeadKeysRef[0]
        val prevQ1 = previousHeadKeysRef[1]
        val prevU0 = previousHeadKeysRef[2]
        val prevU1 = previousHeadKeysRef[3]
        previousHeadKeysRef[0] = queueHead0Id
        previousHeadKeysRef[1] = queueHead1Id
        previousHeadKeysRef[2] = upcomingHead0Id
        previousHeadKeysRef[3] = upcomingHead1Id

        if (isReshuffleScrollIdle && !lazyListState.isScrollInProgress) {
            val upcomingReshuffled = prevU0 != null && upcomingHead0Id != null &&
                upcomingHead0Id != prevU0 && upcomingHead0Id != prevU1
            val queueReshuffled = prevQ0 != null && queueHead0Id != null &&
                queueHead0Id != prevQ0 && queueHead0Id != prevQ1
            if ((upcomingReshuffled || queueReshuffled) &&
                (lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 0)
            ) {
                runCatching { lazyListState.scrollToItem(0) }
            }
        }
    }
    val latestOnPlayQueueIndex by androidx.compose.runtime.rememberUpdatedState(onPlayQueueIndex)
    val latestOnRemoveQueueTrack by androidx.compose.runtime.rememberUpdatedState(onRemoveQueueTrack)
    val latestOnRemoveQueueEntries by androidx.compose.runtime.rememberUpdatedState(onRemoveQueueEntries)
    val latestOnMoveQueueTrack by androidx.compose.runtime.rememberUpdatedState(onMoveQueueTrack)
    val latestOnReorderUpcomingTrack by androidx.compose.runtime.rememberUpdatedState(onReorderUpcomingTrack)
    val latestOnCommitQueueOrder by androidx.compose.runtime.rememberUpdatedState(onCommitQueueOrder)
    val latestOnCommitUpcomingOrder by androidx.compose.runtime.rememberUpdatedState(onCommitUpcomingOrder)
    val latestOnPromoteUpcomingToPlayNext by androidx.compose.runtime.rememberUpdatedState(onPromoteUpcomingToPlayNext)
    val latestOnToggleFavorite by androidx.compose.runtime.rememberUpdatedState(onToggleFavorite)
    val latestOnOpenTagInspector by androidx.compose.runtime.rememberUpdatedState(onOpenTagInspector)
    val latestOnShareTracks by androidx.compose.runtime.rememberUpdatedState(onShareTracks)
    val latestIsQueueLocked by androidx.compose.runtime.rememberUpdatedState(isQueueLocked)

    val reorderQueueEntryToIndex = remember {
        { entryId: String, targetIndexProvider: (currentIndex: Int, size: Int) -> Int ->
            if (!latestIsQueueLocked) {
                val cur = localQueueState.value
                val fromIdx = cur.indexOfFirst { it.entryId == entryId }
                if (fromIdx in cur.indices) {
                    // Clamp inside the entry's own section so menu moves never cross into
                    // Play Next (or out of it) and get silently rejected by the engine.
                    val movingIsPlayNext = cur[fromIdx].isPlayNext
                    val sectionStart = if (movingIsPlayNext) 0
                        else cur.indexOfFirst { !it.isPlayNext }.coerceAtLeast(0)
                    val sectionEnd = if (movingIsPlayNext) cur.indexOfLast { it.isPlayNext }
                        else cur.lastIndex
                    val toIdx = targetIndexProvider(fromIdx, cur.size).coerceIn(sectionStart, sectionEnd)
                    if (fromIdx != toIdx) {
                        val mut = cur.toMutableList()
                        val moved = mut.removeAt(fromIdx)
                        mut.add(toIdx, moved)
                        localQueueState.value = mut
                        val commit = latestOnCommitQueueOrder
                        if (commit != null) {
                            awaitingQueueSync = true
                            commit(mut)
                        } else {
                            latestOnMoveQueueTrack(fromIdx, toIdx)
                        }
                    }
                }
            }
        }
    }

    val reorderUpcomingEntryToIndex = remember {
        { entryId: String, targetIndexProvider: (currentIndex: Int, size: Int) -> Int ->
            if (!latestIsQueueLocked) {
                val cur = localUpcomingState.value
                val fromIdx = cur.indexOfFirst { it.entryId == entryId }
                if (fromIdx in cur.indices) {
                    val toIdx = targetIndexProvider(fromIdx, cur.size).coerceIn(0, cur.lastIndex)
                    if (fromIdx != toIdx) {
                        val mut = cur.toMutableList()
                        val moved = mut.removeAt(fromIdx)
                        mut.add(toIdx, moved)
                        localUpcomingState.value = mut
                        val commit = latestOnCommitUpcomingOrder
                        if (commit != null) {
                            awaitingUpcomingSync = true
                            commit(mut)
                        } else {
                            latestOnReorderUpcomingTrack(fromIdx, toIdx)
                        }
                    }
                }
            }
        }
    }

    val removeUpcomingEntryById = remember {
        { entryId: String ->
            if (!latestIsQueueLocked) {
                val batchRemove = latestOnRemoveQueueEntries
                if (batchRemove != null) {
                    batchRemove(setOf(entryId))
                } else {
                    val filtered = localUpcomingState.value.filterNot { it.entryId == entryId }
                    localUpcomingState.value = filtered
                    latestOnCommitUpcomingOrder?.let { commit ->
                        awaitingUpcomingSync = true
                        commit(filtered)
                    }
                }
            }
        }
    }

    val promoteUpcomingEntryToPlayNext = remember {
        { entry: QueueEntry ->
            if (!latestIsQueueLocked) {
                val directPromote = latestOnPromoteUpcomingToPlayNext
                if (directPromote != null) {
                    directPromote(entry.track)
                } else {
                    val updatedUpcoming = localUpcomingState.value.filterNot { it.entryId == entry.entryId }
                    val promotedEntry = entry.copy(isPlayNext = true, isManuallyQueued = false)
                    val updatedQueue = listOf(promotedEntry) + localQueueState.value.filterNot { it.entryId == entry.entryId }
                    localUpcomingState.value = updatedUpcoming
                    localQueueState.value = updatedQueue
                    latestOnCommitQueueOrder?.let { commitQ ->
                        awaitingQueueSync = true
                        commitQ(updatedQueue)
                    }
                    latestOnCommitUpcomingOrder?.let { commitU ->
                        awaitingUpcomingSync = true
                        commitU(updatedUpcoming)
                    }
                }
            }
        }
    }

    val shareSingleQueueTrack = remember(context) {
        { track: DownloadedTrack ->
            val shareCb = latestOnShareTracks
            if (shareCb != null) {
                shareCb(listOf(track))
            } else {
                TrackShareHelper.shareTrack(context, track)
            }
        }
    }
    val onQueueDragStarted: (Offset) -> Unit = remember(haptic) {
        { _ ->
            if (!latestIsQueueLocked) {
                queueDragMutated.value = false
                activeDragSection = "queue"
                haptic.safePerform(HapticFeedbackType.LongPress)
            }
        }
    }
    val onQueueDragStopped: () -> Unit = remember {
        {
            if (activeDragSection == "queue") {
                if (queueDragMutated.value) {
                    val commit = latestOnCommitQueueOrder
                    if (commit != null) {
                        awaitingQueueSync = true
                        commit(localQueueState.value)
                    }
                }
                queueDragMutated.value = false
                activeDragSection = null
            }
        }
    }
    val onUpcomingDragStarted: (Offset) -> Unit = remember(haptic) {
        { _ ->
            if (!latestIsQueueLocked) {
                upcomingDragMutated.value = false
                activeDragSection = "upcoming"
                haptic.safePerform(HapticFeedbackType.LongPress)
            }
        }
    }
    val onUpcomingDragStopped: () -> Unit = remember {
        {
            if (activeDragSection == "upcoming") {
                if (upcomingDragMutated.value) {
                    val commit = latestOnCommitUpcomingOrder
                    if (commit != null) {
                        awaitingUpcomingSync = true
                        commit(localUpcomingState.value)
                    }
                }
                upcomingDragMutated.value = false
                activeDragSection = null
            }
        }
    }
    LaunchedEffect(lazyListState) {
        androidx.compose.runtime.snapshotFlow { lazyListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                DevicePerformanceManager.setListScrolling(lazyListState, scrolling)
            }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            activeDragSection = null
            DevicePerformanceManager.setListScrolling(lazyListState, false)
        }
    }

    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        if (latestIsQueueLocked) return@rememberReorderableLazyListState
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState

        if (fromKey.startsWith("m_queue_") && toKey.startsWith("m_queue_")) {
            val fromId = fromKey.removePrefix("m_queue_")
            val toId = toKey.removePrefix("m_queue_")
            val currentList = localQueueState.value
            val packed = findEntryPairIndices(currentList, fromId, toId)
            val fromIdx = (packed shr 32).toInt()
            val toIdx = packed.toInt()
            if (fromIdx in currentList.indices && toIdx in currentList.indices && fromIdx != toIdx) {
                // Clamp cross-section drops to the dragged entry's section edge: the item
                // still moves within its section instead of the drop being silently ignored.
                val movingIsPlayNext = currentList[fromIdx].isPlayNext
                val clampedTo = when {
                    movingIsPlayNext && !currentList[toIdx].isPlayNext ->
                        currentList.indexOfLast { it.isPlayNext }.coerceAtLeast(fromIdx)
                    !movingIsPlayNext && currentList[toIdx].isPlayNext ->
                        currentList.indexOfFirst { !it.isPlayNext }.coerceAtLeast(0)
                    else -> toIdx
                }
                if (clampedTo != fromIdx) {
                    val mut = ArrayList<QueueEntry>(currentList)
                    val moved = mut.removeAt(fromIdx)
                    val safeTo = clampedTo.coerceIn(0, mut.size)
                    mut.add(safeTo, moved)
                    localQueueState.value = mut
                    queueDragMutated.value = true
                    if (latestOnCommitQueueOrder == null) {
                        latestOnMoveQueueTrack(fromIdx, safeTo)
                    }
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                }
            }
        } else if (fromKey.startsWith("m_upcoming_") && toKey.startsWith("m_upcoming_")) {
            val fromId = fromKey.removePrefix("m_upcoming_")
            val toId = toKey.removePrefix("m_upcoming_")
            val currentList = localUpcomingState.value
            val packed = findEntryPairIndices(currentList, fromId, toId)
            val fromIdx = (packed shr 32).toInt()
            val toIdx = packed.toInt()
            if (fromIdx in currentList.indices && toIdx in currentList.indices && fromIdx != toIdx) {
                val mut = ArrayList<QueueEntry>(currentList)
                val moved = mut.removeAt(fromIdx)
                val safeTo = toIdx.coerceIn(0, mut.size)
                mut.add(safeTo, moved)
                localUpcomingState.value = mut
                upcomingDragMutated.value = true
                if (latestOnCommitUpcomingOrder == null) {
                    latestOnReorderUpcomingTrack(fromIdx, safeTo)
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
            EmptyFilteredQueuePair
        } else {
            Pair(
                QueueFilterHelper.filterIndexed(localQueue, searchQuery),
                QueueFilterHelper.filterIndexed(localUpcoming, searchQuery)
            )
        }
    }
    // Keep the previous result on screen while a new filter computes; resetting to empty on
    // every keystroke flashed "No songs match" for large queues.
    var previousAsyncPair by remember { mutableStateOf(EmptyFilteredQueuePair) }
    var isAsyncFilterPending by remember { mutableStateOf(false) }
    val asyncFilteredPair by produceState(
        initialValue = previousAsyncPair,
        localQueue,
        localUpcoming,
        searchQuery,
        useAsyncQueueFilter
    ) {
        if (!useAsyncQueueFilter) {
            isAsyncFilterPending = false
            value = EmptyFilteredQueuePair
        } else {
            isAsyncFilterPending = true
            try {
                val computed = withContext(Dispatchers.Default) {
                    Pair(
                        QueueFilterHelper.filterIndexed(localQueue, searchQuery),
                        QueueFilterHelper.filterIndexed(localUpcoming, searchQuery)
                    )
                }
                previousAsyncPair = computed
                value = computed
            } finally {
                isAsyncFilterPending = false
            }
        }
    }
    val filteredPair = if (useAsyncQueueFilter) asyncFilteredPair else syncFilteredPair
    val filteredQueueIndexed = filteredPair.first
    val filteredUpcomingIndexed = filteredPair.second
    val filteredPlayNextIndexed = remember(filteredQueueIndexed) {
        filteredQueueIndexed.filter { it.entry.isPlayNext }
    }
    val filteredQueueRegularIndexed = remember(filteredQueueIndexed) {
        filteredQueueIndexed.filterNot { it.entry.isPlayNext }
    }
    val localPlayNext = remember(localQueue) {
        localQueue.filter { it.isPlayNext }
    }
    val localQueueRegular = remember(localQueue) {
        localQueue.filterNot { it.isPlayNext }
    }
    val visiblePlayNextCount = if (isSearchFiltering) filteredPlayNextIndexed.size else localPlayNext.size
    val visibleRegularCount = if (isSearchFiltering) filteredQueueRegularIndexed.size else localQueueRegular.size
    val playNextFirstId = localPlayNext.firstOrNull()?.entryId
    val playNextLastId = localPlayNext.lastOrNull()?.entryId
    val regularFirstId = localQueueRegular.firstOrNull()?.entryId
    val regularLastId = localQueueRegular.lastOrNull()?.entryId
    val visibleQueueCount = if (isSearchFiltering) filteredQueueIndexed.size else localQueue.size
    val visibleUpcomingCount = if (isSearchFiltering) filteredUpcomingIndexed.size else localUpcoming.size
    val totalRemainingCount = localQueue.size + localUpcoming.size
    val isReducedMotion = isObsidianReducedMotion()
    val animateReorderRows = !isReducedMotion && !isSearchFiltering
    val shouldTrimQueueMemory = (visibleQueueCount + visibleUpcomingCount) > 80
    val canDragReorder = !isSearchFiltering && !isQueueLocked && !isSelectionMode
    val effectiveBottomPadding = if (isSelectionMode) bottomContentPadding + 84.dp else bottomContentPadding
    val upcomingFirstId = localUpcoming.firstOrNull()?.entryId
    val upcomingLastId = localUpcoming.lastOrNull()?.entryId

    val filteredQueueRowContent: @Composable (Int, IndexedQueueEntry) -> Unit = { itemIndex, indexed ->
        val originalIndex = indexed.originalIndex
        val entry = indexed.entry
        val entryId = entry.entryId
        val track = entry.track
        val isCurrent = currentTrack?.id == track.id
        val isSelected = if (!isSelectionMode) {
            false
        } else {
            remember(entryId) {
                derivedStateOf { entryId in selectedIdsState.value }
            }.value
        }
        val rowClick = remember(originalIndex, entryId, onPlayQueueIndex) {
            {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (isSelectionModeState.value) {
                    toggleEntrySelection(entryId)
                } else {
                    onPlayQueueIndex(originalIndex)
                }
            }
        }
        val rowLongClick = remember(entryId, haptic) {
            {
                haptic.safePerform(HapticFeedbackType.LongPress)
                toggleEntrySelection(entryId)
            }
        }
        val rowRemove = remember(originalIndex, onRemoveQueueTrack) {
            {
                haptic.safePerform(HapticFeedbackType.LongPress)
                onRemoveQueueTrack(originalIndex)
            }
        }
        val rowMoveToTop = remember(entryId, entry.isPlayNext) {
            {
                reorderQueueEntryToIndex(entryId) { _, _ ->
                    if (entry.isPlayNext) {
                        0
                    } else {
                        localQueueState.value.indexOfFirst { !it.isPlayNext }.coerceAtLeast(0)
                    }
                }
            }
        }
        val rowToggleFav = remember(entryId, track) {
            { latestOnToggleFavorite(track) }
        }
        val rowEditTags = remember(entryId, track) {
            { latestOnOpenTagInspector(track) }
        }
        val rowShare = remember(entryId, track) {
            { shareSingleQueueTrack(track) }
        }
        ObsidianQueueSongRow(
            track = track,
            isCurrent = isCurrent,
            isPlaying = isCurrent && isPlaying,
            isDragging = false,
            accentColor = accentColor,
            isPlayNext = entry.isPlayNext,
            isManuallyQueued = entry.isManuallyQueued,
            onClick = rowClick,
            onRemove = if (isQueueLocked) null else rowRemove,
            onLongClick = rowLongClick,
            onMoveToTop = if (!isQueueLocked && itemIndex > 0) rowMoveToTop else null,
            onToggleFavorite = rowToggleFav,
            onEditTags = rowEditTags,
            onShare = rowShare,
            inSelectionMode = isSelectionMode,
            isSelected = isSelected,
            dragHandleModifier = Modifier,
            showDragHandle = false,
            isScrollingProvider = isQueueScrollingProvider,
            trimOffscreenMemory = shouldTrimQueueMemory,
            playbackArtRevisionFlow = ArtworkAvailabilityCache.playbackArtworkRevision,
            allowRgb565 = allowRgb565,
            modifier = Modifier.fillMaxWidth()
        )
    }

    val reorderableQueueRowContent: @Composable LazyItemScope.(QueueEntry) -> Unit = { entry ->
        val track = entry.track
        val entryId = entry.entryId
        val isPlayNext = entry.isPlayNext
        val itemKey = "m_queue_$entryId"
        val isCurrent = currentTrack?.id == track.id
        val isSelected = if (!isSelectionMode) {
            false
        } else {
            remember(entryId) {
                derivedStateOf { entryId in selectedIdsState.value }
            }.value
        }
        // Keyed by entryId rather than shifting list index so reordering/removing one row
        // never recomposes all subsequent visible rows.
        val rowClick = remember(entryId, haptic) {
            {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (isSelectionModeState.value) {
                    toggleEntrySelection(entryId)
                } else {
                    val idx = localQueueState.value.indexOfFirst { it.entryId == entryId }
                    if (idx >= 0) {
                        latestOnPlayQueueIndex(idx)
                    }
                }
            }
        }
        val rowLongClick = remember(entryId, haptic) {
            {
                haptic.safePerform(HapticFeedbackType.LongPress)
                toggleEntrySelection(entryId)
            }
        }
        val rowRemove = remember(entryId, haptic) {
            {
                val idx = localQueueState.value.indexOfFirst { it.entryId == entryId }
                if (idx >= 0) {
                    haptic.safePerform(HapticFeedbackType.LongPress)
                    latestOnRemoveQueueTrack(idx)
                }
            }
        }
        val rowMoveToTop = remember(entryId, isPlayNext) {
            {
                reorderQueueEntryToIndex(entryId) { _, _ ->
                    if (isPlayNext) {
                        0
                    } else {
                        localQueueState.value.indexOfFirst { !it.isPlayNext }.coerceAtLeast(0)
                    }
                }
            }
        }
        val rowMoveUp = remember(entryId) {
            { reorderQueueEntryToIndex(entryId) { idx, _ -> idx - 1 } }
        }
        val rowMoveDown = remember(entryId) {
            { reorderQueueEntryToIndex(entryId) { idx, _ -> idx + 1 } }
        }
        val rowToggleFav = remember(entryId, track) {
            { latestOnToggleFavorite(track) }
        }
        val rowEditTags = remember(entryId, track) {
            { latestOnOpenTagInspector(track) }
        }
        val rowShare = remember(entryId, track) {
            { shareSingleQueueTrack(track) }
        }

        ReorderableItem(
            state = reorderState,
            key = itemKey,
            enabled = canDragReorder && (activeDragSection == null || activeDragSection == "queue"),
            animateItemModifier = if (animateReorderRows) {
                Modifier.animateItem(
                    fadeInSpec = null,
                    fadeOutSpec = null,
                    placementSpec = MotionSpec.SpringSmoothIntOffset
                )
            } else {
                Modifier
            }
        ) { isDragging ->
            // Non-delegated State<Float> read strictly in graphicsLayer: zero row recompositions during drag pickup/drop
            val dragScaleState = animateFloatAsState(
                targetValue = if (isDragging) 1.028f else 1f,
                animationSpec = MotionSpec.SpringMicro,
                label = "queue_drag_scale"
            )
            val isFirstInSection = if (isPlayNext) entryId == playNextFirstId else entryId == regularFirstId
            val isLastInSection = if (isPlayNext) entryId == playNextLastId else entryId == regularLastId
            val canMoveQueueUp = !isQueueLocked && !isFirstInSection
            val canMoveQueueDown = !isQueueLocked && !isLastInSection
            ObsidianQueueSongRow(
                track = track,
                isCurrent = isCurrent,
                isPlaying = isCurrent && isPlaying,
                isDragging = isDragging,
                accentColor = accentColor,
                isPlayNext = isPlayNext,
                isManuallyQueued = entry.isManuallyQueued,
                onClick = rowClick,
                onRemove = if (isQueueLocked) null else rowRemove,
                onLongClick = rowLongClick,
                onMoveToTop = if (canMoveQueueUp) rowMoveToTop else null,
                onMoveUp = if (canMoveQueueUp) rowMoveUp else null,
                onMoveDown = if (canMoveQueueDown) rowMoveDown else null,
                onToggleFavorite = rowToggleFav,
                onEditTags = rowEditTags,
                onShare = rowShare,
                inSelectionMode = isSelectionMode,
                isSelected = isSelected,
                dragHandleModifier = Modifier.draggableHandle(
                    enabled = canDragReorder,
                    onDragStarted = onQueueDragStarted,
                    onDragStopped = onQueueDragStopped
                ),
                showDragHandle = canDragReorder,
                isScrollingProvider = isQueueScrollingProvider,
                trimOffscreenMemory = shouldTrimQueueMemory,
                playbackArtRevisionFlow = ArtworkAvailabilityCache.playbackArtworkRevision,
                allowRgb565 = allowRgb565,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = dragScaleState.value
                        scaleX = s
                        scaleY = s
                    }
            )
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(bottom = effectiveBottomPadding)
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
                val stableOnShowHeaderMenuChange = remember { { show: Boolean -> showHeaderMenu = show } }
                val stableOnOpenAudioMixDialog = remember { { showAudioMixDialog = true } }
                InlineQueueCompactNowPlayingHeader(
                    currentTrack = currentTrack,
                    isPlaying = isPlaying,
                    accentColor = accentColor,
                    isQueueScrollingProvider = isQueueScrollingProvider,
                    showHeaderMenu = showHeaderMenu,
                    onShowHeaderMenuChange = stableOnShowHeaderMenuChange,
                    onHeaderArtworkClick = onHeaderArtworkClick,
                    onToggleFavorite = onToggleFavorite,
                    onOpenAudioMixDialog = stableOnOpenAudioMixDialog,
                    onOpenTagInspector = onOpenTagInspector,
                    onShareTrack = shareSingleQueueTrack,
                    onAddSongsClick = onAddSongsClick,
                    onCloseInlineQueue = onCloseInlineQueue
                )
            }
        }

        // 2. Obsidian 4-Pill Material 3 Hero Switch Row: [AudioMix] [Shuffle] [Repeat] [Infinity ∞]
        item(key = "queue_four_pill_controls", contentType = "queue_four_pill_controls") {
            val stableOnOpenAudioMixDialog = remember { { showAudioMixDialog = true } }
            ObsidianFourPillControlStrip(
                isAudioMixEnabled = isAudioMixEnabled,
                audioMixDurationSec = audioMixDurationSec,
                isShuffle = isShuffle,
                autoplayMode = autoplayMode,
                accentColor = accentColor,
                onToggleAudioMix = onToggleAudioMix,
                onOpenAudioMixDialog = stableOnOpenAudioMixDialog,
                onToggleShuffle = onToggleShuffle,
                onLongClickShuffle = onLongClickShuffle,
                onCycleRepeat = onCycleRepeat,
                onToggleInfinityAutoplay = onToggleInfinityAutoplay
            )
        }

        // 3. "Continue Playing" Section Header + Song Count + Shuffle/Autoplay Status + Actions
        item(key = "queue_continue_header", contentType = "queue_continue_header") {
            val stableOnToggleSelection = remember {
                {
                    if (isSelectionModeState.value) {
                        selectedIdsState.value = emptySet()
                        isSelectionModeState.value = false
                    } else {
                        isSelectionModeState.value = true
                    }
                }
            }
            val stableOnReshuffleClick = remember(onReshuffle, sectionCoroutineScope, lazyListState) {
                if (onReshuffle != null) {
                    {
                        onReshuffle()
                        sectionCoroutineScope.launch {
                            runCatching { lazyListState.scrollToItem(0) }
                        }
                        Unit
                    }
                } else {
                    null
                }
            }
            InlineQueueContinueHeader(
                isShuffle = isShuffle,
                autoplayMode = autoplayMode,
                shuffleModeLabel = shuffleModeLabel,
                totalRemainingCount = totalRemainingCount,
                estimatedFinishTime = estimatedFinishTime,
                estimatedFinishTimeState = estimatedFinishTimeState,
                accentColor = accentColor,
                isSelectionMode = isSelectionMode,
                onToggleSelectionMode = stableOnToggleSelection,
                onReshuffleClick = stableOnReshuffleClick,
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
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = DesignTokens.Type.headline,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Play a playlist, album, or enable ∞ Autoplay to continue playing automatically.",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.body,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else if (isSearchFiltering && !isAsyncFilterPending && filteredQueueIndexed.isEmpty() && filteredUpcomingIndexed.isEmpty()) {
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
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = DesignTokens.Type.headline,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Try searching another song title, artist, or album in your active queue.",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.body,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            // Explicit Queue Items (Play Next section shown separately from regular queue)
            if (visiblePlayNextCount > 0) {
                item(key = "queue_play_next_header", contentType = "queue_section_header") {
                    InlineQueueSectionHeader(
                        title = "Play Next",
                        count = visiblePlayNextCount,
                        accentColor = accentColor,
                        modifier = Modifier.testTag("queue_play_next_header")
                    )
                }
            }
            if (isSearchFiltering) {
                itemsIndexed(
                    items = filteredPlayNextIndexed,
                    key = { _, indexed -> "m_queue_${indexed.entry.entryId}" },
                    contentType = { _, _ -> "obsidian_queue_row" }
                ) { itemIndex, indexed ->
                    Box(modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = MotionSpec.SpringSmoothIntOffset)) { filteredQueueRowContent(itemIndex, indexed) }
                }
                if (visiblePlayNextCount > 0 && visibleRegularCount > 0) {
                    item(key = "queue_up_next_header", contentType = "queue_section_header") {
                        InlineQueueSectionHeader(
                            title = "Up Next",
                            count = visibleRegularCount,
                            accentColor = accentColor,
                            modifier = Modifier.testTag("queue_up_next_header")
                        )
                    }
                }
                itemsIndexed(
                    items = filteredQueueRegularIndexed,
                    key = { _, indexed -> "m_queue_${indexed.entry.entryId}" },
                    contentType = { _, _ -> "obsidian_queue_row" }
                ) { itemIndex, indexed ->
                    Box(modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = MotionSpec.SpringSmoothIntOffset)) { filteredQueueRowContent(itemIndex, indexed) }
                }
            } else {
                itemsIndexed(
                    items = localPlayNext,
                    key = { _, entry -> "m_queue_${entry.entryId}" },
                    contentType = { _, _ -> "obsidian_queue_row" }
                ) { _, entry ->
                    reorderableQueueRowContent(entry)
                }
                if (visiblePlayNextCount > 0 && visibleRegularCount > 0) {
                    item(key = "queue_up_next_header", contentType = "queue_section_header") {
                        InlineQueueSectionHeader(
                            title = "Up Next",
                            count = visibleRegularCount,
                            accentColor = accentColor,
                            modifier = Modifier.testTag("queue_up_next_header")
                        )
                    }
                }
                itemsIndexed(
                    items = localQueueRegular,
                    key = { _, entry -> "m_queue_${entry.entryId}" },
                    contentType = { _, _ -> "obsidian_queue_row" }
                ) { _, entry ->
                    reorderableQueueRowContent(entry)
                }
            }

                // Full Upcoming Context / Shuffled Library Items (virtualized by LazyColumn — zero artificial truncation)
                if (isSearchFiltering) {
                    itemsIndexed(
                        items = filteredUpcomingIndexed,
                        key = { _, indexed -> "m_upcoming_${indexed.entry.entryId}" },
                        contentType = { _, _ -> "obsidian_upcoming_row" }
                    ) { _, indexed ->
                        val entryId = indexed.entry.entryId
                        val track = indexed.entry.track
                        val isCurrent = currentTrack?.id == track.id
                        val isSelected = if (!isSelectionMode) {
                            false
                        } else {
                            remember(entryId) {
                                derivedStateOf { entryId in selectedIdsState.value }
                            }.value
                        }
                        val rowClick = remember(track, entryId, onPlayUpcomingTrack) {
                            {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                if (isSelectionModeState.value) {
                                    toggleEntrySelection(entryId)
                                } else {
                                    onPlayUpcomingTrack(track)
                                }
                            }
                        }
                        val rowLongClick = remember(entryId, haptic) {
                            {
                                haptic.safePerform(HapticFeedbackType.LongPress)
                                toggleEntrySelection(entryId)
                            }
                        }
                        val rowRemoveUpcoming = remember(entryId) {
                            { removeUpcomingEntryById(entryId) }
                        }
                        val rowPromoteUpcoming = remember(entryId, indexed.entry) {
                            { promoteUpcomingEntryToPlayNext(indexed.entry) }
                        }
                        val rowToggleFav = remember(entryId, track) {
                            { latestOnToggleFavorite(track) }
                        }
                        val rowEditTags = remember(entryId, track) {
                            { latestOnOpenTagInspector(track) }
                        }
                        val rowShare = remember(entryId, track) {
                            { shareSingleQueueTrack(track) }
                        }
                        ObsidianQueueSongRow(
                            track = track,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            isDragging = false,
                            accentColor = accentColor,
                            onClick = rowClick,
                            onRemove = if (isQueueLocked) null else rowRemoveUpcoming,
                            onLongClick = rowLongClick,
                            onMoveToPlayNext = if (isQueueLocked) null else rowPromoteUpcoming,
                            onToggleFavorite = rowToggleFav,
                            onEditTags = rowEditTags,
                            onShare = rowShare,
                            inSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            dragHandleModifier = Modifier,
                            showDragHandle = false,
                            isScrollingProvider = isQueueScrollingProvider,
                            trimOffscreenMemory = shouldTrimQueueMemory,
                            playbackArtRevisionFlow = ArtworkAvailabilityCache.playbackArtworkRevision,
                            allowRgb565 = allowRgb565,
                            modifier = Modifier.fillMaxWidth().animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = MotionSpec.SpringSmoothIntOffset)
                        )
                    }
                } else {
                    itemsIndexed(
                        items = localUpcoming,
                        key = { _, entry -> "m_upcoming_${entry.entryId}" },
                        contentType = { _, _ -> "obsidian_upcoming_row" }
                    ) { _, entry ->
                        val entryId = entry.entryId
                        val track = entry.track
                        val itemKey = "m_upcoming_$entryId"
                        val isCurrent = currentTrack?.id == track.id
                        val isSelected = if (!isSelectionMode) {
                            false
                        } else {
                            remember(entryId) {
                                derivedStateOf { entryId in selectedIdsState.value }
                            }.value
                        }
                        val rowClick = remember(track, entryId, onPlayUpcomingTrack) {
                            {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                if (isSelectionModeState.value) {
                                    toggleEntrySelection(entryId)
                                } else {
                                    onPlayUpcomingTrack(track)
                                }
                            }
                        }
                        val rowLongClick = remember(entryId, haptic) {
                            {
                                haptic.safePerform(HapticFeedbackType.LongPress)
                                toggleEntrySelection(entryId)
                            }
                        }
                        val rowRemoveUpcoming = remember(entryId) {
                            { removeUpcomingEntryById(entryId) }
                        }
                        val rowPromoteUpcoming = remember(entryId, entry) {
                            { promoteUpcomingEntryToPlayNext(entry) }
                        }
                        val rowMoveUp = remember(entryId) {
                            { reorderUpcomingEntryToIndex(entryId) { idx, _ -> idx - 1 } }
                        }
                        val rowMoveDown = remember(entryId) {
                            { reorderUpcomingEntryToIndex(entryId) { idx, _ -> idx + 1 } }
                        }
                        val rowToggleFav = remember(entryId, track) {
                            { latestOnToggleFavorite(track) }
                        }
                        val rowEditTags = remember(entryId, track) {
                            { latestOnOpenTagInspector(track) }
                        }
                        val rowShare = remember(entryId, track) {
                            { shareSingleQueueTrack(track) }
                        }

                        ReorderableItem(
                            state = reorderState,
                            key = itemKey,
                            enabled = canDragReorder && (activeDragSection == null || activeDragSection == "upcoming"),
                            animateItemModifier = if (animateReorderRows) {
                                Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    placementSpec = MotionSpec.SpringSmoothIntOffset
                                )
                            } else {
                                Modifier
                            }
                        ) { isDragging ->
                            // Non-delegated State<Float> read strictly in graphicsLayer: zero row recompositions during drag pickup/drop
                            val dragScaleState = animateFloatAsState(
                                targetValue = if (isDragging) 1.028f else 1f,
                                animationSpec = MotionSpec.SpringMicro,
                                label = "upcomingRowDragScale"
                            )
                            val canMoveUpcomingUp = !isQueueLocked && upcomingFirstId != null && entryId != upcomingFirstId
                            val canMoveUpcomingDown = !isQueueLocked && upcomingLastId != null && entryId != upcomingLastId
                            ObsidianQueueSongRow(
                                track = track,
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && isPlaying,
                                isDragging = isDragging,
                                accentColor = accentColor,
                                onClick = rowClick,
                                onRemove = if (isQueueLocked) null else rowRemoveUpcoming,
                                onLongClick = rowLongClick,
                                onMoveToPlayNext = if (isQueueLocked) null else rowPromoteUpcoming,
                                onMoveUp = if (canMoveUpcomingUp) rowMoveUp else null,
                                onMoveDown = if (canMoveUpcomingDown) rowMoveDown else null,
                                onToggleFavorite = rowToggleFav,
                                onEditTags = rowEditTags,
                                onShare = rowShare,
                                inSelectionMode = isSelectionMode,
                                isSelected = isSelected,
                                dragHandleModifier = Modifier.draggableHandle(
                                    enabled = canDragReorder,
                                    onDragStarted = onUpcomingDragStarted,
                                    onDragStopped = onUpcomingDragStopped
                                ),
                                showDragHandle = canDragReorder,
                                isScrollingProvider = isQueueScrollingProvider,
                                trimOffscreenMemory = shouldTrimQueueMemory,
                                playbackArtRevisionFlow = ArtworkAvailabilityCache.playbackArtworkRevision,
                                allowRgb565 = allowRgb565,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val s = dragScaleState.value
                                        scaleX = s
                                        scaleY = s
                                    }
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

        AnimatedVisibility(
            visible = isSelectionMode,
            enter = if (isReducedMotion) {
                ObsidianMotion.Sheets.ReducedFadeIn
            } else {
                fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                    slideInVertically(MotionSpec.SpringSmoothIntOffset) { it / 4 }
            },
            exit = if (isReducedMotion) {
                ObsidianMotion.Sheets.ReducedFadeOut
            } else {
                fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                    slideOutVertically(MotionSpec.SpringSmoothIntOffset) { it / 4 }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 640.dp)
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = if (bottomContentPadding > 80.dp) 84.dp else 12.dp
                )
        ) {
            val allVisibleEntryIds = remember(
                isSearchFiltering,
                filteredQueueIndexed,
                filteredUpcomingIndexed,
                localQueue,
                localUpcoming
            ) {
                val ids = LinkedHashSet<String>()
                if (isSearchFiltering) {
                    filteredQueueIndexed.forEach { ids.add(it.entry.entryId) }
                    filteredUpcomingIndexed.forEach { ids.add(it.entry.entryId) }
                } else {
                    localQueue.forEach { ids.add(it.entryId) }
                    localUpcoming.forEach { ids.add(it.entryId) }
                }
                ids
            }
            val selectedCount = selectedEntryIds.size
            val allSelected = allVisibleEntryIds.isNotEmpty() && selectedCount >= allVisibleEntryIds.size

            Surface(
                shape = ObsidianShapes.Dp22,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("obsidian_queue_selection_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            selectedEntryIds = emptySet()
                            isSelectionMode = false
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("obsidian_queue_selection_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Exit selection",
                            tint = appColors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Text(
                        text = "$selectedCount selected",
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    TextButton(
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            selectedEntryIds = if (allSelected) emptySet() else allVisibleEntryIds
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("obsidian_queue_select_all_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SelectAll,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (allSelected) "None" else "All",
                            color = accentColor,
                            fontSize = DesignTokens.Type.body,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    IconButton(
                        enabled = selectedCount > 0,
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            val tracksToShare = buildList {
                                for (entry in localQueue) {
                                    if (entry.entryId in selectedEntryIds) add(entry.track)
                                }
                                for (entry in localUpcoming) {
                                    if (entry.entryId in selectedEntryIds) add(entry.track)
                                }
                            }
                            if (tracksToShare.isNotEmpty()) {
                                if (onShareTracks != null) {
                                    onShareTracks(tracksToShare)
                                } else {
                                    TrackShareHelper.shareTracks(context, tracksToShare)
                                }
                            }
                            selectedEntryIds = emptySet()
                            isSelectionMode = false
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("obsidian_queue_batch_share_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share selected songs",
                            tint = if (selectedCount > 0) appColors.textPrimary else appColors.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Button(
                        enabled = selectedCount > 0,
                        onClick = {
                            if (latestIsQueueLocked) {
                                Toast.makeText(context, "Unlock queue first to remove tracks", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            haptic.safePerform(HapticFeedbackType.LongPress)
                            val toRemove = selectedEntryIds
                            if (onRemoveQueueEntries != null) {
                                onRemoveQueueEntries(toRemove)
                            } else {
                                onCommitQueueOrder?.invoke(localQueue.filterNot { it.entryId in toRemove })
                                onCommitUpcomingOrder?.invoke(localUpcoming.filterNot { it.entryId in toRemove })
                            }
                            selectedEntryIds = emptySet()
                            isSelectionMode = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.error,
                            contentColor = colorScheme.onError,
                            disabledContainerColor = colorScheme.error.copy(alpha = 0.25f),
                            disabledContentColor = colorScheme.onSurfaceVariant
                        ),
                        shape = ObsidianShapes.Dp14,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("obsidian_queue_batch_delete_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (selectedCount > 0) "Delete ($selectedCount)" else "Delete",
                            fontSize = DesignTokens.Type.body,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

