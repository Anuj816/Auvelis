package com.anuj.obsidian.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.positionChange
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.SwipeQueueAction
import com.anuj.obsidian.ui.components.SwipeQueueActionMath
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

private val SongCardShape = ObsidianShapes.Dp16
private val SongCardArtShape = ObsidianShapes.Dp10
private val SongCardSwipeBadgeShape = ObsidianShapes.Dp12
private val BatchDockItemShape = ObsidianShapes.Dp14

/**
 * Obsidian Song Card with square cover art, bold title, artist/album subtitle,
 * audiophile spec row, swipe-to-queue gestures, and favorite/options actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ObsidianSongCard(
    track: DownloadedTrack,
    isPlaying: Boolean,
    allowRgb565: Boolean = DevicePerformanceManager.currentBudget.allowRgb565,
    isReducedMotion: Boolean = com.anuj.obsidian.ui.animation.isObsidianReducedMotion(),
    inSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onSelectTrack: (DownloadedTrack) -> Unit,
    onLongPressTrack: ((DownloadedTrack) -> Unit)? = null,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onOptionsClicked: (DownloadedTrack) -> Unit,
    optionsMenu: (@Composable () -> Unit)? = null,
    onSwipePlayNext: ((DownloadedTrack) -> Unit)? = null,
    onSwipeAddToQueue: ((DownloadedTrack) -> Unit)? = null,
    trimOffscreenMemory: Boolean = false,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeScope = rememberCoroutineScope()
    val isHighlighted = isPlaying || isSelected
    val cardBase by animateColorAsState(
        targetValue = if (isHighlighted) appColors.primary.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = if (isReducedMotion) snap() else ObsidianMotion.Micro.ColorShift,
        label = "library_card_base"
    )
    val cardBorderColor by animateColorAsState(
        targetValue = if (isHighlighted) appColors.primary.copy(alpha = 0.30f) else Color.Transparent,
        animationSpec = if (isReducedMotion) snap() else ObsidianMotion.Micro.ColorShift,
        label = "library_card_border"
    )
    // Hoisted out of the row content so recompositions don't rebuild the same colors per row.
    // The theme values are read in composition (their getters are composable), not inside remember.
    val outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
    val surfaceHighColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val rimBorderColor = remember(outlineVariantColor) { outlineVariantColor.copy(alpha = 0.35f) }
    val artworkBgColor = remember(surfaceHighColor) { surfaceHighColor.copy(alpha = 0.82f) }
    val latestTrack by rememberUpdatedState(track)
    val latestOnSelectTrack by rememberUpdatedState(onSelectTrack)
    val latestOnLongPressTrack by rememberUpdatedState(onLongPressTrack)
    val hasLongPress = onLongPressTrack != null
    val onRowClick = remember(track.id) { { latestOnSelectTrack(latestTrack) } }
    val onRowLongClick: (() -> Unit)? = remember(track.id, hasLongPress) {
        if (hasLongPress) {
            {
                latestOnLongPressTrack?.invoke(latestTrack)
                Unit
            }
        } else {
            null
        }
    }
    val clickModifier = remember(onRowClick, onRowLongClick) {
        if (onRowLongClick != null) {
            Modifier.combinedClickable(
                onClick = onRowClick,
                onLongClick = onRowLongClick
            )
        } else {
            Modifier.clickable(onClick = onRowClick)
        }
    }
    val hasArtwork = remember(track.id, track.albumArtUrl, track.localFilePath) {
        hasRealArtwork(track)
    }

    val swipeEnabled = !inSelectionMode && (onSwipePlayNext != null || onSwipeAddToQueue != null)
    val swipeThresholdPx = remember(density) { with(density) { 74.dp.toPx() } }
    val swipeMaxTravelPx = remember(density) { with(density) { 122.dp.toPx() } }
    val swipeOffsetState = remember(track.id) { mutableFloatStateOf(0f) }
    var isSwipeEngaged by remember(track.id) { mutableStateOf(false) }
    val rawDragAccum = remember(track.id) { mutableFloatStateOf(0f) }
    val thresholdCrossedHaptic = remember(track.id) { mutableStateOf(false) }
    val swipeSettleJob = remember(track.id) { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val latestPlayNext by rememberUpdatedState(onSwipePlayNext)
    val latestAddToQueue by rememberUpdatedState(onSwipeAddToQueue)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isSwipeEngaged) {
                    Modifier.graphicsLayer {
                        shape = SongCardShape
                        clip = true
                    }
                } else {
                    Modifier
                }
            )
    ) {
        // Zero idle overhead: backdrop nodes only compose while the user is actively swiping this row
        if (swipeEnabled && isSwipeEngaged) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val ox = swipeOffsetState.floatValue
                        alpha = if (abs(ox) > 2f) 1f else 0f
                    }
                    .padding(horizontal = DesignTokens.Spacing.lg),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left side revealed when swiping RIGHT → Play Next
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            val ox = swipeOffsetState.floatValue
                            val p = if (ox > 0f) {
                                SwipeQueueActionMath.swipeProgress(ox, swipeThresholdPx)
                            } else 0f
                            alpha = p.coerceIn(0f, 1f)
                            val s = 0.82f + (0.24f * p.coerceIn(0f, 1.15f))
                            scaleX = s
                            scaleY = s
                            shape = SongCardSwipeBadgeShape
                            clip = true
                        }
                        .background(appColors.primary.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = "Play Next",
                        tint = appColors.primaryLight,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Play Next",
                        color = appColors.primaryLight,
                        fontSize = DesignTokens.Type.caption,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Right side revealed when swiping LEFT → Add to Queue
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            val ox = swipeOffsetState.floatValue
                            val p = if (ox < 0f) {
                                SwipeQueueActionMath.swipeProgress(ox, swipeThresholdPx)
                            } else 0f
                            alpha = p.coerceIn(0f, 1f)
                            val s = 0.82f + (0.24f * p.coerceIn(0f, 1.15f))
                            scaleX = s
                            scaleY = s
                            shape = SongCardSwipeBadgeShape
                            clip = true
                        }
                        .background(appColors.secondary.copy(alpha = 0.24f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Queue",
                        color = appColors.secondary,
                        fontSize = DesignTokens.Type.caption,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Add to Queue",
                        tint = appColors.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (swipeEnabled) {
                        Modifier
                            .then(
                                if (isSwipeEngaged) {
                                    Modifier.graphicsLayer {
                                        val ox = swipeOffsetState.floatValue
                                        if (ox != 0f) translationX = ox
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .pointerInput(swipeEnabled) {
                                val slop = viewConfiguration.touchSlop * 1.4f
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    var totalDx = 0f
                                    var totalDy = 0f
                                    var horizontalLocked = false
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
                                        if (change.isConsumed) {
                                            cancelled = true
                                            break
                                        }

                                        val delta = change.positionChange()
                                        totalDx += delta.x
                                        totalDy += delta.y

                                        if (!horizontalLocked) {
                                            val absX = abs(totalDx)
                                            val absY = abs(totalDy)
                                            if (absY > slop && absY >= absX) {
                                                // Vertical list scroll won cleanly; do not interfere
                                                cancelled = true
                                                break
                                            }
                                            if (absX > slop && absX > absY * 1.5f) {
                                                horizontalLocked = true
                                                swipeSettleJob[0]?.cancel()
                                                swipeSettleJob[0] = null
                                                isSwipeEngaged = true
                                                rawDragAccum.floatValue = swipeOffsetState.floatValue
                                                thresholdCrossedHaptic.value = false
                                            }
                                        }

                                        if (horizontalLocked) {
                                            change.consume()
                                            rawDragAccum.floatValue += delta.x
                                            val rubber = SwipeQueueActionMath.rubberBandOffset(
                                                rawOffsetPx = rawDragAccum.floatValue,
                                                thresholdPx = swipeThresholdPx,
                                                maxTravelPx = swipeMaxTravelPx
                                            )
                                            val action = SwipeQueueActionMath.resolveSwipeAction(
                                                offsetPx = rubber,
                                                thresholdPx = swipeThresholdPx,
                                                allowRightPlayNext = latestPlayNext != null,
                                                allowLeftAddToQueue = latestAddToQueue != null
                                            )
                                            val crossed = action != SwipeQueueAction.NONE
                                            if (crossed && !thresholdCrossedHaptic.value) {
                                                thresholdCrossedHaptic.value = true
                                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                            } else if (!crossed && thresholdCrossedHaptic.value) {
                                                thresholdCrossedHaptic.value = false
                                            }
                                            swipeOffsetState.floatValue = rubber
                                        }
                                    }

                                    if (horizontalLocked) {
                                        val finalOffset = swipeOffsetState.floatValue
                                        if (!cancelled) {
                                            val action = SwipeQueueActionMath.resolveSwipeAction(
                                                offsetPx = finalOffset,
                                                thresholdPx = swipeThresholdPx,
                                                allowRightPlayNext = latestPlayNext != null,
                                                allowLeftAddToQueue = latestAddToQueue != null
                                            )
                                            when (action) {
                                                SwipeQueueAction.PLAY_NEXT -> {
                                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                                    latestPlayNext?.invoke(latestTrack)
                                                }
                                                SwipeQueueAction.ADD_TO_QUEUE -> {
                                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                                    latestAddToQueue?.invoke(latestTrack)
                                                }
                                                SwipeQueueAction.NONE -> Unit
                                            }
                                        }
                                        rawDragAccum.floatValue = 0f
                                        thresholdCrossedHaptic.value = false
                                        // Cancel any in-flight settle so back-to-back swipes cannot fight over the row offset.
                                        swipeSettleJob[0]?.cancel()
                                        if (isReducedMotion || !finalOffset.isFinite() || abs(finalOffset) < 0.5f) {
                                            swipeOffsetState.floatValue = 0f
                                            isSwipeEngaged = false
                                            swipeSettleJob[0] = null
                                        } else {
                                            swipeSettleJob[0] = swipeScope.launch {
                                                try {
                                                    animate(
                                                        initialValue = finalOffset,
                                                        targetValue = 0f,
                                                        animationSpec = ObsidianMotion.GestureSettlingSpring
                                                    ) { value, _ ->
                                                        swipeOffsetState.floatValue = value
                                                    }
                                                } finally {
                                                    // A newer drag cancels this job and owns the row state; only reset if still current.
                                                    if (swipeSettleJob[0] === coroutineContext[kotlinx.coroutines.Job]) {
                                                        swipeOffsetState.floatValue = 0f
                                                        isSwipeEngaged = false
                                                        swipeSettleJob[0] = null
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                    } else {
                        Modifier
                    }
                )
                .background(cardBase, SongCardShape)
                .border(0.75.dp, cardBorderColor, SongCardShape)
                .then(clickModifier)
                .padding(horizontal = DesignTokens.Spacing.sm, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(
                visible = isPlaying,
                enter = if (isReducedMotion) EnterTransition.None else fadeIn(tween(160)) + expandHorizontally(tween(180)),
                exit = if (isReducedMotion) ExitTransition.None else fadeOut(tween(110)) + shrinkHorizontally(tween(140))
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = DesignTokens.Spacing.sm)
                        .width(3.dp)
                        .height(34.dp)
                        .clip(ObsidianShapes.Dp4)
                        .background(appColors.primary)
                )
            }

            SongCardArtworkThumbnail(
                track = track,
                hasArtwork = hasArtwork,
                allowRgb565 = allowRgb565,
                artworkBgColor = artworkBgColor,
                rimBorderColor = rimBorderColor
            )

            Spacer(modifier = Modifier.width(DesignTokens.Spacing.md))

            val artistAlbumText = remember(track.id, track.artist, track.album) {
                if (track.album.isNotBlank() && track.album != "Unknown Album") {
                    "${track.artist} • ${track.album}"
                } else {
                    track.artist
                }
            }
            val specText = remember(track.id, track.durationSeconds, track.format, track.sampleRate, track.bitDepth) {
                buildString(32) {
                    append(formatSecToTime(track.durationSeconds))
                    val fmt = track.format.ifBlank { "flac" }.uppercase(Locale.ROOT)
                    append(" • ")
                    append(fmt)
                    val sr = if (track.sampleRate.isNotBlank()) track.sampleRate else "44.1 kHz"
                    append(" • ")
                    append(sr)
                    if (track.bitDepth.isNotBlank()) {
                        append(" • ")
                        append(track.bitDepth)
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = DesignTokens.Type.headline,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = artistAlbumText,
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = appColors.textMuted,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))

                    Text(
                        text = specText,
                        color = appColors.textMuted,
                        fontSize = DesignTokens.Type.caption,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            if (inSelectionMode) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "Selected" else "Select",
                        tint = if (isSelected) appColors.primary else appColors.textMuted,
                        modifier = Modifier.size(24.dp)
                    )
                }
            } else {
                val latestOnToggleFavorite by rememberUpdatedState(onToggleFavorite)
                val latestOnOptionsClicked by rememberUpdatedState(onOptionsClicked)
                val onFavoriteClick = remember(track.id) { { latestOnToggleFavorite(latestTrack) } }
                val onMoreOptionsClick = remember(track.id) { { latestOnOptionsClicked(latestTrack) } }

                IconButton(
                    onClick = onFavoriteClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (track.isFavorite) appColors.primary else appColors.textMuted,
                        modifier = Modifier.size(21.dp)
                    )
                }

                // Anchored popup: DropdownMenu positions against this Box, i.e. the 3-dot button.
                Box {
                    IconButton(
                        onClick = onMoreOptionsClick,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Options",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    optionsMenu?.invoke()
                }
            }
        }
    }
}

/**
 * Isolated artwork thumbnail leaf so thumbnail state never recomposes the surrounding
 * [ObsidianSongCard] row. Thumbnails load immediately during flings; Coil's memory/disk
 * cache and bounded size keep fast-scroll work cheap.
 */
@Composable
private fun SongCardArtworkThumbnail(
    track: DownloadedTrack,
    hasArtwork: Boolean,
    allowRgb565: Boolean,
    artworkBgColor: Color,
    rimBorderColor: Color
) {
    if (!hasArtwork) {
        TrackArtworkPlaceholder(
            modifier = Modifier.size(52.dp),
            cornerRadius = DesignTokens.Radius.chip,
            iconSize = 22.dp
        )
        return
    }
    val context = LocalContext.current
    val memKey = remember(track.id, track.albumArtUrl, track.localFilePath) {
        "thumb_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
    }
    val imageLoader = remember(context) { Coil.imageLoader(context) }
    var artLoaded by remember(memKey) {
        mutableStateOf(imageLoader.memoryCache?.get(MemoryCache.Key(memKey)) != null)
    }
    var artFailed by remember(memKey) {
        mutableStateOf(false)
    }
    Box(
        modifier = Modifier
            .size(52.dp)
            .graphicsLayer {
                shape = SongCardArtShape
                clip = true
            }
            .background(artworkBgColor)
            .border(0.75.dp, rimBorderColor, SongCardArtShape),
        contentAlignment = Alignment.Center
    ) {
        if (artFailed || !artLoaded) {
            TrackArtworkPlaceholder(
                modifier = Modifier.fillMaxSize(),
                cornerRadius = DesignTokens.Radius.chip,
                iconSize = 22.dp
            )
        }
        if (!artFailed) {
            val imageModel = remember(track.id, track.albumArtUrl, track.localFilePath, memKey, allowRgb565) {
                ImageRequest.Builder(context)
                    .data(track)
                    .memoryCacheKey(memKey)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .size(128)
                    .precision(Precision.INEXACT)
                    .allowRgb565(allowRgb565)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = imageModel,
                onSuccess = {
                    artLoaded = true
                    artFailed = false
                },
                onError = {
                    artFailed = true
                    artLoaded = false
                },
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
internal fun BatchActionDockItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(BatchDockItemShape)
            .pressSpring(scaleDown = 0.97f, shape = BatchDockItemShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Spacing.xs, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) accentColor else appColors.textMuted.copy(alpha = 0.45f),
            modifier = Modifier.size(19.dp)
        )
        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
        Text(
            text = label,
            color = if (enabled) appColors.textPrimary else appColors.textMuted.copy(alpha = 0.45f),
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

