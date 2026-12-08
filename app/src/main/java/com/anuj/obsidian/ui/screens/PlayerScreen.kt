package com.anuj.obsidian.ui.screens

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.ObsidianEmptyState
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Immutable
private data class PlayerScreenSettingsSlice(
    val lastVisualizerPresetId: Int,
    val backgroundVisualizerEnabled: Boolean,
    val visualizerAlpha: Float,
    val visualizerCycleMode: String,
    val visualizerColorMode: String,
    val dynamicCanvasEnabled: Boolean,
    val dynamicCanvasPreset: String,
    val dynamicCanvasAlpha: Float,
    val dualDeckAutoMixEnabled: Boolean,
    val dualDeckAutoMixDurationSec: Float
)

private fun com.anuj.obsidian.data.model.AppSettings.toPlayerScreenSlice() = PlayerScreenSettingsSlice(
    lastVisualizerPresetId = lastVisualizerPresetId,
    backgroundVisualizerEnabled = backgroundVisualizerEnabled,
    visualizerAlpha = visualizerAlpha,
    visualizerCycleMode = visualizerCycleMode,
    visualizerColorMode = visualizerColorMode,
    dynamicCanvasEnabled = dynamicCanvasEnabled,
    dynamicCanvasPreset = dynamicCanvasPreset,
    dynamicCanvasAlpha = dynamicCanvasAlpha,
    dualDeckAutoMixEnabled = dualDeckAutoMixEnabled,
    dualDeckAutoMixDurationSec = dualDeckAutoMixDurationSec
)

@Immutable
private data class PlayerScreenHostSlice(
    val isFullPlayerVisible: Boolean,
    val isDriveModeVisible: Boolean,
    val currentTrack: com.anuj.obsidian.data.model.DownloadedTrack?,
    val previousTrack: com.anuj.obsidian.data.model.DownloadedTrack?,
    val nextTrack: com.anuj.obsidian.data.model.DownloadedTrack?,
    val isPlaying: Boolean,
    val durationSeconds: Int,
    val isShuffle: Boolean,
    val shuffleMode: com.anuj.obsidian.data.model.AdvancedShuffleMode,
    val smartShuffleMode: com.anuj.obsidian.ui.player.ShuffleMode,
    val autoplayMode: com.anuj.obsidian.ui.AutoplayMode,
    val speed: Float,
    val pitch: Float,
    val loadingType: com.anuj.obsidian.data.model.PlaybackLoadingType,
    val queueEntries: List<com.anuj.obsidian.data.model.QueueEntry>,
    val upcomingEntries: List<com.anuj.obsidian.data.model.QueueEntry>
)

private fun com.anuj.obsidian.ui.PlayerState.toPlayerScreenHostSlice() = PlayerScreenHostSlice(
    isFullPlayerVisible = isFullPlayerVisible,
    isDriveModeVisible = isDriveModeVisible,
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
    upcomingEntries = upcomingEntries
)

@Composable
fun PlayerScreen(
    viewModel: ObsidianViewModel,
    isActivePage: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    if (!isActivePage) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(colors.background)
        )
        return
    }
    val context = LocalContext.current
    val playerState by remember(viewModel) {
        viewModel.playerState.map { it.toPlayerScreenHostSlice() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.toPlayerScreenHostSlice())
    val isCurrentTabPlayer by remember(viewModel) {
        viewModel.currentTab.map { it == AppTab.PLAYER }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.currentTab.value == AppTab.PLAYER)
    val sleepTimerMinutes by viewModel.sleepTimerMinutes.collectAsStateWithLifecycle()
    val queueUndoBanner by viewModel.queueUndoBanner.collectAsStateWithLifecycle()
    val abLoopStartMs by viewModel.abLoopStartMs.collectAsStateWithLifecycle()
    val abLoopEndMs by viewModel.abLoopEndMs.collectAsStateWithLifecycle()
    val appSettings by remember(viewModel) {
        viewModel.settings.map { it.toPlayerScreenSlice() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.toPlayerScreenSlice())

    if (playerState.isFullPlayerVisible) {
        // Avoid double-mounting a second 3,500-line FullPlayerSheet underneath the active overlay sheet
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(colors.background)
        )
    } else if (playerState.currentTrack == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ObsidianEmptyState(
                    icon = Icons.Default.MusicNote,
                    title = "No Track Active",
                    subtitle = "Select a track from your Library or search on the Home screen to start audiophile playback.",
                    actionLabel = "Browse Home",
                    onActionClick = { viewModel.setTab(AppTab.HOME) }
                )
                com.anuj.obsidian.ui.components.MadeByAnujPill(
                    compact = true,
                    accentColor = colors.primary
                )
            }
        }
    } else {
        val onDismissPlayer = androidx.compose.runtime.remember(viewModel) { { viewModel.setTab(AppTab.HOME) } }
        val onTogglePlayPause = androidx.compose.runtime.remember(viewModel) { { viewModel.togglePlayPause() } }
        val onPlayNext = androidx.compose.runtime.remember(viewModel) { { viewModel.playNext() } }
        val onPlayPrevious = androidx.compose.runtime.remember(viewModel) { { forceSkip: Boolean -> viewModel.playPrevious(forceSkip) } }
        val onSkipToNextCategory = androidx.compose.runtime.remember(viewModel) { { viewModel.skipToNextCategory() } }
        val onSkipToPreviousCategory = androidx.compose.runtime.remember(viewModel) { { viewModel.skipToPreviousCategory() } }
        val onSeek = androidx.compose.runtime.remember(viewModel) { { pos: Float, scrubbing: Boolean -> viewModel.seekTo(pos, isScrubbing = scrubbing) } }
        val onToggleShuffle = androidx.compose.runtime.remember(viewModel) { { viewModel.toggleShuffle() } }
        val onReshuffleQueue = androidx.compose.runtime.remember(viewModel) { { viewModel.reshuffle() } }
        val onSelectShuffleMode = androidx.compose.runtime.remember(viewModel) { { mode: com.anuj.obsidian.data.model.AdvancedShuffleMode -> viewModel.setAdvancedShuffleMode(mode) } }
        val onSelectSmartShuffleMode = androidx.compose.runtime.remember(viewModel) { { mode: com.anuj.obsidian.ui.player.ShuffleMode -> viewModel.setSmartShuffleMode(mode) } }
        val onLongToggleShuffle = androidx.compose.runtime.remember(viewModel) { { viewModel.cycleAdvancedShuffleMode() } }
        val onToggleRepeat = androidx.compose.runtime.remember(viewModel) { { viewModel.cycleAutoplayMode() } }
        val onToggleFavorite = androidx.compose.runtime.remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.toggleFavorite(t) } }
        val onOpenLyrics = androidx.compose.runtime.remember(viewModel) { { viewModel.showLyrics(true) } }
        val onOpenTagInspector = androidx.compose.runtime.remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.openTagInspector(t) } }
        val onSpeedChange = androidx.compose.runtime.remember(viewModel) { { spd: Float -> viewModel.setSpeed(spd) } }
        val onPitchChange = androidx.compose.runtime.remember(viewModel) { { p: Float -> viewModel.setPitch(p) } }
        val onOpenQueue = androidx.compose.runtime.remember(viewModel) { { viewModel.setTab(AppTab.QUEUE) } }
        val onSelectAutoplayMode = androidx.compose.runtime.remember(viewModel) { { m: com.anuj.obsidian.ui.AutoplayMode -> viewModel.setAutoplayMode(m) } }
        val onSetSleepTimer = androidx.compose.runtime.remember(viewModel) { { min: Int -> viewModel.startSleepTimer(min) } }
        val onCancelSleepTimer = androidx.compose.runtime.remember(viewModel) { { viewModel.cancelSleepTimer() } }
        val onOpenDriveMode = androidx.compose.runtime.remember(viewModel) { { viewModel.showDriveMode(true) } }
        val onSaveVisualizerSettings = androidx.compose.runtime.remember(viewModel) {
            { presetId: Int, bg: Boolean, alpha: Float -> viewModel.saveVisualizerSettings(presetId, bg, alpha) }
        }
        val onSaveVisualizerCycleMode = androidx.compose.runtime.remember(viewModel) { { mode: String -> viewModel.setVisualizerCycleMode(mode) } }
        val onSaveVisualizerColorMode = androidx.compose.runtime.remember(viewModel) { { mode: String -> viewModel.setVisualizerColorMode(mode) } }
        val onSaveDynamicCanvasSettings = androidx.compose.runtime.remember(viewModel) {
            { enabled: Boolean, preset: String, alpha: Float -> viewModel.setDynamicCanvasSettings(enabled, preset, alpha) }
        }
        val onOpenDjStudio = androidx.compose.runtime.remember(viewModel) { { viewModel.setTab(AppTab.DJ_STUDIO) } }
        val onOpenImmersiveVisualizer = androidx.compose.runtime.remember(viewModel) { { viewModel.showImmersiveVisualizer(true) } }
        val onClosePlayer = androidx.compose.runtime.remember(viewModel, context) {
            {
                viewModel.stopPlayback()
                (context as? Activity)?.finishAndRemoveTask()
                Unit
            }
        }
        val onToggleAudioMix = androidx.compose.runtime.remember(viewModel) {
            { enabled: Boolean, durationSec: Float -> viewModel.setDualDeckAutoMixConfig(enabled, durationSec) }
        }
        val onPlayQueueIndex = androidx.compose.runtime.remember(viewModel) { { index: Int -> viewModel.playQueueIndex(index) } }
        val onPlayUpcomingTrack = androidx.compose.runtime.remember(viewModel) { { t: com.anuj.obsidian.data.model.DownloadedTrack -> viewModel.playUpcomingTrack(t) } }
        val onMoveQueueTrack = androidx.compose.runtime.remember(viewModel) { { from: Int, to: Int -> viewModel.moveQueueTrack(from, to) } }
        val onReorderUpcomingTrack = androidx.compose.runtime.remember(viewModel) { { from: Int, to: Int -> viewModel.reorderUpcomingTrack(from, to) } }
        val onCommitQueueOrder = androidx.compose.runtime.remember(viewModel) { { entries: List<com.anuj.obsidian.data.model.QueueEntry> -> viewModel.commitExplicitQueueOrder(entries) } }
        val onCommitUpcomingOrder = androidx.compose.runtime.remember(viewModel) { { entries: List<com.anuj.obsidian.data.model.QueueEntry> -> viewModel.commitUpcomingOrder(entries) } }
        val onRemoveQueueTrack = androidx.compose.runtime.remember(viewModel) { { index: Int -> viewModel.removeTrackFromQueueAtIndex(index) } }
        val onRemoveQueueEntries = androidx.compose.runtime.remember(viewModel) { { entryIds: Set<String> -> viewModel.removeQueueEntriesByIds(entryIds); Unit } }
        val onClearAllQueue = androidx.compose.runtime.remember(viewModel) { { viewModel.clearAllQueueAndUpcoming() } }
        val onUndoQueueAction = androidx.compose.runtime.remember(viewModel) { { viewModel.undoLastQueueAction(); Unit } }
        val onDismissQueueUndo = androidx.compose.runtime.remember(viewModel) { { viewModel.dismissQueueUndo() } }
        val onSetLoopA = androidx.compose.runtime.remember(viewModel) { { viewModel.setAbLoopPointA() } }
        val onSetLoopB = androidx.compose.runtime.remember(viewModel) { { viewModel.setAbLoopPointB() } }
        val onClearAbLoop = androidx.compose.runtime.remember(viewModel) { { viewModel.clearAbLoop() } }
        val onAddBookmark = androidx.compose.runtime.remember(viewModel) { { viewModel.addBookmarkAtCurrentPosition("Checkpoint") } }
        val onJumpToBookmark = androidx.compose.runtime.remember(viewModel) { { bm: com.anuj.obsidian.data.model.TrackBookmarkEntity -> viewModel.jumpToBookmark(bm) } }
        val onDeleteBookmark = androidx.compose.runtime.remember(viewModel) { { bm: com.anuj.obsidian.data.model.TrackBookmarkEntity -> viewModel.deleteBookmark(bm) } }

        FullPlayerSheet(
            modifier = modifier.fillMaxSize(),
            track = playerState.currentTrack,
            previousTrack = playerState.previousTrack,
            nextTrack = playerState.nextTrack,
            isPlaying = playerState.isPlaying,
            currentPositionFlow = viewModel.currentPositionSeconds,
            liveLyricsFlow = viewModel.currentTrackLyrics,
            durationSeconds = playerState.durationSeconds,
            isShuffle = playerState.isShuffle,
            shuffleMode = playerState.shuffleMode,
            smartShuffleMode = playerState.smartShuffleMode,
            autoplayMode = playerState.autoplayMode,
            speed = playerState.speed,
            pitch = playerState.pitch,
            loadingType = playerState.loadingType,
            onDismiss = onDismissPlayer,
            onTogglePlayPause = onTogglePlayPause,
            onPlayNext = onPlayNext,
            onPlayPrevious = onPlayPrevious,
            onSkipToNextCategory = onSkipToNextCategory,
            onSkipToPreviousCategory = onSkipToPreviousCategory,
            onSeek = onSeek,
            onToggleShuffle = onToggleShuffle,
            onReshuffleQueue = onReshuffleQueue,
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
            isSheet = false,
            sleepTimerMinutes = sleepTimerMinutes,
            onSetSleepTimer = onSetSleepTimer,
            onCancelSleepTimer = onCancelSleepTimer,
            onOpenDriveMode = onOpenDriveMode,
            initialVisualizerPresetId = appSettings.lastVisualizerPresetId,
            initialBackgroundVisualizer = appSettings.backgroundVisualizerEnabled && isCurrentTabPlayer && !playerState.isFullPlayerVisible && !playerState.isDriveModeVisible,
            initialVisualizerAlpha = appSettings.visualizerAlpha,
            initialVisualizerCycleMode = appSettings.visualizerCycleMode,
            initialVisualizerColorMode = appSettings.visualizerColorMode,
            onSaveVisualizerSettings = onSaveVisualizerSettings,
            onSaveVisualizerCycleMode = onSaveVisualizerCycleMode,
            onSaveVisualizerColorMode = onSaveVisualizerColorMode,
            initialDynamicCanvasEnabled = appSettings.dynamicCanvasEnabled,
            initialDynamicCanvasPreset = appSettings.dynamicCanvasPreset,
            initialDynamicCanvasAlpha = appSettings.dynamicCanvasAlpha,
            onSaveDynamicCanvasSettings = onSaveDynamicCanvasSettings,
            onOpenDjStudio = onOpenDjStudio,
            onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
            onClosePlayer = onClosePlayer,
            queueEntries = playerState.queueEntries,
            upcomingEntries = playerState.upcomingEntries,
            isAudioMixEnabled = appSettings.dualDeckAutoMixEnabled,
            audioMixDurationSec = appSettings.dualDeckAutoMixDurationSec,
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
            queueUndoLabel = queueUndoBanner?.actionLabel,
            onUndoQueueAction = onUndoQueueAction,
            onDismissQueueUndo = onDismissQueueUndo,
            abLoopStartMs = abLoopStartMs,
            abLoopEndMs = abLoopEndMs,
            onSetLoopA = onSetLoopA,
            onSetLoopB = onSetLoopB,
            onClearAbLoop = onClearAbLoop,
            bookmarksFlow = androidx.compose.runtime.remember(playerState.currentTrack?.id, playerState.currentTrack?.localFilePath) {
                viewModel.observeBookmarksForCurrentTrack(playerState.currentTrack)
            },
            onAddBookmark = onAddBookmark,
            onJumpToBookmark = onJumpToBookmark,
            onDeleteBookmark = onDeleteBookmark
        )
    }
}
