package com.anuj.obsidian.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.components.QualityBadge
import com.anuj.obsidian.ui.components.SelectSongsForQueueSheet
import com.anuj.obsidian.ui.player.PrefetchStatus
import com.anuj.obsidian.ui.player.PrefetchTrackState
import com.anuj.obsidian.ui.components.mornye.MornyeAudioQualityPill
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.util.Locale

private val QUEUE_MIX_DATE_FORMAT = object : ThreadLocal<java.text.SimpleDateFormat>() {
    override fun initialValue(): java.text.SimpleDateFormat =
        java.text.SimpleDateFormat("MMM d", Locale.getDefault())
}

private fun remapOrderedEntries(entries: List<QueueEntry>, orderedIds: List<Long>): List<QueueEntry> {
    val buckets = HashMap<Long, ArrayDeque<QueueEntry>>(entries.size)
    for (entry in entries) {
        buckets.getOrPut(entry.track.id) { ArrayDeque() }.addLast(entry)
    }
    return orderedIds.mapNotNull { id -> buckets[id]?.removeFirstOrNull() }
}



/**
 * Resolves the dynamic list index from the stable occurrence key.
 */
private fun findIndexFromKey(key: String, list: List<DownloadedTrack>, prefix: String): Int {
    if (!key.startsWith(prefix)) return -1
    val withoutPrefix = key.removePrefix(prefix)
    val trackIdStr = withoutPrefix.substringBefore("_occ")
    val occurrenceStr = withoutPrefix.substringAfter("_occ", "0")
    val trackId = trackIdStr.toLongOrNull() ?: return -1
    val targetOccurrence = occurrenceStr.toIntOrNull() ?: 0

    var currentOcc = 0
    for (i in list.indices) {
        if (list[i].id == trackId) {
            if (currentOcc == targetOccurrence) return i
            currentOcc++
        }
    }
    return -1
}



@androidx.compose.runtime.Immutable
private data class QueueScreenPlayerSlice(
    val currentTrack: com.anuj.obsidian.data.model.DownloadedTrack?,
    val isPlaying: Boolean,
    val queueEntries: List<com.anuj.obsidian.data.model.QueueEntry>,
    val upcomingEntries: List<com.anuj.obsidian.data.model.QueueEntry>,
    val isShuffle: Boolean,
    val shuffleMode: com.anuj.obsidian.data.model.AdvancedShuffleMode,
    val smartShuffleMode: com.anuj.obsidian.ui.player.ShuffleMode,
    val autoplayMode: com.anuj.obsidian.ui.AutoplayMode,
    val speed: Float
)

@Composable
private fun QueueActionChip(
    isActive: Boolean,
    icon: ImageVector,
    contentDescription: String,
    activeTint: Color,
    inactiveTint: Color,
    tag: String,
    onClick: () -> Unit,
    iconSize: Dp = 19.dp
) {
    val colors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = isObsidianReducedMotion()
    val activeContainer = remember(colors.primary) { colors.primary.copy(alpha = 0.16f) }
    val activeBorder = remember(colors.primary) { colors.primary.copy(alpha = 0.30f) }
    val neutralContainer = remember(colorScheme.surfaceContainerHigh) {
        colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
    }
    val neutralBorder = remember(colorScheme.outlineVariant) {
        colorScheme.outlineVariant.copy(alpha = 0.35f)
    }
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val containerColor by animateColorAsState(
        targetValue = if (isActive) activeContainer else neutralContainer,
        animationSpec = colorSpec,
        label = "queue_action_chip_container"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isActive) activeBorder else neutralBorder,
        animationSpec = colorSpec,
        label = "queue_action_chip_border"
    )
    val iconTint by animateColorAsState(
        targetValue = if (isActive) activeTint else inactiveTint,
        animationSpec = colorSpec,
        label = "queue_action_chip_icon"
    )
    Surface(
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = Modifier.pressSpring(scaleDown = 0.90f, shape = CircleShape)
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(48.dp)
                .semantics { selected = isActive }
                .testTag(tag)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

@Composable
fun QueueScreen(
    viewModel: ObsidianViewModel,
    isActivePage: Boolean = true,
    onModalOrOverlayActiveChanged: (Boolean) -> Unit = {}
) {
    @OptIn(ExperimentalFoundationApi::class)
    val explicitListPrefetch = remember {
        androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 3)
    }
    @OptIn(ExperimentalFoundationApi::class)
    val explicitLazyListState = rememberLazyListState(prefetchStrategy = explicitListPrefetch)

    var showAddSongsSheet by remember { mutableStateOf(false) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    var showImportPlaylistDialog by remember { mutableStateOf(false) }
    var showSaveQueuePlaylistDialog by remember { mutableStateOf(false) }
    var showRemoveQueueCompletelyDialog by remember { mutableStateOf(false) }
    var showShuffleSheet by remember { mutableStateOf(false) }
    var isQueueReorderDragging by remember { mutableStateOf(false) }

    val hasBlockingModalOrDrag = isActivePage && (
        showAddSongsSheet ||
            showOptionsMenu ||
            showImportPlaylistDialog ||
            showSaveQueuePlaylistDialog ||
            showRemoveQueueCompletelyDialog ||
            showShuffleSheet ||
            isQueueReorderDragging
        )
    val latestOnModalChanged by androidx.compose.runtime.rememberUpdatedState(onModalOrOverlayActiveChanged)
    LaunchedEffect(hasBlockingModalOrDrag) {
        latestOnModalChanged(hasBlockingModalOrDrag)
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnModalChanged(false)
        }
    }

    if (!isActivePage) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }
    val playerState by remember(viewModel) {
        viewModel.playerState
            .map { st ->
                QueueScreenPlayerSlice(
                    currentTrack = st.currentTrack,
                    isPlaying = st.isPlaying,
                    queueEntries = st.queueEntries,
                    upcomingEntries = st.upcomingEntries,
                    isShuffle = st.isShuffle,
                    shuffleMode = st.shuffleMode,
                    smartShuffleMode = st.smartShuffleMode,
                    autoplayMode = st.autoplayMode,
                    speed = st.speed
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { st ->
            QueueScreenPlayerSlice(
                currentTrack = st.currentTrack,
                isPlaying = st.isPlaying,
                queueEntries = st.queueEntries,
                upcomingEntries = st.upcomingEntries,
                isShuffle = st.isShuffle,
                shuffleMode = st.shuffleMode,
                smartShuffleMode = st.smartShuffleMode,
                autoplayMode = st.autoplayMode,
                speed = st.speed
            )
        }
    )
    val queueUndoBanner by viewModel.queueUndoBanner.collectAsStateWithLifecycle()
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val is24HourClock = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }

    var showQueueSearch by remember { mutableStateOf(false) }
    var queueSearchQuery by remember { mutableStateOf("") }
    var isQueueLocked by remember { mutableStateOf(false) }

    val queueTracks = playerState.queueEntries
    val upcomingTracks = playerState.upcomingEntries
    val currentTrack = playerState.currentTrack
    val isPlaying = playerState.isPlaying
    val hasMultipleLibraryTracks by remember(viewModel) {
        viewModel.tracks.map { it.size > 1 }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size > 1)

    val totalQueueDuration = remember(queueTracks, upcomingTracks, currentTrack?.durationSeconds) {
        val qSum = queueTracks.sumOf { it.track.durationSeconds }
        val upSum = upcomingTracks.sumOf { it.track.durationSeconds }
        val curSum = currentTrack?.durationSeconds ?: 0
        qSum + upSum + curSum
    }

    val staticFinishLabel = remember(
        currentTrack?.id,
        queueTracks.size,
        upcomingTracks.size,
        totalQueueDuration,
        playerState.speed,
        is24HourClock
    ) {
        val posMs = (viewModel.currentPositionSeconds.value * 1000f).toLong().coerceAtLeast(0L)
        val remainingMs = com.anuj.obsidian.ui.player.QueueSessionHelper.computeRemainingPlaybackMs(
            currentTrack = currentTrack,
            currentPositionMs = posMs,
            queueEntries = queueTracks,
            upcomingEntries = upcomingTracks,
            playbackSpeed = playerState.speed
        )
        com.anuj.obsidian.ui.player.QueueSessionHelper.formatFinishClockTime(
            remainingMs = remainingMs,
            nowEpochMs = System.currentTimeMillis(),
            is24Hour = is24HourClock
        )
    }

    LaunchedEffect(explicitLazyListState) {
        snapshotFlow { explicitLazyListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(explicitLazyListState, scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(explicitLazyListState, false)
        }
    }
    val showJumpToTopButton by remember {
        derivedStateOf {
            explicitLazyListState.firstVisibleItemIndex > 3
        }
    }

    val headerAutoMixConfig by remember(viewModel) {
        viewModel.settings
            .map { it.dualDeckAutoMixEnabled to it.dualDeckAutoMixDurationSec }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let { it.dualDeckAutoMixEnabled to it.dualDeckAutoMixDurationSec }
    )

    val queueTopHeaderContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Header Title + Action Strip (scrolls smoothly with the queue & never wraps mid-word)
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Playing Next",
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                QueueHeaderMetaSubtitle(
                    viewModel = viewModel,
                    currentTrack = currentTrack,
                    queueTracks = queueTracks,
                    upcomingTracks = upcomingTracks,
                    totalQueueDuration = totalQueueDuration,
                    playbackSpeed = playerState.speed,
                    isPlaying = isPlaying,
                    is24HourClock = is24HourClock,
                    accentColor = appColors.primary
                )
                Spacer(modifier = Modifier.height(6.dp))
                MornyeAudioQualityPill(
                    text = if (headerAutoMixConfig.first) {
                        "AUTOMIX • ${headerAutoMixConfig.second.toInt()}S CROSSFADE"
                    } else {
                        "AUTOMIX OFF"
                    }
                )
            }

            val outlineVariant = MaterialTheme.colorScheme.outlineVariant
            val neutralChipBorderColor = remember(outlineVariant) { outlineVariant.copy(alpha = 0.35f) }
            val neutralChipColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                    // Instant Queue Search Button (filter 100s of queued/shuffled songs live)
                    if (queueTracks.isNotEmpty() || upcomingTracks.isNotEmpty()) {
                        QueueActionChip(
                            isActive = showQueueSearch,
                            icon = if (showQueueSearch) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = if (showQueueSearch) "Close Queue Search" else "Search Queue",
                            activeTint = appColors.primaryLight,
                            inactiveTint = appColors.primary,
                            tag = "queue_search_toggle_btn",
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                showQueueSearch = !showQueueSearch
                                if (!showQueueSearch) queueSearchQuery = ""
                            }
                        )
                    }

                    // Queue Lock Toggle Button (prevents accidental reorder/remove/clear)
                    QueueActionChip(
                        isActive = isQueueLocked,
                        icon = if (isQueueLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = if (isQueueLocked) "Unlock Queue" else "Lock Queue",
                        activeTint = appColors.primaryLight,
                        inactiveTint = appColors.textSecondary,
                        iconSize = 18.dp,
                        tag = "queue_lock_toggle_btn",
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            isQueueLocked = !isQueueLocked
                            val msg = if (isQueueLocked) "Queue locked against accidental edits" else "Queue unlocked"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )

                    // Add Songs Button
                    Surface(
                        shape = CircleShape,
                        color = neutralChipColor,
                        border = BorderStroke(0.75.dp, neutralChipBorderColor),
                        modifier = Modifier.pressSpring(scaleDown = 0.90f, shape = CircleShape)
                    ) {
                        IconButton(
                            onClick = {
                                if (isQueueLocked) {
                                    Toast.makeText(context, "Unlock queue first to add or edit tracks", Toast.LENGTH_SHORT).show()
                                } else {
                                    showAddSongsSheet = true
                                }
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Add Songs to Queue",
                                tint = appColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Shuffle / Reshuffle Button (always available when library or queue has songs)
                    val canShuffle = queueTracks.size > 1 || upcomingTracks.size > 1 || hasMultipleLibraryTracks
                    if (canShuffle) {
                        val isShuffleOn = playerState.isShuffle
                        QueueActionChip(
                            isActive = isShuffleOn,
                            icon = Icons.Default.Shuffle,
                            contentDescription = if (isShuffleOn) "Reshuffle All Songs" else "Shuffle All Songs",
                            activeTint = appColors.primaryLight,
                            inactiveTint = appColors.primary,
                            tag = "queue_top_shuffle_btn",
                            onClick = {
                                if (queueTracks.size > 1) {
                                    viewModel.shuffleExplicitQueue()
                                    Toast.makeText(context, "Reshuffled queue", Toast.LENGTH_SHORT).show()
                                } else {
                                    viewModel.reshuffle()
                                    val msg = if (isShuffleOn) "Reshuffled all songs" else "Shuffled all songs into queue"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                                coroutineScope.launch {
                                    runCatching { explicitLazyListState.scrollToItem(0) }
                                }
                                haptic.safePerform(HapticFeedbackType.LongPress)
                            }
                        )
                    }

                    // More Menu Button
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = neutralChipColor,
                            border = BorderStroke(0.75.dp, neutralChipBorderColor),
                            modifier = Modifier.pressSpring(scaleDown = 0.90f, shape = CircleShape)
                        ) {
                            IconButton(
                                onClick = { showOptionsMenu = true },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Queue Options",
                                    tint = appColors.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        if (showOptionsMenu) {
                            DropdownMenu(
                                expanded = true,
                                onDismissRequest = { showOptionsMenu = false },
                                // One menu surface language across the app.
                                shape = ObsidianShapes.Dp14,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                    .copy(alpha = DesignTokens.Alpha.glassStrong),
                                tonalElevation = 0.dp,
                                shadowElevation = 8.dp
                            ) {
                            if (currentTrack != null) {
                                DropdownMenuItem(
                                    text = { Text("Jump to Current Track", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null, tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        coroutineScope.launch {
                                            runCatching { explicitLazyListState.animateScrollToItem(0, animationSpec = MotionSpec.SpringSmooth) }
                                        }
                                    }
                                )
                            }
                            if (upcomingTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Reshuffle Upcoming", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        viewModel.reshuffle()
                                        coroutineScope.launch {
                                            runCatching { explicitLazyListState.scrollToItem(0) }
                                        }
                                        Toast.makeText(context, "Reshuffled upcoming tracks", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                            if (currentTrack != null || queueTracks.isNotEmpty() || upcomingTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Save Queue as Playlist", color = appColors.textPrimary, fontWeight = FontWeight.SemiBold) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showSaveQueuePlaylistDialog = true
                                    }
                                )
                            }
                            if (queueTracks.size + upcomingTracks.size > 1) {
                                DropdownMenuItem(
                                    text = { Text("Reverse Queue Order", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.SwapVert, contentDescription = null, tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        if (viewModel.reverseQueueOrder()) {
                                            Toast.makeText(context, "Reversed queue order", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Remove Duplicates", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.ClearAll, contentDescription = null, tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        val removed = viewModel.removeDuplicateQueueTracks()
                                        val msg = if (removed > 0) "Removed $removed duplicate track${if (removed == 1) "" else "s"}" else "No duplicate tracks in queue"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                            if (queueTracks.size > 1 || upcomingTracks.size > 1) {
                                DropdownMenuItem(
                                    text = { Text("Harmonic DJ Automix (Camelot)", color = appColors.primary, fontWeight = FontWeight.Bold) },
                                    leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = "Harmonic DJ Automix", tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        val snapshotCurrent = currentTrack
                                        val snapshotQueue = queueTracks
                                        val snapshotUpcoming = upcomingTracks
                                        if (snapshotQueue.size <= 150 && snapshotUpcoming.size <= 150) {
                                            if (snapshotQueue.size > 1) {
                                                val orderedSteps = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.orderTracksHarmonically(
                                                    anchorTrack = snapshotCurrent,
                                                    candidates = snapshotQueue.map { it.track }
                                                )
                                                viewModel.commitExplicitQueueOrder(remapOrderedEntries(snapshotQueue, orderedSteps.map { it.track.id }))
                                            }
                                            if (snapshotUpcoming.size > 1) {
                                                val orderedStepsUp = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.orderTracksHarmonically(
                                                    anchorTrack = snapshotCurrent,
                                                    candidates = snapshotUpcoming.map { it.track }
                                                )
                                                viewModel.commitUpcomingOrder(remapOrderedEntries(snapshotUpcoming, orderedStepsUp.map { it.track.id }))
                                            }
                                            Toast.makeText(context, "Harmonic DJ Automix applied (Camelot + BPM locked)", Toast.LENGTH_SHORT).show()
                                        } else {
                                            coroutineScope.launch {
                                                val (remappedQueue, remappedUpcoming) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                                    val q = if (snapshotQueue.size > 1) {
                                                        val steps = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.orderTracksHarmonically(
                                                            anchorTrack = snapshotCurrent,
                                                            candidates = snapshotQueue.map { it.track }
                                                        )
                                                        remapOrderedEntries(snapshotQueue, steps.map { it.track.id })
                                                    } else null
                                                    val u = if (snapshotUpcoming.size > 1) {
                                                        val stepsUp = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.orderTracksHarmonically(
                                                            anchorTrack = snapshotCurrent,
                                                            candidates = snapshotUpcoming.map { it.track }
                                                        )
                                                        remapOrderedEntries(snapshotUpcoming, stepsUp.map { it.track.id })
                                                    } else null
                                                    q to u
                                                }
                                                if (remappedQueue != null) viewModel.commitExplicitQueueOrder(remappedQueue)
                                                if (remappedUpcoming != null) viewModel.commitUpcomingOrder(remappedUpcoming)
                                                Toast.makeText(context, "Harmonic DJ Automix applied (Camelot + BPM locked)", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("DJ Setlist Energy Arc (Warm-Up → Peak)", color = appColors.primary, fontWeight = FontWeight.Bold) },
                                    leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = "DJ Setlist Energy Arc", tint = appColors.primary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        val snapshotCurrent = currentTrack
                                        val snapshotQueue = queueTracks
                                        val snapshotUpcoming = upcomingTracks
                                        if (snapshotQueue.size <= 150 && snapshotUpcoming.size <= 150) {
                                            if (snapshotQueue.size > 1) {
                                                val arc = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                                                    anchorTrack = snapshotCurrent,
                                                    candidates = snapshotQueue.map { it.track },
                                                    arcMode = com.anuj.obsidian.audio.mastering.SetlistArcMode.WARMUP_TO_PEAK
                                                )
                                                viewModel.commitExplicitQueueOrder(remapOrderedEntries(snapshotQueue, arc.orderedTracks.map { it.id }))
                                            }
                                            if (snapshotUpcoming.size > 1) {
                                                val arcUp = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                                                    anchorTrack = snapshotCurrent,
                                                    candidates = snapshotUpcoming.map { it.track },
                                                    arcMode = com.anuj.obsidian.audio.mastering.SetlistArcMode.WARMUP_TO_PEAK
                                                )
                                                viewModel.commitUpcomingOrder(remapOrderedEntries(snapshotUpcoming, arcUp.orderedTracks.map { it.id }))
                                            }
                                            Toast.makeText(context, "DJ Setlist Energy Arc applied (Warm-Up → Peak Hour)", Toast.LENGTH_SHORT).show()
                                        } else {
                                            coroutineScope.launch {
                                                val (remappedQueue, remappedUpcoming) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                                    val q = if (snapshotQueue.size > 1) {
                                                        val arc = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                                                            anchorTrack = snapshotCurrent,
                                                            candidates = snapshotQueue.map { it.track },
                                                            arcMode = com.anuj.obsidian.audio.mastering.SetlistArcMode.WARMUP_TO_PEAK
                                                        )
                                                        remapOrderedEntries(snapshotQueue, arc.orderedTracks.map { it.id })
                                                    } else null
                                                    val u = if (snapshotUpcoming.size > 1) {
                                                        val arcUp = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                                                            anchorTrack = snapshotCurrent,
                                                            candidates = snapshotUpcoming.map { it.track },
                                                            arcMode = com.anuj.obsidian.audio.mastering.SetlistArcMode.WARMUP_TO_PEAK
                                                        )
                                                        remapOrderedEntries(snapshotUpcoming, arcUp.orderedTracks.map { it.id })
                                                    } else null
                                                    q to u
                                                }
                                                if (remappedQueue != null) viewModel.commitExplicitQueueOrder(remappedQueue)
                                                if (remappedUpcoming != null) viewModel.commitUpcomingOrder(remappedUpcoming)
                                                Toast.makeText(context, "DJ Setlist Energy Arc applied (Warm-Up → Peak Hour)", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                            }
                            if (queueTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Clear Queue", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, tint = appColors.textSecondary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        viewModel.clearQueue()
                                        Toast.makeText(context, "Cleared queue", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                            if (upcomingTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Clear Upcoming", color = appColors.textPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, tint = appColors.textSecondary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        viewModel.clearUpcomingTracks()
                                        Toast.makeText(context, "Cleared upcoming tracks", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                            if (queueTracks.isNotEmpty() || upcomingTracks.isNotEmpty()) {
                                val errorTint = MaterialTheme.colorScheme.error
                                DropdownMenuItem(
                                    text = { Text("Clear All Queue & Upcoming", color = errorTint) },
                                    leadingIcon = { Icon(Icons.Default.ClearAll, contentDescription = null, tint = errorTint) },
                                    onClick = {
                                        showOptionsMenu = false
                                        viewModel.clearAllQueueAndUpcoming()
                                        Toast.makeText(context, "Cleared all queue and upcoming", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                // Destructive "Remove Queue Completely" – clears everything including playback context/resume state
                                DropdownMenuItem(
                                    text = { Text("Remove Queue Completely", color = errorTint) },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = errorTint) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showRemoveQueueCompletelyDialog = true
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Play Web Playlist", color = appColors.primary, fontWeight = FontWeight.Bold) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary) },
                                onClick = {
                                    showOptionsMenu = false
                                    showImportPlaylistDialog = true
                                }
                            )
                            }
                        }
                    }
            }

            // Collapsible Live Queue Search Bar (scrolls smoothly with the queue header)
            AnimatedVisibility(
                visible = showQueueSearch && (queueTracks.isNotEmpty() || upcomingTracks.isNotEmpty()),
                enter = fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) +
                    expandVertically(animationSpec = MotionSpec.SpringExpandIntSize),
                exit = fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) +
                    shrinkVertically(animationSpec = MotionSpec.SpringExpandIntSize)
            ) {
                // Counting runs off the main thread: with a large queue, countMatches over
                // every entry per keystroke was blocking composition.
                val matchCount by androidx.compose.runtime.produceState(
                    initialValue = queueTracks.size + upcomingTracks.size,
                    queueSearchQuery,
                    queueTracks,
                    upcomingTracks
                ) {
                    value = if (queueSearchQuery.isBlank()) {
                        queueTracks.size + upcomingTracks.size
                    } else {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            com.anuj.obsidian.ui.components.QueueFilterHelper.countMatches(queueTracks, queueSearchQuery) +
                                com.anuj.obsidian.ui.components.QueueFilterHelper.countMatches(upcomingTracks, queueSearchQuery)
                        }
                    }
                }
                OutlinedTextField(
                    value = queueSearchQuery,
                    onValueChange = { queueSearchQuery = it },
                    placeholder = {
                        Text(
                            text = "Filter ${queueTracks.size + upcomingTracks.size} queued songs by title, artist, album...",
                            color = appColors.textMuted,
                            fontSize = DesignTokens.Type.body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (queueSearchQuery.isNotBlank()) {
                                Text(
                                    text = "$matchCount",
                                    color = appColors.primary,
                                    fontFamily = ObsidianTheme.monoFont,
                                    fontSize = DesignTokens.Type.caption,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(end = 2.dp)
                                )
                                IconButton(
                                    onClick = { queueSearchQuery = "" },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear Search",
                                        tint = appColors.textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    },
                    shape = ObsidianShapes.Dp16,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("queue_search_input")
                )
            }
        }
    }

    if (showImportPlaylistDialog) {
        QueueImportPlaylistDialog(
            context = context,
            appColors = appColors,
            viewModel = viewModel,
            onDismiss = { showImportPlaylistDialog = false }
        )
    }

    if (showSaveQueuePlaylistDialog) {
        QueueSaveAsPlaylistDialog(
            appColors = appColors,
            currentTrack = currentTrack,
            queueTracks = queueTracks,
            upcomingTracks = upcomingTracks,
            viewModel = viewModel,
            onDismiss = { showSaveQueuePlaylistDialog = false }
        )
    }

    if (showRemoveQueueCompletelyDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveQueueCompletelyDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            shape = ObsidianShapes.Dialog,
            title = {
                Text(
                    text = "Remove Queue Completely",
                    color = appColors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "This will clear the entire playback queue, upcoming context, current track, shuffle state, and saved resume session, and reset the notification and playback service. Your library, playlists, and listening/track history will be preserved. Continue?",
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveQueueCompletelyDialog = false
                        viewModel.clearPlaybackQueueCompletely()
                        Toast.makeText(context, "Queue removed completely", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveQueueCompletelyDialog = false }) {
                    Text("Cancel", color = appColors.textSecondary)
                }
            }
        )
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
        ) {
            // Main Content Area
            val isQueueCompletelyEmpty = currentTrack == null && queueTracks.isEmpty() && upcomingTracks.isEmpty()
            AnimatedContent(
                targetState = isQueueCompletelyEmpty,
                transitionSpec = {
                    (fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) +
                        scaleIn(initialScale = 0.96f, animationSpec = MotionSpec.SpringSmooth))
                        .togetherWith(
                            fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) +
                                scaleOut(targetScale = 0.97f, animationSpec = MotionSpec.SpringMicro)
                        )
                        .using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> androidx.compose.animation.core.snap() })
                },
                label = "QueueEmptyPopulatedTransition",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { emptyState ->
            if (emptyState) {
                Column(modifier = Modifier.fillMaxSize()) {
                    queueTopHeaderContent()
                    QueueEmptyStateView(
                        appColors = appColors,
                        viewModel = viewModel,
                        onAddSongsClick = { showAddSongsSheet = true }
                    )
                }
            } else {
                val audioMixConfig by remember(viewModel) {
                    viewModel.settings
                        .map { it.dualDeckAutoMixEnabled to it.dualDeckAutoMixDurationSec }
                        .distinctUntilChanged()
                }.collectAsStateWithLifecycle(
                    initialValue = viewModel.settings.value.let { it.dualDeckAutoMixEnabled to it.dualDeckAutoMixDurationSec }
                )

                if (showShuffleSheet) {
                    com.anuj.obsidian.ui.player.components.PlayerShuffleSheet(
                        shuffleMode = playerState.shuffleMode,
                        smartShuffleMode = playerState.smartShuffleMode,
                        dynamicPrimaryColor = appColors.primary,
                        onSelectShuffleMode = { viewModel.setAdvancedShuffleMode(it) },
                        onSelectSmartShuffleMode = { mode -> viewModel.setSmartShuffleMode(mode) },
                        onDismiss = { showShuffleSheet = false }
                    )
                }

                val activeShuffleLabel = remember(playerState.smartShuffleMode, playerState.shuffleMode) {
                    when (playerState.smartShuffleMode) {
                        com.anuj.obsidian.ui.player.ShuffleMode.SMART_SHUFFLE -> "Smart Shuffle"
                        com.anuj.obsidian.ui.player.ShuffleMode.SMART_MIX -> "Smart Mix"
                        com.anuj.obsidian.ui.player.ShuffleMode.ENERGY_FLOW -> "Energy Flow"
                        com.anuj.obsidian.ui.player.ShuffleMode.GENRE_TRANSITIONS -> "Genres"
                        com.anuj.obsidian.ui.player.ShuffleMode.DISCOVERY -> "Discovery"
                        com.anuj.obsidian.ui.player.ShuffleMode.RECENT_BIAS -> "Favorites"
                        else -> when (playerState.shuffleMode) {
                            com.anuj.obsidian.data.model.AdvancedShuffleMode.SHUFFLE_CATEGORIES -> "Categories"
                            com.anuj.obsidian.data.model.AdvancedShuffleMode.SHUFFLE_TRACKS -> "Tracks"
                            com.anuj.obsidian.data.model.AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES -> "Smart Mix"
                            else -> "All Songs"
                        }
                    }
                }

                val stableOnHeaderArtworkClick = remember(viewModel) { { viewModel.showFullPlayer(true) } }
                val stableOnToggleFavorite = remember(viewModel) { { t: DownloadedTrack -> viewModel.toggleFavorite(t) } }
                val stableOnOpenTagInspector = remember(viewModel) { { t: DownloadedTrack -> viewModel.openTagInspector(t) } }
                val stableOnToggleAudioMix = remember(viewModel) {
                    { enabled: Boolean, durationSec: Float -> viewModel.setDualDeckAutoMixConfig(enabled, durationSec) }
                }
                val stableOnToggleShuffle = remember(viewModel) { { viewModel.toggleShuffle() } }
                val stableOnLongClickShuffle = remember { { showShuffleSheet = true } }
                val stableOnPlayQueueIndex = remember(viewModel) { { index: Int -> viewModel.playQueueIndex(index) } }
                val stableOnPlayUpcomingTrack = remember(viewModel) { { track: DownloadedTrack -> viewModel.playUpcomingTrack(track) } }
                val stableOnMoveQueueTrack = remember(viewModel) { { from: Int, to: Int -> viewModel.moveQueueTrack(from, to) } }
                val stableOnReorderUpcomingTrack = remember(viewModel) { { from: Int, to: Int -> viewModel.reorderUpcomingTrack(from, to) } }
                val stableOnCommitQueueOrder = remember(viewModel) { { entries: List<QueueEntry> -> viewModel.commitExplicitQueueOrder(entries) } }
                val stableOnCommitUpcomingOrder = remember(viewModel) { { entries: List<QueueEntry> -> viewModel.commitUpcomingOrder(entries) } }
                val stableOnReshuffle = remember(viewModel, context) {
                    {
                        viewModel.reshuffle()
                        Toast.makeText(context, "Reshuffled all songs", Toast.LENGTH_SHORT).show()
                    }
                }
                val stableOnReorderDraggingChanged = remember { { dragging: Boolean -> isQueueReorderDragging = dragging } }

                val latestLocked by androidx.compose.runtime.rememberUpdatedState(isQueueLocked)
                val latestAutoplayMode by androidx.compose.runtime.rememberUpdatedState(playerState.autoplayMode)
                val stableOnCycleRepeat = remember(viewModel, context) {
                    {
                        val nextMode = when (latestAutoplayMode) {
                            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL -> com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE
                            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE -> com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK
                            else -> com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL
                        }
                        viewModel.setAutoplayMode(nextMode)
                        val label = when (nextMode) {
                            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ALL -> "Repeat All"
                            com.anuj.obsidian.ui.AutoplayMode.REPEAT_ONE -> "Repeat One"
                            else -> "Repeat Off"
                        }
                        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                    }
                }
                val stableOnToggleInfinity = remember(viewModel, context) {
                    {
                        val nextMode = if (latestAutoplayMode == com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY) {
                            com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK
                        } else {
                            com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY
                        }
                        viewModel.setAutoplayMode(nextMode)
                        val msg = if (nextMode == com.anuj.obsidian.ui.AutoplayMode.AUTOPLAY_LIBRARY) {
                            "∞ Autoplay On • Playing similar songs"
                        } else {
                            "∞ Autoplay Off"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                val stableOnRemoveQueueTrack = remember(viewModel, context) {
                    { index: Int ->
                        if (latestLocked) {
                            Toast.makeText(context, "Unlock queue first to remove tracks", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.removeTrackFromQueueAtIndex(index)
                        }
                    }
                }
                val stableOnRemoveQueueEntries = remember<(Set<String>) -> Unit>(viewModel, context) {
                    { entryIds ->
                        if (latestLocked) {
                            Toast.makeText(context, "Unlock queue first to remove tracks", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.removeQueueEntriesByIds(entryIds)
                        }
                    }
                }
                val stableOnPromoteUpcoming = remember(viewModel, context) {
                    { track: DownloadedTrack ->
                        if (latestLocked) {
                            Toast.makeText(context, "Unlock queue first to edit Play Next", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.playNextInQueue(track)
                            Toast.makeText(context, "Moved \"${track.title}\" to Play Next", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                val stableOnClearAll = remember(viewModel, context) {
                    {
                        if (latestLocked) {
                            Toast.makeText(context, "Unlock queue first to clear tracks", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.clearAllQueueAndUpcoming()
                            Toast.makeText(context, "Cleared queue", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                val stableOnAddSongsClick = remember(context) {
                    {
                        if (latestLocked) {
                            Toast.makeText(context, "Unlock queue first to add tracks", Toast.LENGTH_SHORT).show()
                        } else {
                            showAddSongsSheet = true
                        }
                    }
                }

                val latestTopHeaderContent by androidx.compose.runtime.rememberUpdatedState(queueTopHeaderContent)
                val stableTopHeaderSlot = remember { @Composable { latestTopHeaderContent() } }

                com.anuj.obsidian.ui.components.ObsidianInlineQueueView(
                    currentTrack = currentTrack,
                    isPlaying = isPlaying,
                    queueEntries = queueTracks,
                    upcomingEntries = upcomingTracks,
                    isShuffle = playerState.isShuffle,
                    autoplayMode = playerState.autoplayMode,
                    isAudioMixEnabled = audioMixConfig.first,
                    audioMixDurationSec = audioMixConfig.second,
                    accentColor = appColors.primary,
                    showCompactHeader = true,
                    onHeaderArtworkClick = stableOnHeaderArtworkClick,
                    onToggleFavorite = stableOnToggleFavorite,
                    onOpenTagInspector = stableOnOpenTagInspector,
                    onToggleAudioMix = stableOnToggleAudioMix,
                    onToggleShuffle = stableOnToggleShuffle,
                    onLongClickShuffle = stableOnLongClickShuffle,
                    onCycleRepeat = stableOnCycleRepeat,
                    onToggleInfinityAutoplay = stableOnToggleInfinity,
                    onPlayQueueIndex = stableOnPlayQueueIndex,
                    onPlayUpcomingTrack = stableOnPlayUpcomingTrack,
                    onMoveQueueTrack = stableOnMoveQueueTrack,
                    onReorderUpcomingTrack = stableOnReorderUpcomingTrack,
                    onCommitQueueOrder = stableOnCommitQueueOrder,
                    onCommitUpcomingOrder = stableOnCommitUpcomingOrder,
                    onRemoveQueueTrack = stableOnRemoveQueueTrack,
                    onRemoveQueueEntries = stableOnRemoveQueueEntries,
                    onPromoteUpcomingToPlayNext = stableOnPromoteUpcoming,
                    onClearAll = stableOnClearAll,
                    onAddSongsClick = stableOnAddSongsClick,
                    onReshuffle = stableOnReshuffle,
                    shuffleModeLabel = activeShuffleLabel,
                    estimatedFinishTime = staticFinishLabel.ifBlank { null },
                    searchQuery = if (showQueueSearch) queueSearchQuery else "",
                    listState = explicitLazyListState,
                    onReorderDraggingChanged = stableOnReorderDraggingChanged,
                    topHeaderSlot = stableTopHeaderSlot,
                    bottomContentPadding = 132.dp,
                    isQueueLocked = isQueueLocked,
                    modifier = Modifier.fillMaxSize()
                )
            }
            }
        }

        QueueUndoBannerAndJumpFabHost(
            queueUndoBanner = queueUndoBanner,
            showJumpToTopButton = showJumpToTopButton,
            hasCurrentTrack = currentTrack != null,
            appColors = appColors,
            onUndo = { viewModel.undoLastQueueAction() },
            onDismissUndo = { viewModel.dismissQueueUndo() },
            onJumpToTop = {
                coroutineScope.launch {
                    runCatching { explicitLazyListState.animateScrollToItem(0, animationSpec = MotionSpec.SpringSmooth) }
                }
            }
        )
    }

    // Modal Sheet for adding songs to the queue
    if (showAddSongsSheet) {
        val libraryTracks by viewModel.tracks.collectAsStateWithLifecycle()
        SelectSongsForQueueSheet(
            allTracks = libraryTracks,
            onAddNext = { selected ->
                if (selected.isNotEmpty()) {
                    viewModel.addTracksToNextQueue(selected)
                    Toast.makeText(context, "Added ${selected.size} tracks to play next", Toast.LENGTH_SHORT).show()
                }
                showAddSongsSheet = false
            },
            onAddEnd = { selected ->
                if (selected.isNotEmpty()) {
                    viewModel.addTracksToQueue(selected)
                    Toast.makeText(context, "Added ${selected.size} tracks to queue", Toast.LENGTH_SHORT).show()
                }
                showAddSongsSheet = false
            },
            onDismiss = { showAddSongsSheet = false }
        )
    }
}


