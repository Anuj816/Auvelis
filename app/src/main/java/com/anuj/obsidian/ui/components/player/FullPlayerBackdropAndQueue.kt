package com.anuj.obsidian.ui.components.player

import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.components.FullPlayerOverlaysHost
import com.anuj.obsidian.ui.components.ObsidianInlineQueueView
import com.anuj.obsidian.ui.player.QueueSessionHelper
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.AppThemePalette
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive

/**
 * Stable snapshot-backed queue state container so queue mutations never invalidate
 * ArtworkCarousel, WaveformSeekbar, or FullPlayerTransportBar when the inline queue is closed.
 */
@Stable
internal class FullPlayerQueueStateHolder(
    initialQueue: List<QueueEntry>,
    initialUpcoming: List<QueueEntry>
) {
    var queueEntries by mutableStateOf(initialQueue)
    var upcomingEntries by mutableStateOf(initialUpcoming)
}

@Immutable
internal data class FullPlayerSettingsSlice(
    val dynamicCanvasEnabled: Boolean,
    val dynamicCanvasPreset: String,
    val dynamicCanvasAlpha: Float,
    val visualizerBackgroundMode: String,
    val lastVisualizerPresetId: Int,
    val backgroundVisualizerEnabled: Boolean,
    val visualizerAlpha: Float,
    val visualizerColorMode: String,
    val visualizerCycleMode: String,
    val visualizerMasterEnabled: Boolean,
    val visualizerAboveChrome: Boolean,
    val visualizerPerformanceMode: String,
    val visualizerFpsLimit: Int,
    val playerControlsFadeEnabled: Boolean,
    val playerControlsFadeOpacity: Float
)

@Composable
internal fun FullPlayerOverlaysSlot(
    track: DownloadedTrack,
    appColors: AppThemePalette,
    dynamicPrimaryColor: Color,
    dynamicSecondaryColor: Color,
    dynamicBackgroundColor: Color,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: ShuffleMode,
    visualizerPresetId: Int,
    backgroundVisualizer: Boolean,
    visualizerAlpha: Float,
    visualizerCycleMode: String,
    visualizerColorMode: String,
    isCanvasEnabled: Boolean,
    canvasPreset: String,
    canvasAlpha: Float,
    queueStateHolder: FullPlayerQueueStateHolder,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    showSpeedSheet: Boolean,
    showSleepTimerSheet: Boolean,
    showShuffleSheet: Boolean,
    showVisualizerSheet: Boolean,
    showCanvasSheet: Boolean,
    showDspSheet: Boolean,
    showVolumeDialog: Boolean,
    showTrimmerSheet: Boolean,
    showUsbDacDialog: Boolean,
    showDlnaCastSheet: Boolean,
    showSonicDossierSheet: Boolean,
    showPartyLinkSheet: Boolean,
    showMasteringStudioSheet: Boolean,
    showBookmarksDialog: Boolean,
    onDismissSpeedSheet: () -> Unit,
    onDismissSleepTimerSheet: () -> Unit,
    onDismissShuffleSheet: () -> Unit,
    onDismissVisualizerSheet: () -> Unit,
    onDismissCanvasSheet: () -> Unit,
    onDismissDspSheet: () -> Unit,
    onDismissVolumeDialog: () -> Unit,
    onDismissTrimmerSheet: () -> Unit,
    onDismissUsbDacDialog: () -> Unit,
    onDismissDlnaCastSheet: () -> Unit,
    onDismissSonicDossierSheet: () -> Unit,
    onDismissPartyLinkSheet: () -> Unit,
    onDismissMasteringStudioSheet: () -> Unit,
    onDismissBookmarksDialog: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onCancelSleepTimer: () -> Unit,
    onSelectShuffleMode: (AdvancedShuffleMode) -> Unit,
    onSelectSmartShuffleMode: (ShuffleMode) -> Unit,
    onSelectVisualizerPreset: (Int) -> Unit,
    onToggleBackgroundVisualizer: (Boolean) -> Unit,
    onVisualizerAlphaChanged: (Float) -> Unit,
    onVisualizerCycleModeChanged: (String) -> Unit,
    onVisualizerColorModeChanged: (String) -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onToggleCanvasEnabled: (Boolean) -> Unit,
    onSelectCanvasPreset: (String) -> Unit,
    onCanvasAlphaChanged: (Float) -> Unit,
    onCommitUpcomingOrder: (List<QueueEntry>) -> Unit,
    onPlayUpcomingTrack: (DownloadedTrack) -> Unit,
    onAddBookmark: () -> Unit,
    onJumpToBookmark: (TrackBookmarkEntity) -> Unit,
    onDeleteBookmark: (TrackBookmarkEntity) -> Unit
) {
    val anyOverlayOpen = showSpeedSheet || showSleepTimerSheet || showShuffleSheet ||
        showVisualizerSheet || showCanvasSheet || showDspSheet || showVolumeDialog ||
        showTrimmerSheet || showUsbDacDialog || showDlnaCastSheet || showSonicDossierSheet ||
        showPartyLinkSheet || showMasteringStudioSheet || showBookmarksDialog
    if (!anyOverlayOpen) return

    // Only subscribe to bookmark rows while the bookmark sheet is actually open
    val trackBookmarks by if (showBookmarksDialog) {
        bookmarksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    } else {
        remember { mutableStateOf(emptyList()) }
    }
    // Only subscribe to queue snapshots when a sheet that consumes queue data is open
    val needsQueueData = showSonicDossierSheet || showMasteringStudioSheet
    val activeQueueEntries = if (needsQueueData) queueStateHolder.queueEntries else emptyList()
    val activeUpcomingEntries = if (needsQueueData) queueStateHolder.upcomingEntries else emptyList()

    FullPlayerOverlaysHost(
        track = track,
        appColors = appColors,
        dynamicPrimaryColor = dynamicPrimaryColor,
        dynamicSecondaryColor = dynamicSecondaryColor,
        dynamicBackgroundColor = dynamicBackgroundColor,
        speed = speed,
        pitch = pitch,
        sleepTimerMinutes = sleepTimerMinutes,
        shuffleMode = shuffleMode,
        smartShuffleMode = smartShuffleMode,
        visualizerPresetId = visualizerPresetId,
        backgroundVisualizer = backgroundVisualizer,
        visualizerAlpha = visualizerAlpha,
        visualizerCycleMode = visualizerCycleMode,
        visualizerColorMode = visualizerColorMode,
        isCanvasEnabled = isCanvasEnabled,
        canvasPreset = canvasPreset,
        canvasAlpha = canvasAlpha,
        queueEntries = activeQueueEntries,
        upcomingEntries = activeUpcomingEntries,
        trackBookmarks = trackBookmarks,
        showSpeedSheet = showSpeedSheet,
        showSleepTimerSheet = showSleepTimerSheet,
        showShuffleSheet = showShuffleSheet,
        showVisualizerSheet = showVisualizerSheet,
        showCanvasSheet = showCanvasSheet,
        showDspSheet = showDspSheet,
        showVolumeDialog = showVolumeDialog,
        showTrimmerSheet = showTrimmerSheet,
        showUsbDacDialog = showUsbDacDialog,
        showDlnaCastSheet = showDlnaCastSheet,
        showSonicDossierSheet = showSonicDossierSheet,
        showPartyLinkSheet = showPartyLinkSheet,
        showMasteringStudioSheet = showMasteringStudioSheet,
        showBookmarksDialog = showBookmarksDialog,
        onDismissSpeedSheet = onDismissSpeedSheet,
        onDismissSleepTimerSheet = onDismissSleepTimerSheet,
        onDismissShuffleSheet = onDismissShuffleSheet,
        onDismissVisualizerSheet = onDismissVisualizerSheet,
        onDismissCanvasSheet = onDismissCanvasSheet,
        onDismissDspSheet = onDismissDspSheet,
        onDismissVolumeDialog = onDismissVolumeDialog,
        onDismissTrimmerSheet = onDismissTrimmerSheet,
        onDismissUsbDacDialog = onDismissUsbDacDialog,
        onDismissDlnaCastSheet = onDismissDlnaCastSheet,
        onDismissSonicDossierSheet = onDismissSonicDossierSheet,
        onDismissPartyLinkSheet = onDismissPartyLinkSheet,
        onDismissMasteringStudioSheet = onDismissMasteringStudioSheet,
        onDismissBookmarksDialog = onDismissBookmarksDialog,
        onSpeedChange = onSpeedChange,
        onPitchChange = onPitchChange,
        onSetSleepTimer = onSetSleepTimer,
        onCancelSleepTimer = onCancelSleepTimer,
        onSelectShuffleMode = onSelectShuffleMode,
        onSelectSmartShuffleMode = onSelectSmartShuffleMode,
        onSelectVisualizerPreset = onSelectVisualizerPreset,
        onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
        onVisualizerAlphaChanged = onVisualizerAlphaChanged,
        onVisualizerCycleModeChanged = onVisualizerCycleModeChanged,
        onVisualizerColorModeChanged = onVisualizerColorModeChanged,
        onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
        onToggleCanvasEnabled = onToggleCanvasEnabled,
        onSelectCanvasPreset = onSelectCanvasPreset,
        onCanvasAlphaChanged = onCanvasAlphaChanged,
        onCommitUpcomingOrder = onCommitUpcomingOrder,
        onPlayUpcomingTrack = onPlayUpcomingTrack,
        onAddBookmark = onAddBookmark,
        onJumpToBookmark = onJumpToBookmark,
        onDeleteBookmark = onDeleteBookmark
    )
}

@Composable
internal fun FullPlayerInlineQueueStage(
    track: DownloadedTrack,
    isPlaying: Boolean,
    speed: Float,
    currentPositionFlow: StateFlow<Float>,
    queueStateHolder: FullPlayerQueueStateHolder,
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: ShuffleMode,
    autoplayMode: AutoplayMode,
    isAudioMixEnabled: Boolean,
    audioMixDurationSec: Float,
    dynamicPrimaryColor: Color,
    isSheet: Boolean,
    queueUndoLabel: String?,
    onCloseInlineQueue: () -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onToggleAudioMix: (Boolean, Float) -> Unit,
    onToggleShuffle: () -> Unit,
    onOpenShuffleSheet: () -> Unit,
    onSelectAutoplayMode: (AutoplayMode) -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onPlayUpcomingTrack: (DownloadedTrack) -> Unit,
    onMoveQueueTrack: (Int, Int) -> Unit,
    onReorderUpcomingTrack: (Int, Int) -> Unit,
    onCommitQueueOrder: (List<QueueEntry>) -> Unit,
    onCommitUpcomingOrder: (List<QueueEntry>) -> Unit,
    onRemoveQueueTrack: (Int) -> Unit,
    onRemoveQueueEntries: ((Set<String>) -> Unit)? = null,
    onClearAllQueue: () -> Unit,
    onReshuffleQueue: (() -> Unit)?,
    onUndoQueueAction: (() -> Unit)?,
    onDismissQueueUndo: (() -> Unit)?
) {
    val context = LocalContext.current
    val queueEntries = queueStateHolder.queueEntries
    val upcomingEntries = queueStateHolder.upcomingEntries
    val is24HourClock = remember(context) { DateFormat.is24HourFormat(context) }

    // Precompute aggregate queued + upcoming seconds once per queue mutation (O(N)),
    // so 15s clock ticks do O(1) arithmetic and only recompose InlineQueueSubtitleLeaf.
    val queuedAndUpcomingDurationSec = remember(queueEntries, upcomingEntries) {
        var totalSec = 0L
        for (i in queueEntries.indices) {
            totalSec += queueEntries[i].track.durationSeconds.coerceAtLeast(0)
        }
        for (i in upcomingEntries.indices) {
            totalSec += upcomingEntries[i].track.durationSeconds.coerceAtLeast(0)
        }
        totalSec
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val clockTickState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycleOwner, track.id, queuedAndUpcomingDurationSec, speed, isPlaying) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            clockTickState.longValue = System.currentTimeMillis()
            while (isActive) {
                delay(15_000L)
                clockTickState.longValue = System.currentTimeMillis()
            }
        }
    }

    val estimatedFinishTimeState: State<String?> = remember(
        track.id,
        track.durationSeconds,
        queuedAndUpcomingDurationSec,
        speed,
        is24HourClock,
        currentPositionFlow
    ) {
        derivedStateOf {
            val nowMs = clockTickState.longValue
            val posMs = (currentPositionFlow.value * 1000f).toLong().coerceAtLeast(0L)
            val currentRemainingMs = (track.durationSeconds.coerceAtLeast(0).toLong() * 1000L - posMs)
                .coerceAtLeast(0L)
            val totalMediaMs = currentRemainingMs + queuedAndUpcomingDurationSec * 1000L
            if (totalMediaMs <= 0L) {
                null
            } else {
                val safeSpeed = speed.coerceIn(0.25f, 3.0f)
                val remMs = (totalMediaMs.toDouble() / safeSpeed.toDouble()).toLong().coerceAtLeast(0L)
                QueueSessionHelper.formatFinishClockTime(
                    remainingMs = remMs,
                    nowEpochMs = nowMs,
                    is24Hour = is24HourClock
                ).ifBlank { null }
            }
        }
    }

    val inlineShuffleLabel = remember(smartShuffleMode, shuffleMode) {
        when (smartShuffleMode) {
            ShuffleMode.SMART_SHUFFLE -> "Smart Shuffle"
            ShuffleMode.SMART_MIX -> "Smart Mix"
            ShuffleMode.ENERGY_FLOW -> "Energy Flow"
            ShuffleMode.GENRE_TRANSITIONS -> "Genres"
            ShuffleMode.DISCOVERY -> "Discovery"
            ShuffleMode.RECENT_BIAS -> "Favorites"
            else -> when (shuffleMode) {
                AdvancedShuffleMode.SHUFFLE_CATEGORIES -> "Categories"
                AdvancedShuffleMode.SHUFFLE_TRACKS -> "Tracks"
                AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES -> "Smart Mix"
                else -> "All Songs"
            }
        }
    }
    val autoplayState by rememberUpdatedState(autoplayMode)
    val selectAutoplayState by rememberUpdatedState(onSelectAutoplayMode)
    val onCycleRepeatMemo = remember(context) {
        {
            val nextMode = when (autoplayState) {
                AutoplayMode.REPEAT_ALL -> AutoplayMode.REPEAT_ONE
                AutoplayMode.REPEAT_ONE -> AutoplayMode.STOP_AFTER_TRACK
                else -> AutoplayMode.REPEAT_ALL
            }
            selectAutoplayState(nextMode)
            val label = when (nextMode) {
                AutoplayMode.REPEAT_ALL -> "Repeat All"
                AutoplayMode.REPEAT_ONE -> "Repeat One"
                else -> "Repeat Off"
            }
            Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        }
    }
    val onToggleInfinityAutoplayMemo = remember(context) {
        {
            val nextMode = if (autoplayState == AutoplayMode.AUTOPLAY_LIBRARY) {
                AutoplayMode.STOP_AFTER_TRACK
            } else {
                AutoplayMode.AUTOPLAY_LIBRARY
            }
            selectAutoplayState(nextMode)
            val msg = if (nextMode == AutoplayMode.AUTOPLAY_LIBRARY) {
                "∞ Autoplay On • Playing similar songs"
            } else {
                "∞ Autoplay Off"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    ObsidianInlineQueueView(
        currentTrack = track,
        isPlaying = isPlaying,
        queueEntries = queueEntries,
        upcomingEntries = upcomingEntries,
        isShuffle = isShuffle,
        autoplayMode = autoplayMode,
        isAudioMixEnabled = isAudioMixEnabled,
        audioMixDurationSec = audioMixDurationSec,
        accentColor = dynamicPrimaryColor,
        showCompactHeader = true,
        onHeaderArtworkClick = onCloseInlineQueue,
        onToggleFavorite = onToggleFavorite,
        onOpenTagInspector = onOpenTagInspector,
        onToggleAudioMix = onToggleAudioMix,
        onToggleShuffle = onToggleShuffle,
        onLongClickShuffle = onOpenShuffleSheet,
        onCycleRepeat = onCycleRepeatMemo,
        onToggleInfinityAutoplay = onToggleInfinityAutoplayMemo,
        onPlayQueueIndex = onPlayQueueIndex,
        onPlayUpcomingTrack = onPlayUpcomingTrack,
        onMoveQueueTrack = onMoveQueueTrack,
        onReorderUpcomingTrack = onReorderUpcomingTrack,
        onCommitQueueOrder = onCommitQueueOrder,
        onCommitUpcomingOrder = onCommitUpcomingOrder,
        onRemoveQueueTrack = onRemoveQueueTrack,
        onRemoveQueueEntries = onRemoveQueueEntries,
        onClearAll = onClearAllQueue,
        onReshuffle = onReshuffleQueue,
        shuffleModeLabel = inlineShuffleLabel,
        estimatedFinishTime = null,
        estimatedFinishTimeState = estimatedFinishTimeState,
        queueUndoLabel = queueUndoLabel,
        onUndoQueueAction = onUndoQueueAction,
        onDismissQueueUndo = onDismissQueueUndo,
        onCloseInlineQueue = if (isSheet) onCloseInlineQueue else null,
        bottomContentPadding = 28.dp,
        modifier = Modifier.fillMaxSize()
    )
}

private val TopChromeScrim = Brush.verticalGradient(
    0.0f to Color.Black.copy(alpha = 0.32f),
    0.24f to Color.Transparent
)
private val BottomChromeScrim = Brush.verticalGradient(
    0.45f to Color.Transparent,
    1.0f to Color.Black.copy(alpha = 0.55f)
)

@Composable
internal fun FullPlayerAmbientBackdrop(
    isFixedMode: Boolean,
    artworkModel: Any?,
    targetPrimaryColor: Color,
    targetSecondaryColor: Color,
    backgroundColor: Color,
    isReducedMotion: Boolean
) {
    // Album art drives the backdrop instead of tinting chrome: dim the extracted
    // background enough that white text stays readable, then bloom primary/secondary over it.
    // Base shade recomputed only when the raw target changes (not per frame).
    val baseBackgroundTarget = remember(backgroundColor) {
        androidx.compose.ui.graphics.lerp(backgroundColor, Color.Black, 0.30f)
    }
    // One glide for the whole backdrop, matching the sheet palette tween.
    // (Inputs are the raw extracted targets; re-animating already-animated
    // colors double-filtered the motion and read as crawl/teleport.)
    val colorSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Player.ColorExtractTween
    val tonalTopColorState = androidx.compose.animation.animateColorAsState(
        targetValue = if (isFixedMode) {
            backgroundColor
        } else {
            androidx.compose.ui.graphics.lerp(baseBackgroundTarget, targetPrimaryColor, 0.38f)
        },
        animationSpec = colorSpec,
        label = "m3_player_ambient_top"
    )
    val tonalMidColorState = androidx.compose.animation.animateColorAsState(
        targetValue = if (isFixedMode) {
            backgroundColor
        } else {
            androidx.compose.ui.graphics.lerp(baseBackgroundTarget, targetSecondaryColor, 0.20f)
        },
        animationSpec = colorSpec,
        label = "m3_player_ambient_mid"
    )
    // Bottom of the gradient glides too (was drawn unanimated = the visible
    // teleport seam). Read only inside the draw block below.
    val baseBackgroundState = androidx.compose.animation.animateColorAsState(
        targetValue = baseBackgroundTarget,
        animationSpec = colorSpec,
        label = "m3_player_ambient_base"
    )

    // A 192px decode stretched across the screen reads as a smooth soft-focus backdrop while
    // keeping memory and decode cost low. RGB565 is disabled so dark gradients don't band.
    val context = LocalContext.current
    val artworkRequest = remember(artworkModel, context) {
        artworkModel?.let { model ->
            val cacheKey = (model as? DownloadedTrack)?.let { "ambient_art_${it.id}_192" }
                ?: "ambient_art_${model.hashCode()}_192"
            ImageRequest.Builder(context)
                .data(model)
                .memoryCacheKey(cacheKey)
                .size(192)
                .allowRgb565(false)
                .precision(coil.size.Precision.INEXACT)
                .build()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    var cachedTopColor = Color.Unspecified
                    var cachedMidColor = Color.Unspecified
                    var cachedBgColor = Color.Unspecified
                    var cachedBrush: Brush? = null
                    var cachedGlowColor = Color.Unspecified
                    var cachedGlowBrush: Brush? = null
                    onDrawBehind {
                        if (isFixedMode || size.height <= 1f) {
                            drawRect(color = backgroundColor, size = size)
                        } else {
                            val topColor = tonalTopColorState.value
                            val midColor = tonalMidColorState.value
                            val bgColor = baseBackgroundState.value
                            val existingBrush = cachedBrush
                            val brush = if (
                                existingBrush != null &&
                                topColor == cachedTopColor &&
                                midColor == cachedMidColor &&
                                bgColor == cachedBgColor
                            ) {
                                existingBrush
                            } else {
                                Brush.verticalGradient(
                                    0.0f to topColor,
                                    0.52f to midColor,
                                    1.0f to bgColor
                                ).also {
                                    cachedTopColor = topColor
                                    cachedMidColor = midColor
                                    cachedBgColor = bgColor
                                    cachedBrush = it
                                }
                            }
                            drawRect(brush = brush, size = size)

                            // Soft album glow behind the artwork so the tint reads as light, not a flat wash.
                            val glowColor = topColor.copy(alpha = 0.38f)
                            val cachedGlow = cachedGlowBrush
                            val glowBrush = if (cachedGlow != null && glowColor == cachedGlowColor) {
                                cachedGlow
                            } else {
                                Brush.radialGradient(
                                    0f to glowColor,
                                    1f to glowColor.copy(alpha = 0f),
                                    center = Offset(size.width * 0.5f, size.height * 0.26f),
                                    radius = size.width.coerceAtLeast(1f) * 0.95f
                                ).also {
                                    cachedGlowColor = glowColor
                                    cachedGlowBrush = it
                                }
                            }
                            drawRect(brush = glowBrush, size = size)
                        }
                    }
                }
        )

        if (!isFixedMode && artworkRequest != null) {
            AnimatedContent(
                targetState = artworkRequest,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(180))
                },
                label = "ambient_art_crossfade",
                modifier = Modifier.fillMaxSize()
            ) { request ->
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.36f,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    if (!isFixedMode) {
                        drawRect(color = Color.Black.copy(alpha = 0.20f), size = size)
                        drawRect(brush = TopChromeScrim, size = size)
                        drawRect(brush = BottomChromeScrim, size = size)
                    }
                }
        )
    }
}

