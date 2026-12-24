package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlin.math.roundToInt

private val ObsidianHeaderArtShape = ObsidianShapes.Dp12
private val ObsidianPillShape = ObsidianShapes.Dp23

@Composable
internal fun InlineQueueCompactNowPlayingHeader(
    currentTrack: DownloadedTrack,
    isPlaying: Boolean,
    accentColor: Color,
    isQueueScrollingProvider: () -> Boolean,
    showHeaderMenu: Boolean,
    onShowHeaderMenuChange: (Boolean) -> Unit,
    onHeaderArtworkClick: () -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onOpenAudioMixDialog: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onShareTrack: ((DownloadedTrack) -> Unit)? = null,
    onAddSongsClick: (() -> Unit)?,
    onCloseInlineQueue: (() -> Unit)?
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val perfBudget = DevicePerformanceManager.currentBudget
    val playbackArtRevision by ArtworkAvailabilityCache.playbackArtworkRevision.collectAsStateWithLifecycle()

    val headerArtBorderColor = remember(colorScheme.outlineVariant) {
        colorScheme.outlineVariant.copy(alpha = 0.35f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = DesignTokens.Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .graphicsLayer {
                    shape = ObsidianHeaderArtShape
                    clip = true
                }
                .background(colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                .border(0.75.dp, headerArtBorderColor, ObsidianHeaderArtShape)
                .pressSpring(scaleDown = 0.92f, shape = ObsidianHeaderArtShape)
                .clickable {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    onHeaderArtworkClick()
                }
                .testTag("obsidian_queue_header_artwork"),
            contentAlignment = Alignment.Center
        ) {
            val hasHeaderArt = remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, playbackArtRevision) {
                hasRealArtwork(currentTrack)
            }
            var headerArtFailed by remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, playbackArtRevision) {
                mutableStateOf(false)
            }
            if (hasHeaderArt && !headerArtFailed) {
                AsyncImage(
                    model = remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, perfBudget.allowRgb565, playbackArtRevision) {
                        ImageRequest.Builder(context)
                            .data(currentTrack)
                            .memoryCacheKey("mini_art_${currentTrack.id}_${currentTrack.albumArtUrl.hashCode()}")
                            .size(192)
                            .precision(Precision.INEXACT)
                            .allowRgb565(perfBudget.allowRgb565)
                            .crossfade(false)
                            .build()
                    },
                    onSuccess = { headerArtFailed = false },
                    onError = { headerArtFailed = true },
                    contentDescription = "Return to Artwork View",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                TrackArtworkPlaceholder(
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 12.dp
                )
            }
        }

        Spacer(modifier = Modifier.width(DesignTokens.Spacing.md))

        Column(
            modifier = Modifier
                .weight(1f)
                .clickable {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    onHeaderArtworkClick()
                }
        ) {
            QueueHeaderTitleMarqueeLeaf(
                title = currentTrack.title,
                isPlaying = isPlaying,
                isScrollingProvider = isQueueScrollingProvider
            )
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
            Text(
                text = currentTrack.artist,
                color = appColors.textSecondary,
                fontSize = DesignTokens.Type.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))

        val favScaleState = animateFloatAsState(
            targetValue = if (currentTrack.isFavorite) 1.08f else 1f,
            animationSpec = ObsidianMotion.HeroSwitchSpring,
            label = "fav_star_scale"
        )
        val favBorderColor = remember(currentTrack.isFavorite, accentColor, colorScheme.outlineVariant) {
            if (currentTrack.isFavorite) accentColor.copy(alpha = 0.30f) else colorScheme.outlineVariant.copy(alpha = 0.35f)
        }
        Surface(
            shape = CircleShape,
            color = if (currentTrack.isFavorite) accentColor.copy(alpha = 0.16f) else colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(0.75.dp, favBorderColor),
            modifier = Modifier
                .size(48.dp)
                .graphicsLayer {
                    val s = favScaleState.value
                    scaleX = s
                    scaleY = s
                    shape = CircleShape
                    clip = true
                }
                .clickable {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    onToggleFavorite(currentTrack)
                }
                .testTag("obsidian_queue_fav_btn")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (currentTrack.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Favorite",
                    tint = if (currentTrack.isFavorite) appColors.goldAccent else colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Box {
            val moreBorderColor = remember(colorScheme.outlineVariant) {
                colorScheme.outlineVariant.copy(alpha = 0.35f)
            }
            Surface(
                shape = CircleShape,
                color = colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                border = BorderStroke(0.75.dp, moreBorderColor),
                modifier = Modifier
                    .size(48.dp)
                    .graphicsLayer {
                        shape = CircleShape
                        clip = true
                    }
                    .clickable {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onShowHeaderMenuChange(true)
                    }
                    .testTag("obsidian_queue_more_btn")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "More Options",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (showHeaderMenu) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { onShowHeaderMenuChange(false) },
                    // One menu surface language across the app.
                    shape = ObsidianShapes.Dp14,
                    containerColor = colorScheme.surfaceContainerHigh
                        .copy(alpha = DesignTokens.Alpha.glassStrong),
                    tonalElevation = 0.dp,
                    shadowElevation = 8.dp
                ) {
                    DropdownMenuItem(
                        text = { Text("AudioMix Crossfade Settings", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = null, tint = accentColor) },
                        onClick = {
                            onShowHeaderMenuChange(false)
                            onOpenAudioMixDialog()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Share Song", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, tint = accentColor) },
                        onClick = {
                            onShowHeaderMenuChange(false)
                            if (onShareTrack != null) {
                                onShareTrack(currentTrack)
                            } else {
                                com.anuj.obsidian.util.TrackShareHelper.shareTrack(context, currentTrack)
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Track Info & Tags", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, tint = appColors.textSecondary) },
                        onClick = {
                            onShowHeaderMenuChange(false)
                            onOpenTagInspector(currentTrack)
                        }
                    )
                    if (onAddSongsClick != null) {
                        DropdownMenuItem(
                            text = { Text("Add Songs to Queue", color = appColors.textPrimary) },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, tint = accentColor) },
                            onClick = {
                                onShowHeaderMenuChange(false)
                                onAddSongsClick()
                            }
                        )
                    }
                }
            }
        }

        if (onCloseInlineQueue != null) {
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = CircleShape,
                color = accentColor.copy(alpha = 0.16f),
                border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
                modifier = Modifier
                    .size(48.dp)
                    .graphicsLayer {
                        shape = CircleShape
                        clip = true
                    }
                    .clickable {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onCloseInlineQueue()
                    }
                    .testTag("full_player_queue_btn")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Close Inline Queue",
                        tint = accentColor,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun ObsidianFourPillControlStrip(
    isAudioMixEnabled: Boolean,
    audioMixDurationSec: Float,
    isShuffle: Boolean,
    autoplayMode: AutoplayMode,
    accentColor: Color,
    onToggleAudioMix: (Boolean, Float) -> Unit,
    onOpenAudioMixDialog: () -> Unit,
    onToggleShuffle: () -> Unit,
    onLongClickShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleInfinityAutoplay: () -> Unit
) {
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ObsidianHeroSwitchPill(
            isSelected = isAudioMixEnabled,
            icon = Icons.Default.GraphicEq,
            label = "AudioMix",
            badgeText = null,
            accentColor = accentColor,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                val nextState = !isAudioMixEnabled
                val dur = if (audioMixDurationSec <= 0.5f) 6f else audioMixDurationSec
                onToggleAudioMix(nextState, dur)
            },
            onLongClick = {
                haptic.safePerform(HapticFeedbackType.LongPress)
                onOpenAudioMixDialog()
            },
            modifier = Modifier
                .weight(1.32f)
                .testTag("obsidian_pill_audiomix")
        )

        ObsidianHeroSwitchPill(
            isSelected = isShuffle,
            icon = Icons.Default.Shuffle,
            label = null,
            badgeText = null,
            accentColor = accentColor,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                onToggleShuffle()
            },
            onLongClick = {
                haptic.safePerform(HapticFeedbackType.LongPress)
                onLongClickShuffle()
            },
            modifier = Modifier
                .weight(0.88f)
                .testTag("obsidian_pill_shuffle")
        )

        val isRepeatOn = autoplayMode == AutoplayMode.REPEAT_ALL || autoplayMode == AutoplayMode.REPEAT_ONE
        val isRepeatOne = autoplayMode == AutoplayMode.REPEAT_ONE
        ObsidianHeroSwitchPill(
            isSelected = isRepeatOn,
            icon = if (isRepeatOne) Icons.Default.RepeatOne else Icons.Default.Repeat,
            label = null,
            badgeText = if (isRepeatOne) "1" else null,
            accentColor = accentColor,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                onCycleRepeat()
            },
            onLongClick = {
                haptic.safePerform(HapticFeedbackType.LongPress)
                onCycleRepeat()
            },
            modifier = Modifier
                .weight(0.88f)
                .testTag("obsidian_pill_repeat")
        )

        val isInfinityOn = autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY
        ObsidianHeroSwitchPill(
            isSelected = isInfinityOn,
            icon = Icons.Default.AllInclusive,
            label = null,
            badgeText = null,
            accentColor = accentColor,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                onToggleInfinityAutoplay()
            },
            onLongClick = {
                haptic.safePerform(HapticFeedbackType.LongPress)
                onToggleInfinityAutoplay()
            },
            modifier = Modifier
                .weight(0.88f)
                .testTag("obsidian_pill_infinity")
        )
    }
}

@Composable
internal fun InlineQueueSectionHeader(
    title: String,
    count: Int,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = DesignTokens.Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(13.dp)
                .background(accentColor, ObsidianShapes.Dp4)
        )
        Text(
            text = title,
            color = appColors.textPrimary,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = DesignTokens.Type.body,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = count.toString(),
            color = appColors.textMuted,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
internal fun InlineQueueContinueHeader(
    isShuffle: Boolean,
    autoplayMode: AutoplayMode,
    shuffleModeLabel: String?,
    totalRemainingCount: Int,
    estimatedFinishTime: String?,
    estimatedFinishTimeState: State<String?>?,
    accentColor: Color,
    isSelectionMode: Boolean = false,
    onToggleSelectionMode: (() -> Unit)? = null,
    onReshuffleClick: (() -> Unit)?,
    onAddSongsClick: (() -> Unit)?,
    onClearAll: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = DesignTokens.Spacing.sm, top = DesignTokens.Spacing.sm, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (isShuffle) "Shuffled Queue" else "Continue Playing",
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = DesignTokens.Type.headline,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val cleanShuffleLabel = shuffleModeLabel?.takeIf { it.isNotBlank() } ?: "All Songs"
                val modeChipText = when {
                    isShuffle && autoplayMode == AutoplayMode.REPEAT_ONE -> "$cleanShuffleLabel • Repeat 1"
                    isShuffle && autoplayMode == AutoplayMode.REPEAT_ALL -> "$cleanShuffleLabel • Repeat All"
                    isShuffle && autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY -> "$cleanShuffleLabel • ∞"
                    isShuffle -> cleanShuffleLabel
                    autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY -> "∞ Autoplay"
                    autoplayMode == AutoplayMode.REPEAT_ONE -> "Repeat 1"
                    autoplayMode == AutoplayMode.REPEAT_ALL -> "Repeat All"
                    else -> null
                }
                if (modeChipText != null) {
                    Surface(
                        shape = ObsidianShapes.Dp8,
                        color = accentColor.copy(alpha = 0.16f),
                        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f))
                    ) {
                        Text(
                            text = modeChipText,
                            color = accentColor,
                            fontSize = DesignTokens.Type.micro,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = DesignTokens.Spacing.xxs)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
            InlineQueueSubtitleLeaf(
                isShuffle = isShuffle,
                autoplayMode = autoplayMode,
                totalRemainingCount = totalRemainingCount,
                estimatedFinishTime = estimatedFinishTime,
                estimatedFinishTimeState = estimatedFinishTimeState
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (isShuffle && onReshuffleClick != null && totalRemainingCount > 1) {
                TextButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onReshuffleClick()
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = DesignTokens.Spacing.xs),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 40.dp, minHeight = 48.dp)
                        .testTag("obsidian_queue_reshuffle_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = "Reshuffle Queue",
                        tint = accentColor,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "Mix",
                        color = accentColor,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (onAddSongsClick != null) {
                TextButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onAddSongsClick()
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = DesignTokens.Spacing.xs),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 40.dp, minHeight = 48.dp)
                        .testTag("obsidian_queue_add_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Add Songs",
                        tint = appColors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "Add",
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (totalRemainingCount > 0 && onToggleSelectionMode != null) {
                IconButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onToggleSelectionMode()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("obsidian_queue_select_mode_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Checklist,
                        contentDescription = if (isSelectionMode) "Exit queue selection" else "Select songs in queue",
                        tint = if (isSelectionMode) accentColor else appColors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (totalRemainingCount > 0) {
                TextButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.LongPress)
                        onClearAll()
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = DesignTokens.Spacing.xs),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 40.dp, minHeight = 48.dp)
                        .testTag("obsidian_queue_clear_btn")
                ) {
                    Text(
                        text = "Clear",
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
internal fun InlineQueueSubtitleLeaf(
    isShuffle: Boolean,
    autoplayMode: AutoplayMode,
    totalRemainingCount: Int,
    estimatedFinishTime: String?,
    estimatedFinishTimeState: State<String?>?
) {
    val resolvedFinishTime = estimatedFinishTimeState?.value ?: estimatedFinishTime
    val finishSuffix = if (!resolvedFinishTime.isNullOrBlank()) " • $resolvedFinishTime" else ""
    val subtitleText = when {
        isShuffle && autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY && totalRemainingCount > 0 ->
            "$totalRemainingCount songs$finishSuffix • ∞ Autoplay"
        isShuffle && totalRemainingCount > 0 ->
            "$totalRemainingCount upcoming songs$finishSuffix"
        autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY && totalRemainingCount > 0 ->
            "$totalRemainingCount songs$finishSuffix • ∞ Similar"
        autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY ->
            "Autoplaying similar music"
        autoplayMode == AutoplayMode.REPEAT_ONE ->
            "Repeating current track"
        autoplayMode == AutoplayMode.REPEAT_ALL && totalRemainingCount > 0 ->
            "$totalRemainingCount songs$finishSuffix • Looping"
        else ->
            "$totalRemainingCount songs$finishSuffix"
    }
    Text(
        text = subtitleText,
        color = ObsidianTheme.colors.textSecondary,
        fontSize = DesignTokens.Type.caption,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun InlineQueueUndoBanner(
    queueUndoLabel: String?,
    accentColor: Color,
    onUndoQueueAction: (() -> Unit)?,
    onDismissQueueUndo: (() -> Unit)?
) {
    val haptic = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()
    AnimatedVisibility(
        visible = !queueUndoLabel.isNullOrBlank() && onUndoQueueAction != null,
        enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else MotionSpec.ExpandPanelEnter,
        exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else MotionSpec.ExpandPanelExit
    ) {
        Surface(
            shape = ObsidianShapes.Dp14,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(
                0.75.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = DesignTokens.Spacing.xs)
                .testTag("inline_queue_undo_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = DesignTokens.Spacing.md, end = 6.dp, top = DesignTokens.Spacing.xs, bottom = DesignTokens.Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = queueUndoLabel.orEmpty(),
                    color = appColors.textPrimary,
                    fontSize = DesignTokens.Type.body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onUndoQueueAction?.invoke()
                    },
                    modifier = Modifier.testTag("inline_queue_undo_btn")
                ) {
                    Text(
                        text = "Undo",
                        color = accentColor,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                if (onDismissQueueUndo != null) {
                    IconButton(
                        onClick = onDismissQueueUndo,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss Undo",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Material 3 Hero Switch Pill for the inline queue control strip.
 * Uses tonal surface fills and crisp M3 outline stroke without frosted glass gradients.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ObsidianHeroSwitchPill(
    isSelected: Boolean,
    icon: ImageVector,
    label: String?,
    badgeText: String?,
    accentColor: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val pillScaleState = animateFloatAsState(
        targetValue = if (isSelected) 1.02f else 1.0f,
        animationSpec = ObsidianMotion.HeroSwitchSpring,
        label = "obsidian_pill_scale"
    )
    val selectedContainer = remember(colorScheme.surfaceContainerHigh, accentColor) {
        lerp(colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong), accentColor, 0.16f)
    }
    val unselectedContainer = remember(colorScheme.surfaceContainerHigh) {
        colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
    }
    val containerColorState = animateColorAsState(
        targetValue = if (isSelected) selectedContainer else unselectedContainer,
        animationSpec = MotionSpec.SpringColor,
        label = "obsidian_pill_bg"
    )
    val selectedBorder = remember(accentColor) { accentColor.copy(alpha = 0.30f) }
    val unselectedBorder = remember(colorScheme.outlineVariant) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
    val borderColorState = animateColorAsState(
        targetValue = if (isSelected) selectedBorder else unselectedBorder,
        animationSpec = MotionSpec.SpringColor,
        label = "obsidian_pill_border"
    )
    val contentTintState = animateColorAsState(
        targetValue = if (isSelected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
        animationSpec = MotionSpec.SpringColor,
        label = "obsidian_pill_tint"
    )
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)

    Row(
        modifier = modifier
            .height(48.dp)
            .pressSpring(scaleDown = 0.94f, shape = ObsidianPillShape)
            .graphicsLayer {
                val s = pillScaleState.value
                scaleX = s
                scaleY = s
                shape = ObsidianPillShape
                clip = true
            }
            .drawWithCache {
                val outline = ObsidianPillShape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = 0.75.dp.toPx())
                onDrawBehind {
                    drawOutline(outline = outline, color = containerColorState.value)
                    drawOutline(outline = outline, color = borderColorState.value, style = stroke)
                }
            }
            // Long-press opens a dialog/sheet: fire it on RELEASE, not at the timeout.
            // combinedClickable's onLongClick fires while the finger is still down, the
            // dialog window opens mid-gesture, and the finger-up then lands as an
            // outside-tap dismiss (AudioMix config "never opens"). detectTapGestures
            // suppresses onTap once long-press fires; onRelease delivers the long action.
            .pointerInput(Unit) {
                var longPressPending = false
                detectTapGestures(
                    onPress = {
                        longPressPending = false
                        val released = try {
                            awaitRelease()
                            true
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            false
                        }
                        if (released && longPressPending) {
                            longPressPending = false
                            currentOnLongClick()
                        }
                    },
                    onLongPress = { longPressPending = true },
                    onTap = { currentOnClick() }
                )
            }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        HeroSwitchPillContentLeaf(
            icon = icon,
            label = label,
            badgeText = badgeText,
            isSelected = isSelected,
            tintState = contentTintState
        )
    }
}

@Composable
private fun HeroSwitchPillContentLeaf(
    icon: ImageVector,
    label: String?,
    badgeText: String?,
    isSelected: Boolean,
    tintState: State<Color>
) {
    val contentTint = tintState.value
    Icon(
        imageVector = icon,
        contentDescription = label ?: "Toggle Control",
        tint = contentTint,
        modifier = Modifier.size(20.dp)
    )

    if (!label.isNullOrBlank()) {
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = contentTint,
            fontSize = DesignTokens.Type.body,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    if (!badgeText.isNullOrBlank()) {
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = badgeText,
            color = contentTint,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
fun ObsidianAudioMixDialog(
    enabled: Boolean,
    durationSec: Float,
    accentColor: Color,
    onUpdate: (Boolean, Float) -> Unit,
    onDismiss: () -> Unit
) {
    var localEnabled by remember(enabled) { mutableStateOf(enabled) }
    var localDuration by remember(durationSec) { mutableFloatStateOf(durationSec.coerceIn(1f, 12f)) }
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        shape = ObsidianShapes.Dp22,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "Auvelis AudioMix",
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = DesignTokens.Type.display,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)) {
                Text(
                    text = "Dual-Deck beat-aware crossfade and ReplayGain loudness matching between songs.",
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Enable AudioMix",
                        color = appColors.textPrimary,
                        fontSize = DesignTokens.Type.headline,
                        fontWeight = FontWeight.SemiBold
                    )
                    ObsidianSwitch(
                        checked = localEnabled,
                        onCheckedChange = {
                            localEnabled = it
                            onUpdate(it, localDuration)
                        },
                        activeColor = accentColor,
                        uncheckedTrackColor = colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                }

                val safeDuration = if (localDuration.isFinite()) localDuration.coerceIn(1f, 12f) else 6f
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Mix Transition Window",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.body
                        )
                        Text(
                            text = "${safeDuration.roundToInt()}s",
                            color = accentColor,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = DesignTokens.Type.body,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = safeDuration,
                        onValueChange = {
                            localDuration = it
                            onUpdate(localEnabled, it)
                        },
                        valueRange = 1f..12f,
                        steps = 10,
                        enabled = localEnabled,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor
                        )
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = appColors.onPrimary
                ),
                shape = ObsidianShapes.Dp12
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QueueHeaderTitleMarqueeLeaf(
    title: String,
    isPlaying: Boolean,
    isScrollingProvider: () -> Boolean
) {
    val isScrolling by remember(isScrollingProvider) {
        derivedStateOf { isScrollingProvider() }
    }
    Text(
        text = title,
        color = ObsidianTheme.colors.textPrimary,
        fontFamily = ObsidianTheme.displayFont,
        fontSize = DesignTokens.Type.headline,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = if (isPlaying && !isScrolling) {
            Modifier.basicMarquee(iterations = Int.MAX_VALUE)
        } else {
            Modifier
        }
    )
}
