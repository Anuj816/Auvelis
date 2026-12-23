package com.anuj.obsidian.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.launch
import kotlin.math.abs

private val QueuePlayingScrimColor = Color.Black.copy(alpha = 0.42f)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ObsidianQueueSongRow(
    track: DownloadedTrack,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isDragging: Boolean,
    accentColor: Color,
    isPlayNext: Boolean = false,
    isManuallyQueued: Boolean = false,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    onLongClick: (() -> Unit)? = null,
    onMoveToTop: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    onMoveToPlayNext: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onEditTags: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    inSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    dragHandleModifier: Modifier = Modifier,
    showDragHandle: Boolean = true,
    isScrollingProvider: () -> Boolean = { false },
    trimOffscreenMemory: Boolean = false,
    playbackArtRevision: Int = ArtworkAvailabilityCache.playbackArtworkRevision.value,
    allowRgb565: Boolean = DevicePerformanceManager.currentBudget.allowRgb565,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = isObsidianReducedMotion()
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val rowBgColor by animateColorAsState(
        targetValue = when {
            isSelected -> accentColor.copy(alpha = 0.16f)
            isDragging -> colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
            isCurrent -> accentColor.copy(alpha = 0.14f)
            isPlayNext -> accentColor.copy(alpha = 0.14f)
            isManuallyQueued -> accentColor.copy(alpha = 0.14f)
            else -> Color.Transparent
        },
        animationSpec = colorSpec,
        label = "queue_row_bg"
    )
    val rowBorderColor by animateColorAsState(
        targetValue = when {
            isSelected || isDragging -> accentColor.copy(alpha = 0.30f)
            isCurrent -> accentColor.copy(alpha = 0.30f)
            isPlayNext -> accentColor.copy(alpha = 0.30f)
            isManuallyQueued -> accentColor.copy(alpha = 0.30f)
            else -> Color.Transparent
        },
        animationSpec = colorSpec,
        label = "queue_row_border"
    )
    val rowTitleColor by animateColorAsState(
        targetValue = if (isCurrent) accentColor else appColors.textPrimary,
        animationSpec = colorSpec,
        label = "queue_row_title"
    )
    val swipeRemoveEnabled = onRemove != null && !isDragging && !inSelectionMode
    val removeThresholdPx = remember(density) { with(density) { 80.dp.toPx() } }
    val removeMaxPx = remember(density) { with(density) { 126.dp.toPx() } }
    val dragHandleGuardPx = remember(density) { with(density) { 56.dp.toPx() } }
    val swipeOffsetState = remember { mutableFloatStateOf(0f) }
    var isSwipeEngaged by remember { mutableStateOf(false) }
    val rawDragAccum = remember { mutableFloatStateOf(0f) }
    val removeDetentFired = remember { mutableStateOf(false) }
    val boundTrackId = remember { mutableLongStateOf(track.id) }
    if (boundTrackId.longValue != track.id) {
        boundTrackId.longValue = track.id
        if (isSwipeEngaged || swipeOffsetState.floatValue != 0f) {
            swipeOffsetState.floatValue = 0f
            rawDragAccum.floatValue = 0f
            removeDetentFired.value = false
            isSwipeEngaged = false
        }
    }
    val latestOnRemove by rememberUpdatedState(onRemove)
    val latestSwipeRemoveEnabled by rememberUpdatedState(swipeRemoveEnabled)
    val latestIsDragging by rememberUpdatedState(isDragging)
    val latestShowDragHandle by rememberUpdatedState(showDragHandle && !inSelectionMode)

    Box(
        modifier = modifier
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .then(
                if (isSwipeEngaged) {
                    Modifier.graphicsLayer {
                        shape = ObsidianShapes.Dp14
                        clip = true
                    }
                } else {
                    Modifier
                }
            )
    ) {
        // Zero idle overhead: delete backdrop only composes while swiping left on this row
        if (swipeRemoveEnabled && isSwipeEngaged) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val ox = swipeOffsetState.floatValue
                        alpha = if (ox < -2f) 1f else 0f
                    }
                    .background(colorScheme.errorContainer.copy(alpha = 0.90f))
                    .padding(end = 18.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.graphicsLayer {
                        val p = SwipeQueueActionMath.swipeProgress(swipeOffsetState.floatValue, removeThresholdPx)
                        alpha = p.coerceIn(0f, 1f)
                        val s = 0.84f + (0.22f * p.coerceIn(0f, 1.15f))
                        scaleX = s
                        scaleY = s
                    }
                ) {
                    Text(
                        text = "Remove",
                        color = colorScheme.onErrorContainer,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove from Queue",
                        tint = colorScheme.onErrorContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val ox = swipeOffsetState.floatValue
                    if (ox != 0f) translationX = ox
                }
                .then(
                    if (onRemove != null && !inSelectionMode) {
                        Modifier.pointerInput(dragHandleGuardPx, removeThresholdPx, removeMaxPx) {
                            val slop = viewConfiguration.touchSlop * 1.35f
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // Never intercept touches on the right-side drag handle or while dragging/locked
                                if (!latestSwipeRemoveEnabled || latestIsDragging) return@awaitEachGesture
                                if (latestShowDragHandle && down.position.x >= size.width - dragHandleGuardPx) {
                                    return@awaitEachGesture
                                }
                                var totalDx = 0f
                                var totalDy = 0f
                                var leftSwipeLocked = false
                                var cancelled = false
                                var activePointerId = down.id

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == activePointerId }
                                        ?: event.changes.firstOrNull()
                                        ?: break
                                    activePointerId = change.id

                                    if (!change.pressed) {
                                        break
                                    }
                                    if (change.isConsumed || latestIsDragging || !latestSwipeRemoveEnabled) {
                                        cancelled = true
                                        break
                                    }

                                    val delta = change.positionChange()
                                    totalDx += delta.x
                                    totalDy += delta.y

                                    if (!leftSwipeLocked) {
                                        val absX = abs(totalDx)
                                        val absY = abs(totalDy)
                                        if ((absY > slop && absY >= absX) || (totalDx > slop && absX > absY * 1.25f)) {
                                            // Vertical scroll or right-swipe (global tab swipe) wins cleanly
                                            cancelled = true
                                            break
                                        }
                                        if (totalDx < -slop && absX > absY * 1.4f) {
                                            leftSwipeLocked = true
                                            isSwipeEngaged = true
                                            rawDragAccum.floatValue = swipeOffsetState.floatValue
                                            removeDetentFired.value = false
                                        }
                                    }

                                    if (leftSwipeLocked) {
                                        change.consume()
                                        rawDragAccum.floatValue = (rawDragAccum.floatValue + delta.x).coerceAtMost(0f)
                                        val rubber = SwipeQueueActionMath.rubberBandOffset(
                                            rawOffsetPx = rawDragAccum.floatValue,
                                            thresholdPx = removeThresholdPx,
                                            maxTravelPx = removeMaxPx
                                        )
                                        val crossed = rubber <= -removeThresholdPx
                                        if (crossed && !removeDetentFired.value) {
                                            removeDetentFired.value = true
                                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        } else if (!crossed && removeDetentFired.value) {
                                            removeDetentFired.value = false
                                        }
                                        swipeOffsetState.floatValue = rubber
                                    }
                                }

                                if (leftSwipeLocked) {
                                    val finalOffset = swipeOffsetState.floatValue
                                    val shouldRemove = !cancelled && finalOffset <= -removeThresholdPx
                                    rawDragAccum.floatValue = 0f
                                    removeDetentFired.value = false
                                    if (shouldRemove) {
                                        latestOnRemove?.invoke()
                                    }
                                    scope.launch {
                                        animate(
                                            initialValue = finalOffset,
                                            targetValue = 0f,
                                            animationSpec = ObsidianMotion.GestureSettlingSpring
                                        ) { value, _ ->
                                            swipeOffsetState.floatValue = value
                                        }
                                        swipeOffsetState.floatValue = 0f
                                        isSwipeEngaged = false
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .background(
                    color = rowBgColor,
                    shape = ObsidianShapes.Dp14
                )
                .border(0.75.dp, rowBorderColor, ObsidianShapes.Dp14)
                .padding(horizontal = 6.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(26.dp)
                            .background(accentColor, ObsidianShapes.Dp4)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }

                QueueRowArtworkThumbnail(
                    track = track,
                    isPlaying = isPlaying,
                    accentColor = accentColor,
                    isScrollingProvider = isScrollingProvider,
                    playbackArtRevision = playbackArtRevision,
                    allowRgb565 = allowRgb565
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = rowTitleColor,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 15.sp,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val isExplicitTrack = remember(track.title) {
                        track.title.length >= 10 &&
                            track.title.contains("explicit", ignoreCase = true) && (
                                track.title.contains("[explicit]", ignoreCase = true) ||
                                    track.title.contains("(explicit)", ignoreCase = true) ||
                                    track.title.contains("explicit version", ignoreCase = true)
                                )
                    }
                    val badgeBorderColor = remember(colorScheme.outlineVariant) {
                        colorScheme.outlineVariant.copy(alpha = 0.35f)
                    }
                    if (isPlayNext) {
                        Box(
                            modifier = Modifier
                                .background(accentColor.copy(alpha = 0.16f), ObsidianShapes.Dp3)
                                .border(0.5.dp, accentColor.copy(alpha = 0.30f), ObsidianShapes.Dp3)
                                .padding(horizontal = 4.dp, vertical = 0.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "PLAY NEXT",
                                color = accentColor,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    } else if (isManuallyQueued) {
                        Box(
                            modifier = Modifier
                                .background(accentColor.copy(alpha = 0.16f), ObsidianShapes.Dp3)
                                .border(0.5.dp, accentColor.copy(alpha = 0.30f), ObsidianShapes.Dp3)
                                .padding(horizontal = 4.dp, vertical = 0.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "QUEUED",
                                color = accentColor,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    if (isExplicitTrack) {
                        Box(
                            modifier = Modifier
                                .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f), ObsidianShapes.Dp3)
                                .border(0.5.dp, badgeBorderColor, ObsidianShapes.Dp3)
                                .padding(horizontal = 4.dp, vertical = 0.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "E",
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    } else {
                        val qualityBadgeLabel = remember(track.format, track.bitrateKbps) {
                            when {
                                track.format.equals("FLAC", ignoreCase = true) -> "FLAC"
                                track.format.equals("ALAC", ignoreCase = true) -> "ALAC"
                                track.format.equals("WAV", ignoreCase = true) -> "WAV"
                                track.bitrateKbps >= 320 -> "HQ"
                                else -> null
                            }
                        }
                        if (qualityBadgeLabel != null) {
                            Box(
                                modifier = Modifier
                                    .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f), ObsidianShapes.Dp3)
                                    .border(0.5.dp, badgeBorderColor, ObsidianShapes.Dp3)
                                    .padding(horizontal = 4.dp, vertical = 0.5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = qualityBadgeLabel,
                                    color = appColors.textSecondary,
                                    fontFamily = ObsidianTheme.monoFont,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                    }
                    Text(
                        text = track.artist,
                        color = appColors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                }
            }

            if (inSelectionMode) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "Selected" else "Select song",
                        tint = if (isSelected) accentColor else appColors.textMuted,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                val hasCustomizeActions = onMoveToTop != null ||
                    onMoveUp != null ||
                    onMoveDown != null ||
                    onMoveToPlayNext != null ||
                    onToggleFavorite != null ||
                    onEditTags != null ||
                    onShare != null
                if (hasCustomizeActions) {
                    var showRowMenu by remember(track.id) { mutableStateOf(false) }
                    Box {
                        IconButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                showRowMenu = true
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("queue_row_customize_btn_${track.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Customize ${track.title}",
                                tint = appColors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (showRowMenu) {
                            // Block background interaction while menu is open
                            // by using a full-coverage modifier that consumes touches
                            DropdownMenu(
                                expanded = true,
                                // Back press and outside taps must close the menu like any popup.
                                onDismissRequest = { showRowMenu = false },
                                modifier = Modifier
                                    .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                                    .then(Modifier.clickable {})  // consume clicks to block background
                            ) {
                            if (onMoveToPlayNext != null) {
                                DropdownMenuItem(
                                    text = { Text("Move to Play Next", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                            contentDescription = null,
                                            tint = accentColor
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onMoveToPlayNext()
                                    }
                                )
                            }
                            if (onMoveToTop != null) {
                                DropdownMenuItem(
                                    text = { Text("Move to Top", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.VerticalAlignTop,
                                            contentDescription = null,
                                            tint = accentColor
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onMoveToTop()
                                    }
                                )
                            }
                            if (onMoveUp != null) {
                                DropdownMenuItem(
                                    text = { Text("Move Up", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowUp,
                                            contentDescription = null,
                                            tint = appColors.textSecondary
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onMoveUp()
                                    }
                                )
                            }
                            if (onMoveDown != null) {
                                DropdownMenuItem(
                                    text = { Text("Move Down", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = appColors.textSecondary
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onMoveDown()
                                    }
                                )
                            }
                            if (onEditTags != null) {
                                DropdownMenuItem(
                                    text = { Text("Edit Tags & Artwork", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Edit,
                                            contentDescription = null,
                                            tint = accentColor
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onEditTags()
                                    }
                                )
                            }
                            if (onToggleFavorite != null) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (track.isFavorite) "Remove from Favorites" else "Add to Favorites",
                                            color = appColors.textPrimary
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (track.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                                            contentDescription = null,
                                            tint = if (track.isFavorite) appColors.goldAccent else appColors.textSecondary
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onToggleFavorite()
                                    }
                                )
                            }
                            if (onShare != null) {
                                DropdownMenuItem(
                                    text = { Text("Share Song", color = appColors.textPrimary) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = null,
                                            tint = appColors.textSecondary
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        onShare()
                                    }
                                )
                            }
                            if (onRemove != null) {
                                DropdownMenuItem(
                                    text = { Text("Remove from Queue", color = colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = null,
                                            tint = colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        haptic.safePerform(HapticFeedbackType.LongPress)
                                        onRemove()
                                    }
                                )
                                }
                            }
                        }
                    }
                }

                if (showDragHandle) {
                    val idleHandleTint = remember(appColors.textSecondary) {
                        appColors.textSecondary.copy(alpha = 0.78f)
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .systemGestureExclusion()
                            .then(dragHandleModifier)
                            .testTag("queue_row_drag_handle_${track.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.DragHandle,
                            contentDescription = "Reorder Song",
                            tint = if (isDragging) accentColor else idleHandleTint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun QueueRowArtworkThumbnail(
    track: DownloadedTrack,
    isPlaying: Boolean,
    accentColor: Color = ObsidianTheme.colors.primary,
    isScrollingProvider: () -> Boolean,
    playbackArtRevision: Int = ArtworkAvailabilityCache.playbackArtworkRevision.value,
    allowRgb565: Boolean = DevicePerformanceManager.currentBudget.allowRgb565
) {
    val context = LocalContext.current
    val hasArt = remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        hasRealArtwork(track)
    }
    val memKey = remember(track.id, track.albumArtUrl, track.localFilePath) {
        "queue_thumb_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
    }
    val imageLoader = remember(context) { coil.Coil.imageLoader(context) }
    val initiallyCached = remember(memKey, imageLoader) {
        imageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(memKey)) != null
    }
    var artLoaded by remember(memKey, playbackArtRevision) {
        mutableStateOf(initiallyCached)
    }
    var loadFailed by remember(memKey, playbackArtRevision) {
        mutableStateOf(false)
    }
    val colorScheme = MaterialTheme.colorScheme
    val idleThumbBorderColor = remember(colorScheme.outlineVariant) {
        colorScheme.outlineVariant.copy(alpha = 0.35f)
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer {
                shape = ObsidianShapes.Dp10
                clip = true
            }
            .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
            .border(
                width = 0.75.dp,
                color = if (isPlaying) accentColor.copy(alpha = 0.30f) else idleThumbBorderColor,
                shape = ObsidianShapes.Dp10
            ),
        contentAlignment = Alignment.Center
    ) {
        if (!hasArt || loadFailed || !artLoaded) {
            TrackArtworkPlaceholder(
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 10.dp,
                iconSize = 20.dp
            )
        }
        if (hasArt && !loadFailed) {
            AsyncImage(
                model = remember(track.id, track.albumArtUrl, track.localFilePath, memKey, allowRgb565, playbackArtRevision) {
                    ImageRequest.Builder(context)
                        .data(track)
                        .memoryCacheKey(memKey)
                        .size(160)
                        .precision(Precision.INEXACT)
                        .allowRgb565(allowRgb565)
                        .crossfade(false)
                        .build()
                },
                onSuccess = {
                    artLoaded = true
                    loadFailed = false
                },
                onError = {
                    loadFailed = true
                    artLoaded = false
                },
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (isPlaying) {
            QueueRowPlayingOverlayLeaf(isScrollingProvider = isScrollingProvider)
        }
    }
}

@Composable
private fun QueueRowPlayingOverlayLeaf(
    isScrollingProvider: () -> Boolean
) {
    if (!isScrollingProvider()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(QueuePlayingScrimColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = "Playing",
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
