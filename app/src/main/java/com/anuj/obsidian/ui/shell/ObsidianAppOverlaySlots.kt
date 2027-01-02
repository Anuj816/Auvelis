package com.anuj.obsidian

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.PlayerControlPrefs
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.components.CoachMarkTooltip
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.LyricsSheet
import com.anuj.obsidian.ui.components.MetadataEnrichmentSheet
import com.anuj.obsidian.ui.components.MiniPlayerBar
import com.anuj.obsidian.ui.components.OnboardingDialog
import com.anuj.obsidian.ui.components.SongRecognitionModal
import com.anuj.obsidian.ui.components.TagInspectorDialog
import com.anuj.obsidian.ui.components.VisualizerSelectorSheet
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.screens.ImmersiveVisualizerScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.round
import kotlin.math.roundToInt

@Immutable
internal data class FullPlayerOverlaySettingsSlice(
    val lastVisualizerPresetId: Int,
    val backgroundVisualizerEnabled: Boolean,
    val visualizerAlpha: Float,
    val visualizerCycleMode: String,
    val visualizerColorMode: String,
    val dynamicCanvasEnabled: Boolean,
    val dynamicCanvasPreset: String,
    val dynamicCanvasAlpha: Float,
    val dualDeckAutoMixEnabled: Boolean,
    val dualDeckAutoMixDurationSec: Float,
    val playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs()
)

@Immutable
internal data class ModalOverlaySettingsSlice(
    val lastVisualizerPresetId: Int,
    val backgroundVisualizerEnabled: Boolean,
    val visualizerAlpha: Float,
    val visualizerCycleMode: String,
    val visualizerColorMode: String,
    val hasCompletedOnboarding: Boolean,
    val hasSeenCoachMarkMiniPlayerSwipe: Boolean
)

@Immutable
internal data class MiniPlayerSlice(
    val currentTrack: DownloadedTrack?,
    val isPlaying: Boolean,
    val speed: Float,
    val durationSeconds: Int,
    val loadingType: PlaybackLoadingType
)

@Immutable
internal data class FullPlayerOverlayStateSlice(
    val currentTrack: DownloadedTrack?,
    val previousTrack: DownloadedTrack?,
    val nextTrack: DownloadedTrack?,
    val isPlaying: Boolean,
    val durationSeconds: Int,
    val isShuffle: Boolean,
    val shuffleMode: AdvancedShuffleMode,
    val smartShuffleMode: ShuffleMode,
    val autoplayMode: AutoplayMode,
    val speed: Float,
    val pitch: Float,
    val loadingType: PlaybackLoadingType,
    val queueEntries: List<QueueEntry>,
    val upcomingEntries: List<QueueEntry>,
    val suspendVisualizerGl: Boolean
)

private fun PlayerState.toFullPlayerOverlaySlice() = FullPlayerOverlayStateSlice(
    currentTrack = currentTrack,
    previousTrack = previousTrack,
    nextTrack = nextTrack,
    isPlaying = isPlaying,
    durationSeconds = durationSeconds,
    isShuffle = isShuffle,
    shuffleMode = shuffleMode,
    smartShuffleMode = smartShuffleMode,
    autoplayMode = autoplayMode,
    speed = speed,
    pitch = pitch,
    loadingType = loadingType,
    queueEntries = queueEntries,
    upcomingEntries = upcomingEntries,
    suspendVisualizerGl = isImmersiveVisualizerVisible || isVisualizerSelectorVisible
)

@Composable
internal fun ObsidianMiniPlayerSlot(
    viewModel: ObsidianViewModel,
    compact: Boolean = false,
    miniDragOffsetProvider: () -> Float,
    onVerticalDrag: (Float) -> Unit,
    onVerticalDragEnd: (Float) -> Unit,
    onClosePlayer: () -> Unit,
    dockCollapseProgressProvider: () -> Float = { 0f },
    bottomNavOffsetPxProvider: () -> Float = { 0f },
    expandProgressProvider: () -> Float = { 0f }
) {
    val miniSlice by remember(viewModel) {
        viewModel.playerState
            .map { st ->
                MiniPlayerSlice(
                    currentTrack = st.currentTrack,
                    isPlaying = st.isPlaying,
                    speed = st.speed,
                    durationSeconds = st.durationSeconds,
                    loadingType = st.loadingType
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { st ->
            MiniPlayerSlice(
                currentTrack = st.currentTrack,
                isPlaying = st.isPlaying,
                speed = st.speed,
                durationSeconds = st.durationSeconds,
                loadingType = st.loadingType
            )
        }
    )
    val previousTrack by viewModel.previousTrack.collectAsStateWithLifecycle()
    val nextTrack by viewModel.nextTrack.collectAsStateWithLifecycle()
    val isReducedMotion = isObsidianReducedMotion()

    MiniPlayerBar(
        modifier = Modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .layout { measurable, constraints ->
                // Mornye folded row: [circle][60dp spacer][player][60dp spacer]
                // [circle] inside 20dp chrome padding. The player therefore
                // layout-insets from 0 to 68dp per side (80dp to the card edge
                // incl. the bar's own 12dp padding) as the fold progresses,
                // sliding in between the leading/search circles on their
                // baseline instead of overlaying them.
                val rawP = dockCollapseProgressProvider()
                val p = if (rawP.isFinite()) rawP.coerceIn(0f, 1f) else 0f
                val inset = (p * 68.dp.toPx()).roundToInt()
                val childMax = (constraints.maxWidth - inset * 2).coerceAtLeast(0)
                val placeable = measurable.measure(
                    constraints.copy(minWidth = 0, maxWidth = childMax)
                )
                layout(constraints.maxWidth, placeable.height) {
                    placeable.placeRelative(inset, 0)
                }
            }
            .offset {
                val raw = dockCollapseProgressProvider()
                val progress = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
                val dy = miniDragOffsetProvider() + miniPlayerDockCollapseTranslationPx(
                    progress,
                    bottomNavOffsetPxProvider()
                )
                IntOffset(0, round(dy).toInt())
            }
            .graphicsLayer {
                // Draw-phase read: as the pull progresses the bar visibly becomes the sheet —
                // it grows from the dock edge and yields opacity to the sheet rising
                // underneath instead of merely translating with the finger.
                val rawExpand = expandProgressProvider()
                val expand = if (isReducedMotion || !rawExpand.isFinite()) 0f else rawExpand.coerceIn(0f, 1f)
                // Fold is handled by the bar's compact layout (Mornye): artwork,
                // buttons and paddings animate to compact sizes, and the seekbar
                // hides — no layer scaling that congested text/artwork.
                scaleX = 1f + expand * 0.13f
                scaleY = 1f + expand * 0.13f
                alpha = 1f - expand * 0.16f
                // Anchor lift at the dock edge so the bar grows upward, not over the nav bar.
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            },
        compact = compact,
        track = miniSlice.currentTrack,
        isPlaying = miniSlice.isPlaying,
        playbackSpeed = miniSlice.speed,
        currentPositionFlow = viewModel.currentPositionSeconds,
        durationSeconds = miniSlice.durationSeconds,
        previousTrack = previousTrack,
        nextTrack = nextTrack,
        loadingType = miniSlice.loadingType,
        onVerticalDrag = onVerticalDrag,
        onVerticalDragEnd = onVerticalDragEnd,
        onTogglePlayPause = { viewModel.togglePlayPause() },
        onPlayNext = { viewModel.playNext() },
        onPlayPrevious = { forceSkip -> viewModel.playPrevious(forceSkip) },
        onSeek = { pos, scrubbing -> viewModel.seekTo(pos, isScrubbing = scrubbing) },
        onClosePlayer = onClosePlayer,
        onClickBar = { viewModel.showFullPlayer(true) }
    )
}

@Composable
internal fun ObsidianFullPlayerOverlaySlot(
    viewModel: ObsidianViewModel,
    maxPx: Float,
    dragCornerShapes: Array<RoundedCornerShape>,
    fullSheetDragOffsetProvider: () -> Float,
    onVerticalDrag: (Float) -> Unit,
    onVerticalDragEnd: (Float) -> Unit,
    onClosePlayer: () -> Unit
) {
    val playerState by remember(viewModel) {
        viewModel.playerState
            .map { it.toFullPlayerOverlaySlice() }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.toFullPlayerOverlaySlice())
    val settings by remember(viewModel) {
        viewModel.settings
            .map { s ->
                FullPlayerOverlaySettingsSlice(
                    lastVisualizerPresetId = s.lastVisualizerPresetId,
                    backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                    visualizerAlpha = s.visualizerAlpha,
                    visualizerCycleMode = s.visualizerCycleMode,
                    visualizerColorMode = s.visualizerColorMode,
                    dynamicCanvasEnabled = s.dynamicCanvasEnabled,
                    dynamicCanvasPreset = s.dynamicCanvasPreset,
                    dynamicCanvasAlpha = s.dynamicCanvasAlpha,
                    dualDeckAutoMixEnabled = s.dualDeckAutoMixEnabled,
                    dualDeckAutoMixDurationSec = s.dualDeckAutoMixDurationSec,
                    playerControlPrefs = s.playerControlPrefs
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let { s ->
            FullPlayerOverlaySettingsSlice(
                lastVisualizerPresetId = s.lastVisualizerPresetId,
                backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                visualizerAlpha = s.visualizerAlpha,
                visualizerCycleMode = s.visualizerCycleMode,
                visualizerColorMode = s.visualizerColorMode,
                dynamicCanvasEnabled = s.dynamicCanvasEnabled,
                dynamicCanvasPreset = s.dynamicCanvasPreset,
                dynamicCanvasAlpha = s.dynamicCanvasAlpha,
                dualDeckAutoMixEnabled = s.dualDeckAutoMixEnabled,
                dualDeckAutoMixDurationSec = s.dualDeckAutoMixDurationSec
            )
        }
    )
    val sleepTimerMinutes by viewModel.sleepTimerMinutes.collectAsStateWithLifecycle()
    val queueUndoBanner by viewModel.queueUndoBanner.collectAsStateWithLifecycle()
    val abLoopStartMs by viewModel.abLoopStartMs.collectAsStateWithLifecycle()
    val abLoopEndMs by viewModel.abLoopEndMs.collectAsStateWithLifecycle()

    val onDismissPlayer = remember(viewModel) { { viewModel.showFullPlayer(false) } }
    val onTogglePlayPause = remember(viewModel) { { viewModel.togglePlayPause() } }
    val onPlayNext = remember(viewModel) { { viewModel.playNext() } }
    val onPlayPrevious = remember(viewModel) { { forceSkip: Boolean -> viewModel.playPrevious(forceSkip) } }
    val onSkipToNextCategory = remember(viewModel) { { viewModel.skipToNextCategory() } }
    val onSkipToPreviousCategory = remember(viewModel) { { viewModel.skipToPreviousCategory() } }
    val onSeek = remember(viewModel) { { pos: Float, scrubbing: Boolean -> viewModel.seekTo(pos, isScrubbing = scrubbing) } }
    val onToggleShuffle = remember(viewModel) { { viewModel.toggleShuffle() } }
    val onSelectShuffleMode = remember(viewModel) { { mode: com.anuj.obsidian.data.model.AdvancedShuffleMode -> viewModel.setAdvancedShuffleMode(mode) } }
    val onSelectSmartShuffleMode = remember(viewModel) { { mode: com.anuj.obsidian.ui.player.ShuffleMode -> viewModel.setSmartShuffleMode(mode) } }
    val onLongToggleShuffle = remember(viewModel) { { viewModel.cycleAdvancedShuffleMode() } }
    val onToggleRepeat = remember(viewModel) { { viewModel.cycleAutoplayMode() } }
    val onToggleFavorite = remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.toggleFavorite(t) } }
    val onOpenLyrics = remember(viewModel) { { viewModel.showLyrics(true) } }
    val onOpenTagInspector = remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.openTagInspector(t) } }
    val onSpeedChange = remember(viewModel) { { spd: Float -> viewModel.setSpeed(spd) } }
    val onPitchChange = remember(viewModel) { { p: Float -> viewModel.setPitch(p) } }
    val onOpenQueue = remember(viewModel) { { viewModel.setTab(AppTab.QUEUE); viewModel.showFullPlayer(false) } }
    val onSelectAutoplayMode = remember(viewModel) { { m: com.anuj.obsidian.ui.AutoplayMode -> viewModel.setAutoplayMode(m) } }
    val onSetSleepTimer = remember(viewModel) { { min: Int -> viewModel.startSleepTimer(min) } }
    val onCancelSleepTimer = remember(viewModel) { { viewModel.cancelSleepTimer() } }
    val onSaveVisualizerSettings = remember(viewModel) {
        { presetId: Int, bg: Boolean, alpha: Float -> viewModel.saveVisualizerSettings(presetId, bg, alpha) }
    }
    val onSaveVisualizerCycleMode = remember(viewModel) { { mode: String -> viewModel.setVisualizerCycleMode(mode) } }
    val onSaveVisualizerColorMode = remember(viewModel) { { mode: String -> viewModel.setVisualizerColorMode(mode) } }
    val onSaveDynamicCanvasSettings = remember(viewModel) {
        { enabled: Boolean, preset: String, alpha: Float -> viewModel.setDynamicCanvasSettings(enabled, preset, alpha) }
    }
    val onOpenImmersiveVisualizer = remember(viewModel) { { viewModel.showImmersiveVisualizer(true) } }
    val onToggleAudioMix = remember(viewModel) {
        { enabled: Boolean, durationSec: Float -> viewModel.setDualDeckAutoMixConfig(enabled, durationSec) }
    }
    val onPlayQueueIndex = remember(viewModel) { { index: Int -> viewModel.playQueueIndex(index) } }
    val onPlayUpcomingTrack = remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.playUpcomingTrack(t) } }
    val onMoveQueueTrack = remember(viewModel) { { from: Int, to: Int -> viewModel.moveQueueTrack(from, to) } }
    val onReorderUpcomingTrack = remember(viewModel) { { from: Int, to: Int -> viewModel.reorderUpcomingTrack(from, to) } }
    val onCommitQueueOrder = remember(viewModel) { { entries: List<com.anuj.obsidian.data.model.QueueEntry> -> viewModel.commitExplicitQueueOrder(entries) } }
    val onCommitUpcomingOrder = remember(viewModel) { { entries: List<com.anuj.obsidian.data.model.QueueEntry> -> viewModel.commitUpcomingOrder(entries) } }
    val onRemoveQueueTrack = remember(viewModel) { { index: Int -> viewModel.removeTrackFromQueueAtIndex(index) } }
    val onRemoveQueueEntries = remember(viewModel) { { entryIds: Set<String> -> viewModel.removeQueueEntriesByIds(entryIds); Unit } }
    val onClearAllQueue = remember(viewModel) { { viewModel.clearAllQueueAndUpcoming() } }
    val onReshuffleQueue = remember(viewModel) { { viewModel.reshuffle() } }
    val onUndoQueueAction = remember(viewModel) { { viewModel.undoLastQueueAction(); Unit } }
    val onDismissQueueUndo = remember(viewModel) { { viewModel.dismissQueueUndo() } }
    val onSetLoopA = remember(viewModel) { { viewModel.setAbLoopPointA() } }
    val onSetLoopB = remember(viewModel) { { viewModel.setAbLoopPointB() } }
    val onClearAbLoop = remember(viewModel) { { viewModel.clearAbLoop() } }
    val onAddBookmark = remember(viewModel) { { viewModel.addBookmarkAtCurrentPosition("Checkpoint") } }
    val onJumpToBookmark = remember(viewModel) { { bm: com.anuj.obsidian.data.model.TrackBookmarkEntity -> viewModel.jumpToBookmark(bm) } }
    val onDeleteBookmark = remember(viewModel) { { bm: com.anuj.obsidian.data.model.TrackBookmarkEntity -> viewModel.deleteBookmark(bm) } }

    ErrorBoundary(screenName = "Full Player") {
        FullPlayerSheet(
            modifier = Modifier
                .offset {
                    val dragY = fullSheetDragOffsetProvider()
                    IntOffset(0, round(dragY * 0.86f).toInt())
                }
                .graphicsLayer {
                    val dragY = fullSheetDragOffsetProvider()
                    val progress = (dragY / (maxPx * 0.70f)).coerceIn(0f, 1f)
                    val s = 1f - progress * 0.12f
                    scaleX = s
                    scaleY = s
                    alpha = 1f - progress * 0.14f
                    if (progress > 0.005f) {
                        val shapeIdx = ((progress * 38f) / 2f).toInt().coerceIn(0, dragCornerShapes.lastIndex)
                        shape = dragCornerShapes[shapeIdx]
                        clip = true
                    }
                },
            track = playerState.currentTrack,
            previousTrack = playerState.previousTrack,
            nextTrack = playerState.nextTrack,
            isPlaying = playerState.isPlaying,
            currentPositionFlow = viewModel.currentPositionSeconds,
            liveLyricsFlow = viewModel.currentTrackLyrics,
            isFetchingLyricsFlow = viewModel.isFetchingLyrics,
            lyricsStatusHintFlow = viewModel.lyricsStatusHint,
            lyricsAlternativesFlow = viewModel.lyricsAlternatives,
            selectedLyricsAlternativeIndexFlow = viewModel.selectedLyricsAlternativeIndex,
            onSelectLyricsAlternative = { viewModel.selectLyricsLanguageOption(it) },
            onSelectLyricsAlternativeOption = { viewModel.selectLyricsLanguageOption(it) },
            onFetchOnlineLyrics = { viewModel.fetchLyricsForCurrentTrack(forceRefresh = true) },
            onSearchCustomLyrics = { customTitle, customArtist ->
                viewModel.searchCustomLyricsForCurrentTrack(customTitle, customArtist)
            },
            suspendVisualizerGl = playerState.suspendVisualizerGl,
            durationSeconds = playerState.durationSeconds,
            isShuffle = playerState.isShuffle,
            shuffleMode = playerState.shuffleMode,
            smartShuffleMode = playerState.smartShuffleMode,
            autoplayMode = playerState.autoplayMode,
            speed = playerState.speed,
            pitch = playerState.pitch,
            loadingType = playerState.loadingType,
            onVerticalDrag = onVerticalDrag,
            onVerticalDragEnd = onVerticalDragEnd,
            onDismiss = onDismissPlayer,
            onTogglePlayPause = onTogglePlayPause,
            onPlayNext = onPlayNext,
            onPlayPrevious = onPlayPrevious,
            onSkipToNextCategory = onSkipToNextCategory,
            onSkipToPreviousCategory = onSkipToPreviousCategory,
            onSeek = onSeek,
            onToggleShuffle = onToggleShuffle,
            onSelectShuffleMode = onSelectShuffleMode,
            onSelectSmartShuffleMode = onSelectSmartShuffleMode,
            onLongToggleShuffle = onLongToggleShuffle,
            onToggleRepeat = onToggleRepeat,
            onToggleFavorite = onToggleFavorite,
            onOpenLyrics = onOpenLyrics,
            onOpenTagInspector = onOpenTagInspector,
            onSpeedChange = onSpeedChange,
            onPitchChange = onPitchChange,
            onOpenQueue = onOpenQueue,
            onSelectAutoplayMode = onSelectAutoplayMode,
            isSheet = true,
            sleepTimerMinutes = sleepTimerMinutes,
            onSetSleepTimer = onSetSleepTimer,
            onCancelSleepTimer = onCancelSleepTimer,
            initialVisualizerPresetId = settings.lastVisualizerPresetId,
            initialBackgroundVisualizer = settings.backgroundVisualizerEnabled,
            initialVisualizerAlpha = settings.visualizerAlpha,
            initialVisualizerCycleMode = settings.visualizerCycleMode,
            initialVisualizerColorMode = settings.visualizerColorMode,
            onSaveVisualizerSettings = onSaveVisualizerSettings,
            onSaveVisualizerCycleMode = onSaveVisualizerCycleMode,
            onSaveVisualizerColorMode = onSaveVisualizerColorMode,
            initialDynamicCanvasEnabled = settings.dynamicCanvasEnabled,
            initialDynamicCanvasPreset = settings.dynamicCanvasPreset,
            initialDynamicCanvasAlpha = settings.dynamicCanvasAlpha,
            onSaveDynamicCanvasSettings = onSaveDynamicCanvasSettings,
            onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
            onClosePlayer = onClosePlayer,
            queueEntries = playerState.queueEntries,
            upcomingEntries = playerState.upcomingEntries,
            isAudioMixEnabled = settings.dualDeckAutoMixEnabled,
            playerControlPrefs = settings.playerControlPrefs,
            onPlayerControlPrefsChange = { transform -> viewModel.updatePlayerControlPrefs(transform) },
            audioMixDurationSec = settings.dualDeckAutoMixDurationSec,
            onToggleAudioMix = onToggleAudioMix,
            onPlayQueueIndex = onPlayQueueIndex,
            onPlayUpcomingTrack = onPlayUpcomingTrack,
            onMoveQueueTrack = onMoveQueueTrack,
            onReorderUpcomingTrack = onReorderUpcomingTrack,
            onCommitQueueOrder = onCommitQueueOrder,
            onCommitUpcomingOrder = onCommitUpcomingOrder,
            onRemoveQueueTrack = onRemoveQueueTrack,
            onRemoveQueueEntries = onRemoveQueueEntries,
            onClearAllQueue = onClearAllQueue,
            onReshuffleQueue = onReshuffleQueue,
            queueUndoLabel = queueUndoBanner?.actionLabel,
            onUndoQueueAction = onUndoQueueAction,
            onDismissQueueUndo = onDismissQueueUndo,
            abLoopStartMs = abLoopStartMs,
            abLoopEndMs = abLoopEndMs,
            onSetLoopA = onSetLoopA,
            onSetLoopB = onSetLoopB,
            onClearAbLoop = onClearAbLoop,
            bookmarksFlow = remember(playerState.currentTrack?.id, playerState.currentTrack?.localFilePath) {
                viewModel.observeBookmarksForCurrentTrack(playerState.currentTrack)
            },
            onAddBookmark = onAddBookmark,
            onJumpToBookmark = onJumpToBookmark,
            onDeleteBookmark = onDeleteBookmark
        )
    }
}

@Composable
internal fun ObsidianAppModalOverlays(
    viewModel: ObsidianViewModel,
    primaryTabs: List<AppTab>
) {
    val settings by remember(viewModel) {
        viewModel.settings
            .map { s ->
                ModalOverlaySettingsSlice(
                    lastVisualizerPresetId = s.lastVisualizerPresetId,
                    backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                    visualizerAlpha = s.visualizerAlpha,
                    visualizerCycleMode = s.visualizerCycleMode,
                    visualizerColorMode = s.visualizerColorMode,
                    hasCompletedOnboarding = s.hasCompletedOnboarding,
                    hasSeenCoachMarkMiniPlayerSwipe = s.hasSeenCoachMarkMiniPlayerSwipe
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let { s ->
            ModalOverlaySettingsSlice(
                lastVisualizerPresetId = s.lastVisualizerPresetId,
                backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                visualizerAlpha = s.visualizerAlpha,
                visualizerCycleMode = s.visualizerCycleMode,
                visualizerColorMode = s.visualizerColorMode,
                hasCompletedOnboarding = s.hasCompletedOnboarding,
                hasSeenCoachMarkMiniPlayerSwipe = s.hasSeenCoachMarkMiniPlayerSwipe
            )
        }
    )
    val isLyricsVisible by remember(viewModel) {
        viewModel.playerState.map { it.isLyricsVisible }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.isLyricsVisible)
    val tagInspectorTrack by remember(viewModel) {
        viewModel.playerState
            .map { if (it.isTagInspectorVisible) it.tagInspectorTrack else null }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { if (it.isTagInspectorVisible) it.tagInspectorTrack else null }
    )
    val isImmersiveVisualizerVisible by remember(viewModel) {
        viewModel.playerState.map { it.isImmersiveVisualizerVisible }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.isImmersiveVisualizerVisible)
    val isVisualizerSelectorVisible by remember(viewModel) {
        viewModel.playerState.map { it.isVisualizerSelectorVisible }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.isVisualizerSelectorVisible)
    val canShowMiniPlayerCoachMark by remember(viewModel) {
        viewModel.playerState
            .map { it.currentTrack != null && !it.isFullPlayerVisible }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { it.currentTrack != null && !it.isFullPlayerVisible }
    )

    // Drive Mode overlay removed from the player surface.
    // Synced Karaoke Lyrics Sheet (Fluid Spring Overlay Transition)
    AnimatedVisibility(
        visible = isLyricsVisible,
        enter = MotionSpec.OverlaySheetEnter,
        exit = MotionSpec.OverlaySheetExit
    ) {
        val lyricsPlaybackSlice by remember(viewModel) {
            viewModel.playerState
                .map { Triple(it.currentTrack, it.isPlaying, it.speed) }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = viewModel.playerState.value.let { Triple(it.currentTrack, it.isPlaying, it.speed) }
        )
        val cachedLyricsTrack = remember { mutableStateOf(lyricsPlaybackSlice.first) }
        if (lyricsPlaybackSlice.first != null) {
            cachedLyricsTrack.value = lyricsPlaybackSlice.first
        }
        val activeLyricsTrack = cachedLyricsTrack.value
        if (activeLyricsTrack != null) {
            val isFetchingLyrics by viewModel.isFetchingLyrics.collectAsStateWithLifecycle()
            val currentTrackLyrics by viewModel.currentTrackLyrics.collectAsStateWithLifecycle()
            val lyricsStatusHint by viewModel.lyricsStatusHint.collectAsStateWithLifecycle()
            val lyricsAlternatives by viewModel.lyricsAlternatives.collectAsStateWithLifecycle()
            val selectedLyricsAlternativeIndex by viewModel.selectedLyricsAlternativeIndex.collectAsStateWithLifecycle()
            ErrorBoundary(screenName = "Lyrics") {
                LyricsSheet(
                    track = activeLyricsTrack,
                    lyricsOverride = currentTrackLyrics,
                    currentPositionFlow = viewModel.currentPositionSeconds,
                    isPlaying = lyricsPlaybackSlice.second,
                    playbackSpeed = lyricsPlaybackSlice.third,
                    isFetchingOnline = isFetchingLyrics,
                    lyricsStatusHint = lyricsStatusHint,
                    languageOptions = lyricsAlternatives,
                    selectedLanguageIndex = selectedLyricsAlternativeIndex,
                    onSelectLanguageIndex = { viewModel.selectLyricsLanguageOption(it) },
                    onSelectLanguageOption = { viewModel.selectLyricsLanguageOption(it) },
                    onFetchOnlineLyrics = { viewModel.fetchLyricsForCurrentTrack(forceRefresh = true) },
                    onSearchCustomLyrics = { customTitle, customArtist ->
                        viewModel.searchCustomLyricsForCurrentTrack(customTitle, customArtist)
                    },
                    onSeek = { positionSeconds, isScrubbing ->
                        viewModel.seekTo(positionSeconds, isScrubbing = isScrubbing)
                    },
                    onDismiss = { viewModel.showLyrics(false) }
                )
            }
        }
    }

    // Vorbis Comment Tag Inspector Dialog
    tagInspectorTrack?.let { currentTagTrack ->
        ErrorBoundary(screenName = "Tag Inspector") {
            TagInspectorDialog(
                track = currentTagTrack,
                onDismiss = { viewModel.closeTagInspector() },
                onSaveTags = { trackId, title, artist, album, genre, year, trackNum, lyrics ->
                    viewModel.saveTags(trackId, title, artist, album, genre, year, trackNum, lyrics)
                }
            )
        }
    }

    val isEnrichmentSheetVisible by viewModel.isEnrichmentSheetVisible.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = isEnrichmentSheetVisible,
        enter = MotionSpec.OverlaySheetEnter,
        exit = MotionSpec.OverlaySheetExit
    ) {
        ErrorBoundary(screenName = "Metadata Enrichment") {
            MetadataEnrichmentSheet(
                enricher = viewModel.libraryMetadataEnricher,
                onDismiss = { viewModel.showEnrichmentSheet(false) }
            )
        }
    }

    val isSongRecognitionVisible by viewModel.isSongRecognitionVisible.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = isSongRecognitionVisible,
        enter = MotionSpec.ModalScaleFadeEnter,
        exit = MotionSpec.ModalScaleFadeExit
    ) {
        ErrorBoundary(screenName = "Song Recognition") {
            SongRecognitionModal(
                onDismiss = { viewModel.showSongRecognition(false) },
                onPlayTrack = { result ->
                    viewModel.playSearchResult(result, openFullPlayer = true)
                    viewModel.showSongRecognition(false)
                },
                onDownloadTrack = { result ->
                    viewModel.downloadSingle(result)
                }
            )
        }
    }

    // Full-Screen Immersive Visualizer Screen (Fluid Spring Reveal)
    AnimatedVisibility(
        visible = isImmersiveVisualizerVisible,
        enter = MotionSpec.ModalScaleFadeEnter,
        exit = MotionSpec.ModalScaleFadeExit
    ) {
        val visualizerSlice by remember(viewModel) {
            viewModel.playerState
                .map { it.isPlaying to it.currentTrack }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = viewModel.playerState.value.let { it.isPlaying to it.currentTrack }
        )
        ErrorBoundary(screenName = "Immersive Visualizer") {
            ImmersiveVisualizerScreen(
                presetId = settings.lastVisualizerPresetId,
                isPlaying = visualizerSlice.first,
                currentTrack = visualizerSlice.second,
                onTogglePlayPause = {
                    ObsidianHapticService.onPlayPause(isPlayingAfterToggle = !visualizerSlice.first)
                    viewModel.togglePlayPause()
                },
                onSkipNext = {
                    ObsidianHapticService.onTrackTransition(isManual = true)
                    viewModel.playNext()
                },
                onSkipPrevious = {
                    ObsidianHapticService.onTrackTransition(isManual = true)
                    viewModel.playPrevious(forceSkip = true)
                },
                onOpenSelector = { viewModel.showVisualizerSelector(true) },
                onSelectPreset = { preset -> viewModel.selectVisualizerPreset(preset) },
                onExit = { viewModel.showImmersiveVisualizer(false) }
            )
        }
    }

    // Visualization Preset Selector & Studio Modal Sheet
    if (isVisualizerSelectorVisible) {
        ErrorBoundary(screenName = "Visualizer Selector") {
            VisualizerSelectorSheet(
                selectedPresetId = settings.lastVisualizerPresetId,
                isBackgroundVisualizerEnabled = settings.backgroundVisualizerEnabled,
                visualizerAlpha = settings.visualizerAlpha,
                visualizerCycleMode = settings.visualizerCycleMode,
                visualizerColorMode = settings.visualizerColorMode,
                onSelectPreset = { preset -> viewModel.selectVisualizerPreset(preset) },
                onToggleBackgroundVisualizer = { enabled ->
                    viewModel.saveVisualizerSettings(settings.lastVisualizerPresetId, enabled, settings.visualizerAlpha)
                },
                onAlphaChanged = { alpha ->
                    viewModel.saveVisualizerSettings(settings.lastVisualizerPresetId, settings.backgroundVisualizerEnabled, alpha)
                },
                onCycleModeChanged = { mode -> viewModel.setVisualizerCycleMode(mode) },
                onColorModeChanged = { mode -> viewModel.setVisualizerColorMode(mode) },
                onOpenFullscreenVisualizer = {
                    viewModel.showVisualizerSelector(false)
                    viewModel.showImmersiveVisualizer(true)
                },
                onDismiss = { viewModel.showVisualizerSelector(false) }
            )
        }
    }

    // Contextual Coach Mark Tooltip for Mini Player
    if (settings.hasCompletedOnboarding && !settings.hasSeenCoachMarkMiniPlayerSwipe && canShowMiniPlayerCoachMark) {
        Box(modifier = Modifier.fillMaxSize()) {
            CoachMarkTooltip(
                text = "Tip: Swipe mini-player left or right to skip tracks",
                isVisible = true,
                onDismiss = { viewModel.dismissCoachMark("mini_player_swipe") },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 24.dp, end = 24.dp, bottom = 120.dp)
            )
        }
    }

    // First-Run Onboarding Overlay with zero-recomposition internal GPU spring entrance & smooth scale-fade exit
    val onboardingReducedMotion = isObsidianReducedMotion()
    AnimatedVisibility(
        visible = !settings.hasCompletedOnboarding,
        enter = if (onboardingReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeIn
        } else {
            androidx.compose.animation.EnterTransition.None
        },
        exit = if (onboardingReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeOut
        } else {
            fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
                scaleOut(
                    targetScale = 0.95f,
                    animationSpec = ObsidianMotion.PlayerScaleSpring
                )
        }
    ) {
        val onboardingContext = androidx.compose.ui.platform.LocalContext.current
        val onboardingExtractionStatus by viewModel.libraryExtractionStatus.collectAsStateWithLifecycle()
        val onboardingTrackCount by remember(viewModel) {
            viewModel.tracks.map { it.size }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size)
        OnboardingDialog(
            extractionStatus = onboardingExtractionStatus,
            indexedTrackCount = onboardingTrackCount,
            onScanDeviceLibrary = { onCount ->
                viewModel.scanDeviceLocalMusic(onboardingContext, onCount)
            },
            onLinkAndScanFolder = { uriStr, displayName, onCount ->
                viewModel.addLinkedMusicFolder(uriStr, displayName, onboardingContext, onCount)
            },
            onComplete = { defaultTab ->
                viewModel.completeOnboarding(defaultTab)
                val targetTab = when (defaultTab) {
                    "FOLDERS" -> AppTab.FOLDER_EXPLORER
                    "ALBUMS" -> AppTab.LIBRARY
                    else -> primaryTabs.firstOrNull() ?: AppTab.HOME
                }
                viewModel.setTab(targetTab)
            }
        )
    }
}
