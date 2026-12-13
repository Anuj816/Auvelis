package com.anuj.obsidian.ui.components.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.AnimatedFavoriteIcon
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.nonArtContentTransition
import com.anuj.obsidian.ui.components.ArtworkCarousel
import com.anuj.obsidian.ui.components.FullPlayerActionCapsule
import com.anuj.obsidian.ui.components.FullPlayerAudioSpecPill
import com.anuj.obsidian.ui.components.FullPlayerLayoutMetrics
import com.anuj.obsidian.ui.components.FullPlayerToolsStrip
import com.anuj.obsidian.ui.components.FullPlayerTopHeaderBar
import com.anuj.obsidian.ui.components.FullPlayerTrackActionCluster
import com.anuj.obsidian.ui.components.FullPlayerTrackMetadataText
import com.anuj.obsidian.ui.components.FullPlayerTransportBar
import com.anuj.obsidian.ui.components.InlineSyncedLyricTicker
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.util.BluetoothAudioCodecManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun FullPlayerTopHeaderSlot(
    track: DownloadedTrack,
    isSheet: Boolean,
    isLandscape: Boolean,
    showInlineQueue: Boolean,
    dynamicPrimaryColor: Color,
    onDismiss: () -> Unit,
    onToggleInlineQueue: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    modifier: Modifier = Modifier
) {
    val isUsbBitPerfect by remember {
        UsbDacOutputManager.hardwareStatus
            .map { it.isBitPerfect }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = UsbDacOutputManager.hardwareStatus.value.isBitPerfect)
    FullPlayerTopHeaderBar(
        track = track,
        isSheet = isSheet,
        isLandscape = isLandscape,
        showInlineQueue = showInlineQueue,
        isUsbBitPerfect = isUsbBitPerfect,
        dynamicPrimaryColor = dynamicPrimaryColor,
        onDismiss = onDismiss,
        onToggleInlineQueue = onToggleInlineQueue,
        onOpenQueue = onOpenQueue,
        onOpenUsbDacDialog = onOpenUsbDacDialog,
        onOpenTagInspector = onOpenTagInspector,
        modifier = modifier
    )
}

@Composable
private fun FullPlayerInlineLyricTickerSlot(
    trackId: Long,
    fallbackLyrics: String,
    liveLyricsFlow: StateFlow<String>?,
    currentPositionFlow: StateFlow<Float>,
    isPlaying: Boolean,
    accentColor: Color,
    centered: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fetchedLiveLyrics by if (liveLyricsFlow != null) {
        liveLyricsFlow.collectAsStateWithLifecycle()
    } else {
        remember { androidx.compose.runtime.mutableStateOf("") }
    }
    val effectiveLyrics = remember(fetchedLiveLyrics, fallbackLyrics) {
        fetchedLiveLyrics.ifBlank { fallbackLyrics }
    }
    InlineSyncedLyricTicker(
        trackId = trackId,
        lyrics = effectiveLyrics,
        currentPositionFlow = currentPositionFlow,
        isPlaying = isPlaying,
        accentColor = accentColor,
        centered = centered,
        showPlaceholderWhenEmpty = true,
        onClick = onClick,
        modifier = modifier
    )
}

@Composable
internal fun FullPlayerAudioSpecSlot(
    track: DownloadedTrack,
    dynamicPrimaryColor: Color,
    onToggleTools: () -> Unit,
    onOpenUsbDacDialog: () -> Unit
) {
    val usbHardwareStatus by UsbDacOutputManager.hardwareStatus.collectAsStateWithLifecycle()
    val btAudioInfo by BluetoothAudioCodecManager.bluetoothAudioInfo.collectAsStateWithLifecycle()
    FullPlayerAudioSpecPill(
        track = track,
        usbHardwareStatus = usbHardwareStatus,
        btAudioInfo = btAudioInfo,
        dynamicPrimaryColor = dynamicPrimaryColor,
        onToggleTools = onToggleTools,
        onOpenUsbDacDialog = onOpenUsbDacDialog
    )
}

@Composable
internal fun FullPlayerToolsStripSlot(
    track: DownloadedTrack,
    isLandscape: Boolean,
    showDspSheet: Boolean,
    showVisualizerSheet: Boolean,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    showCanvasSheet: Boolean,
    isCanvasEnabled: Boolean,
    showTrimmerSheet: Boolean,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    dynamicPrimaryColor: Color,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenDjStudio: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    onOpenDriveMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bookmarksCount by remember(bookmarksFlow) {
        bookmarksFlow.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)

    FullPlayerToolsStrip(
        track = track,
        isLandscape = isLandscape,
        showDspSheet = showDspSheet,
        showVisualizerSheet = showVisualizerSheet,
        backgroundVisualizer = backgroundVisualizer,
        visualizerMasterEnabled = visualizerMasterEnabled,
        isVisualizerVisibleActive = isVisualizerVisibleActive,
        showCanvasSheet = showCanvasSheet,
        isCanvasEnabled = isCanvasEnabled,
        showTrimmerSheet = showTrimmerSheet,
        speed = speed,
        pitch = pitch,
        sleepTimerMinutes = sleepTimerMinutes,
        abLoopStartMs = abLoopStartMs,
        abLoopEndMs = abLoopEndMs,
        bookmarksCount = bookmarksCount,
        dynamicPrimaryColor = dynamicPrimaryColor,
        onOpenDsp = onOpenDsp,
        onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
        onOpenVisualizerSheet = onOpenVisualizerSheet,
        onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
        onOpenCanvasSheet = onOpenCanvasSheet,
        onOpenLyrics = onOpenLyrics,
        onOpenSpeedSheet = onOpenSpeedSheet,
        onOpenSleepTimerSheet = onOpenSleepTimerSheet,
        onOpenDjStudio = onOpenDjStudio,
        onOpenTrimmerSheet = onOpenTrimmerSheet,
        onCycleAbLoop = onCycleAbLoop,
        onClearAbLoop = onClearAbLoop,
        onOpenBookmarks = onOpenBookmarks,
        onOpenDlnaCast = onOpenDlnaCast,
        onOpenSonicDossier = onOpenSonicDossier,
        onOpenPartyLink = onOpenPartyLink,
        onOpenMasteringStudio = onOpenMasteringStudio,
        onOpenDriveMode = onOpenDriveMode,
        modifier = modifier
    )
}

@Composable
internal fun FullPlayerLandscapeDeck(
    track: DownloadedTrack,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    liveLyricsFlow: StateFlow<String>?,
    isPlaying: Boolean,
    currentPositionFlow: StateFlow<Float>,
    durationSeconds: Int,
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: ShuffleMode,
    autoplayMode: AutoplayMode,
    speed: Float,
    pitch: Float,
    loadingType: PlaybackLoadingType,
    isSheet: Boolean,
    showInlineQueue: Boolean,
    isArtworkVisible: Boolean,
    playerIsReducedMotion: Boolean,
    appColors: AppThemePalette,
    dynamicPrimaryColor: Color,
    layoutMetrics: FullPlayerLayoutMetrics,
    controlsAlphaProvider: () -> Float,
    showDspSheet: Boolean,
    showVisualizerSheet: Boolean,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    showCanvasSheet: Boolean,
    isCanvasEnabled: Boolean,
    showTrimmerSheet: Boolean,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    onDismiss: () -> Unit,
    onToggleInlineQueue: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrevious: (Boolean) -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onQuickSeekDelta: (Float) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    onOpenLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipToPreviousCategory: () -> Unit,
    onSkipToNextCategory: () -> Unit,
    onToggleShuffle: () -> Unit,
    onOpenShuffleSheet: () -> Unit,
    onToggleRepeat: () -> Unit,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenDjStudio: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    onOpenDriveMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val toggleFavMemo = remember(track, onToggleFavorite) { { onToggleFavorite(track) } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = layoutMetrics.contentMaxWidth)
            .padding(horizontal = layoutMetrics.horizontalPadding),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        FullPlayerTopHeaderSlot(
            track = track,
            isSheet = isSheet,
            isLandscape = true,
            showInlineQueue = showInlineQueue,
            dynamicPrimaryColor = dynamicPrimaryColor,
            onDismiss = onDismiss,
            onToggleInlineQueue = onToggleInlineQueue,
            onOpenQueue = onOpenQueue,
            onOpenUsbDacDialog = onOpenUsbDacDialog,
            onOpenTagInspector = onOpenTagInspector,
            modifier = Modifier
                .graphicsLayer { alpha = controlsAlphaProvider() }
                .nonArtContentTransition(slideOffsetFraction = -0.05f)
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                ArtworkCarousel(
                    currentTrack = track,
                    previousTrack = previousTrack,
                    nextTrack = nextTrack,
                    onPlayNext = onPlayNext,
                    onPlayPrevious = onPlayPrevious,
                    onOpenQueue = onOpenQueue,
                    onOpenTagInspector = onOpenTagInspector,
                    onToggleFavorite = onToggleFavorite,
                    onQuickSeekDelta = onQuickSeekDelta,
                    isFavorite = track.isFavorite,
                    appColors = appColors,
                    isPlaying = isPlaying,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    loadingType = loadingType,
                    showUpNextPill = false,
                    showSidePeeks = false,
                    isVisible = isArtworkVisible,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )

                if (layoutMetrics.showInlineLyricTicker) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FullPlayerInlineLyricTickerSlot(
                        trackId = track.id,
                        fallbackLyrics = track.lyrics,
                        liveLyricsFlow = liveLyricsFlow,
                        currentPositionFlow = currentPositionFlow,
                        isPlaying = isPlaying,
                        accentColor = dynamicPrimaryColor,
                        centered = true,
                        onClick = onOpenLyrics,
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .nonArtContentTransition()
                            .testTag("land_inline_lyric_ticker")
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                FullPlayerTrackMetadataText(
                    track = track,
                    isPlaying = isPlaying,
                    isReducedMotion = playerIsReducedMotion,
                    titleFontSize = layoutMetrics.titleFontSize,
                    subtitleFontSize = layoutMetrics.subtitleFontSize,
                    centered = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp)
                )

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier
                        .graphicsLayer { alpha = controlsAlphaProvider() }
                        .nonArtContentTransition(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (track.isFavorite) dynamicPrimaryColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
                        modifier = Modifier
                            .size(48.dp)
                            .circularBounceClickable(onClick = toggleFavMemo)
                            .testTag("land_player_favorite")
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            AnimatedFavoriteIcon(
                                isFavorite = track.isFavorite,
                                activeTint = dynamicPrimaryColor,
                                inactiveTint = Color.White.copy(alpha = 0.88f),
                                size = 19.dp
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        modifier = Modifier
                            .size(48.dp)
                            .circularBounceClickable(onClick = onOpenQueue)
                            .testTag("land_player_open_queue")
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = "Open Queue",
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxSize()
                    .graphicsLayer { alpha = controlsAlphaProvider() }
                    .nonArtContentTransition(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                FullPlayerTransportBar(
                    isPlaying = isPlaying,
                    loadingType = loadingType,
                    isShuffle = isShuffle,
                    shuffleMode = shuffleMode,
                    smartShuffleMode = smartShuffleMode,
                    autoplayMode = autoplayMode,
                    playBtnSize = layoutMetrics.playBtnSize,
                    playIconSize = layoutMetrics.playIconSize,
                    sideBtnSize = layoutMetrics.sideBtnSize,
                    sideIconSize = layoutMetrics.sideIconSize,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    isLandscape = true,
                    onTogglePlayPause = onTogglePlayPause,
                    onPlayNext = onPlayNext,
                    onPlayPrevious = onPlayPrevious,
                    onSkipToPreviousCategory = onSkipToPreviousCategory,
                    onSkipToNextCategory = onSkipToNextCategory,
                    onToggleShuffle = onToggleShuffle,
                    onOpenShuffleSheet = onOpenShuffleSheet,
                    onToggleRepeat = onToggleRepeat
                )

                WaveformSeekbar(
                    currentPositionFlow = currentPositionFlow,
                    durationSeconds = durationSeconds,
                    onSeek = onSeek,
                    trackId = track,
                    waveformHeight = layoutMetrics.waveformHeight,
                    activeColor = Color.White,
                    inactiveColor = Color.White.copy(alpha = 0.28f),
                    isPlaying = isPlaying,
                    playbackSpeed = speed,
                    abLoopStartMs = abLoopStartMs,
                    abLoopEndMs = abLoopEndMs,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp)
                )

                FullPlayerAudioSpecSlot(
                    track = track,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    onToggleTools = onOpenUsbDacDialog,
                    onOpenUsbDacDialog = onOpenUsbDacDialog
                )
            }
        }

        FullPlayerToolsStripSlot(
            track = track,
            isLandscape = true,
            showDspSheet = showDspSheet,
            showVisualizerSheet = showVisualizerSheet,
            backgroundVisualizer = backgroundVisualizer,
            visualizerMasterEnabled = visualizerMasterEnabled,
            isVisualizerVisibleActive = isVisualizerVisibleActive,
            showCanvasSheet = showCanvasSheet,
            isCanvasEnabled = isCanvasEnabled,
            showTrimmerSheet = showTrimmerSheet,
            speed = speed,
            pitch = pitch,
            sleepTimerMinutes = sleepTimerMinutes,
            abLoopStartMs = abLoopStartMs,
            abLoopEndMs = abLoopEndMs,
            bookmarksFlow = bookmarksFlow,
            dynamicPrimaryColor = dynamicPrimaryColor,
            onOpenDsp = onOpenDsp,
            onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
            onOpenVisualizerSheet = onOpenVisualizerSheet,
            onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
            onOpenCanvasSheet = onOpenCanvasSheet,
            onOpenLyrics = onOpenLyrics,
            onOpenSpeedSheet = onOpenSpeedSheet,
            onOpenSleepTimerSheet = onOpenSleepTimerSheet,
            onOpenDjStudio = onOpenDjStudio,
            onOpenTrimmerSheet = onOpenTrimmerSheet,
            onCycleAbLoop = onCycleAbLoop,
            onClearAbLoop = onClearAbLoop,
            onOpenBookmarks = onOpenBookmarks,
            onOpenDlnaCast = onOpenDlnaCast,
            onOpenSonicDossier = onOpenSonicDossier,
            onOpenPartyLink = onOpenPartyLink,
            onOpenMasteringStudio = onOpenMasteringStudio,
            onOpenDriveMode = onOpenDriveMode,
            modifier = Modifier
                .padding(top = 2.dp, bottom = 4.dp)
                .graphicsLayer { alpha = controlsAlphaProvider() }
                .nonArtContentTransition(slideOffsetFraction = 0.06f)
        )
    }
}

@Composable
internal fun FullPlayerPortraitDeck(
    track: DownloadedTrack,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    liveLyricsFlow: StateFlow<String>?,
    isPlaying: Boolean,
    currentPositionFlow: StateFlow<Float>,
    durationSeconds: Int,
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: ShuffleMode,
    autoplayMode: AutoplayMode,
    speed: Float,
    pitch: Float,
    loadingType: PlaybackLoadingType,
    isSheet: Boolean,
    showInlineQueue: Boolean,
    isArtworkVisible: Boolean,
    showVolumeDialog: Boolean,
    showMoreToolsState: State<Boolean>,
    playerIsReducedMotion: Boolean,
    appColors: AppThemePalette,
    dynamicPrimaryColor: Color,
    layoutMetrics: FullPlayerLayoutMetrics,
    controlsAlphaProvider: () -> Float,
    showDspSheet: Boolean,
    showVisualizerSheet: Boolean,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    showCanvasSheet: Boolean,
    isCanvasEnabled: Boolean,
    showTrimmerSheet: Boolean,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    queueStateHolder: FullPlayerQueueStateHolder,
    isAudioMixEnabled: Boolean,
    audioMixDurationSec: Float,
    queueUndoLabel: String?,
    onDismiss: () -> Unit,
    onSetShowInlineQueue: (Boolean) -> Unit,
    onToggleInlineQueue: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    onOpenVolumeDialog: () -> Unit,
    onToggleMoreTools: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrevious: (Boolean) -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onQuickSeekDelta: (Float) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    onOpenLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipToPreviousCategory: () -> Unit,
    onSkipToNextCategory: () -> Unit,
    onToggleShuffle: () -> Unit,
    onOpenShuffleSheet: () -> Unit,
    onToggleRepeat: () -> Unit,
    onSelectAutoplayMode: (AutoplayMode) -> Unit,
    onToggleAudioMix: (Boolean, Float) -> Unit,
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
    onDismissQueueUndo: (() -> Unit)?,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenDjStudio: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    onOpenDriveMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val portraitScrollModifier = if (layoutMetrics.needsVerticalScrollFallback && !showInlineQueue) {
        Modifier.verticalScroll(rememberScrollState())
    } else {
        Modifier
    }
    val openInlineQueueMemo = remember(onSetShowInlineQueue) { { onSetShowInlineQueue(true) } }
    val closeInlineQueueMemo = remember(onSetShowInlineQueue) { { onSetShowInlineQueue(false) } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = layoutMetrics.contentMaxWidth)
            .padding(horizontal = layoutMetrics.horizontalPadding)
            .then(portraitScrollModifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        FullPlayerTopHeaderSlot(
            track = track,
            isSheet = isSheet,
            isLandscape = false,
            showInlineQueue = showInlineQueue,
            dynamicPrimaryColor = dynamicPrimaryColor,
            onDismiss = onDismiss,
            onToggleInlineQueue = onToggleInlineQueue,
            onOpenQueue = onOpenQueue,
            onOpenUsbDacDialog = onOpenUsbDacDialog,
            onOpenTagInspector = onOpenTagInspector,
            modifier = Modifier
                .graphicsLayer { alpha = controlsAlphaProvider() }
                .nonArtContentTransition(slideOffsetFraction = -0.05f)
        )

        // Direct GPU-only AnimatedContent without nested SharedTransitionLayout lookahead passes.
        // Eliminates artwork drag frame-by-frame lookahead thrashing and the 800-song inline queue open hitch.
        AnimatedContent(
            targetState = showInlineQueue,
            transitionSpec = {
                if (playerIsReducedMotion) {
                    (ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut)
                        .using(SizeTransform(clip = false) { _, _ -> snap() })
                } else {
                    (fadeIn(animationSpec = tween(durationMillis = 140)) togetherWith
                        fadeOut(animationSpec = tween(durationMillis = 100)))
                        .using(SizeTransform(clip = false) { _, _ -> snap() })
                }
            },
            label = "obsidian_hero_artwork_queue_morph",
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (layoutMetrics.needsVerticalScrollFallback && !showInlineQueue) {
                        Modifier.height(176.dp)
                    } else {
                        Modifier.weight(1f)
                    }
                )
                .padding(top = 2.dp, bottom = 4.dp)
        ) { inlineQueueActive ->
            if (inlineQueueActive) {
                FullPlayerInlineQueueStage(
                    track = track,
                    isPlaying = isPlaying,
                    speed = speed,
                    currentPositionFlow = currentPositionFlow,
                    queueStateHolder = queueStateHolder,
                    isShuffle = isShuffle,
                    shuffleMode = shuffleMode,
                    smartShuffleMode = smartShuffleMode,
                    autoplayMode = autoplayMode,
                    isAudioMixEnabled = isAudioMixEnabled,
                    audioMixDurationSec = audioMixDurationSec,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    isSheet = isSheet,
                    queueUndoLabel = queueUndoLabel,
                    onCloseInlineQueue = closeInlineQueueMemo,
                    onToggleFavorite = onToggleFavorite,
                    onOpenTagInspector = onOpenTagInspector,
                    onToggleAudioMix = onToggleAudioMix,
                    onToggleShuffle = onToggleShuffle,
                    onOpenShuffleSheet = onOpenShuffleSheet,
                    onSelectAutoplayMode = onSelectAutoplayMode,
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
                    onUndoQueueAction = onUndoQueueAction,
                    onDismissQueueUndo = onDismissQueueUndo
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    ArtworkCarousel(
                        currentTrack = track,
                        previousTrack = previousTrack,
                        nextTrack = nextTrack,
                        onPlayNext = onPlayNext,
                        onPlayPrevious = onPlayPrevious,
                        onOpenQueue = openInlineQueueMemo,
                        onOpenTagInspector = onOpenTagInspector,
                        onToggleFavorite = onToggleFavorite,
                        onQuickSeekDelta = onQuickSeekDelta,
                        isFavorite = track.isFavorite,
                        appColors = appColors,
                        isPlaying = isPlaying,
                        dynamicPrimaryColor = dynamicPrimaryColor,
                        loadingType = loadingType,
                        isVisible = isArtworkVisible && !showInlineQueue,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )

                    if (layoutMetrics.showInlineLyricTicker) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                                .graphicsLayer { alpha = controlsAlphaProvider() },
                            contentAlignment = Alignment.Center
                        ) {
                            FullPlayerInlineLyricTickerSlot(
                                trackId = track.id,
                                fallbackLyrics = track.lyrics,
                                liveLyricsFlow = liveLyricsFlow,
                                currentPositionFlow = currentPositionFlow,
                                isPlaying = isPlaying,
                                accentColor = dynamicPrimaryColor,
                                centered = true,
                                onClick = onOpenLyrics,
                                modifier = Modifier
                                    .nonArtContentTransition()
                                    .testTag("port_inline_lyric_ticker")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .graphicsLayer { alpha = controlsAlphaProvider() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FullPlayerTrackMetadataText(
                            track = track,
                            isPlaying = isPlaying,
                            isReducedMotion = playerIsReducedMotion,
                            titleFontSize = layoutMetrics.titleFontSize,
                            subtitleFontSize = layoutMetrics.subtitleFontSize,
                            centered = false,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 2.dp, end = 2.dp)
                        )

                        FullPlayerTrackActionCluster(
                            track = track,
                            isSheet = isSheet,
                            showVolumeDialog = showVolumeDialog,
                            dynamicPrimaryColor = dynamicPrimaryColor,
                            onToggleFavorite = onToggleFavorite,
                            onOpenVolumeDialog = onOpenVolumeDialog,
                            onOpenInlineQueue = openInlineQueueMemo,
                            onOpenQueueTab = onOpenQueue,
                            modifier = Modifier.nonArtContentTransition()
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = controlsAlphaProvider() }
                .nonArtContentTransition(slideOffsetFraction = 0.06f),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            WaveformSeekbar(
                currentPositionFlow = currentPositionFlow,
                durationSeconds = durationSeconds,
                onSeek = onSeek,
                trackId = track,
                waveformHeight = layoutMetrics.waveformHeight,
                activeColor = dynamicPrimaryColor,
                inactiveColor = Color.White.copy(alpha = 0.28f),
                isPlaying = isPlaying,
                playbackSpeed = speed,
                abLoopStartMs = abLoopStartMs,
                abLoopEndMs = abLoopEndMs,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
            )

            Spacer(modifier = Modifier.height(if (layoutMetrics.isCompactHeight) 4.dp else 6.dp))

            FullPlayerTransportBar(
                isPlaying = isPlaying,
                loadingType = loadingType,
                isShuffle = isShuffle,
                shuffleMode = shuffleMode,
                smartShuffleMode = smartShuffleMode,
                autoplayMode = autoplayMode,
                playBtnSize = layoutMetrics.playBtnSize,
                playIconSize = layoutMetrics.playIconSize,
                sideBtnSize = layoutMetrics.sideBtnSize,
                sideIconSize = layoutMetrics.sideIconSize,
                dynamicPrimaryColor = dynamicPrimaryColor,
                isLandscape = false,
                onTogglePlayPause = onTogglePlayPause,
                onPlayNext = onPlayNext,
                onPlayPrevious = onPlayPrevious,
                onSkipToPreviousCategory = onSkipToPreviousCategory,
                onSkipToNextCategory = onSkipToNextCategory,
                onToggleShuffle = onToggleShuffle,
                onOpenShuffleSheet = onOpenShuffleSheet,
                onToggleRepeat = onToggleRepeat
            )

            Spacer(modifier = Modifier.height(if (layoutMetrics.isCompactHeight) 6.dp else 10.dp))

            FullPlayerAudioSpecSlot(
                track = track,
                dynamicPrimaryColor = dynamicPrimaryColor,
                onToggleTools = onToggleMoreTools,
                onOpenUsbDacDialog = onOpenUsbDacDialog
            )

            Spacer(modifier = Modifier.height(if (layoutMetrics.isCompactHeight) 6.dp else 9.dp))

            val visActive = showVisualizerSheet ||
                (backgroundVisualizer && visualizerMasterEnabled && isVisualizerVisibleActive)
            FullPlayerPortraitToolsSection(
                track = track,
                showMoreToolsState = showMoreToolsState,
                playerIsReducedMotion = playerIsReducedMotion,
                visActive = visActive,
                compactWidth = layoutMetrics.isNarrowWidth,
                showDspSheet = showDspSheet,
                showVisualizerSheet = showVisualizerSheet,
                backgroundVisualizer = backgroundVisualizer,
                visualizerMasterEnabled = visualizerMasterEnabled,
                isVisualizerVisibleActive = isVisualizerVisibleActive,
                showCanvasSheet = showCanvasSheet,
                isCanvasEnabled = isCanvasEnabled,
                showTrimmerSheet = showTrimmerSheet,
                speed = speed,
                pitch = pitch,
                sleepTimerMinutes = sleepTimerMinutes,
                abLoopStartMs = abLoopStartMs,
                abLoopEndMs = abLoopEndMs,
                bookmarksFlow = bookmarksFlow,
                dynamicPrimaryColor = dynamicPrimaryColor,
                onOpenDsp = onOpenDsp,
                onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
                onOpenVisualizerSheet = onOpenVisualizerSheet,
                onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
                onOpenCanvasSheet = onOpenCanvasSheet,
                onOpenLyrics = onOpenLyrics,
                onToggleMoreTools = onToggleMoreTools,
                onOpenSpeedSheet = onOpenSpeedSheet,
                onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                onOpenDjStudio = onOpenDjStudio,
                onOpenTrimmerSheet = onOpenTrimmerSheet,
                onCycleAbLoop = onCycleAbLoop,
                onClearAbLoop = onClearAbLoop,
                onOpenBookmarks = onOpenBookmarks,
                onOpenDlnaCast = onOpenDlnaCast,
                onOpenSonicDossier = onOpenSonicDossier,
                onOpenPartyLink = onOpenPartyLink,
                onOpenMasteringStudio = onOpenMasteringStudio,
                onOpenDriveMode = onOpenDriveMode
            )
        }
    }
}

@Composable
private fun FullPlayerPortraitToolsSection(
    track: DownloadedTrack,
    showMoreToolsState: State<Boolean>,
    playerIsReducedMotion: Boolean,
    visActive: Boolean,
    compactWidth: Boolean,
    showDspSheet: Boolean,
    showVisualizerSheet: Boolean,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    showCanvasSheet: Boolean,
    isCanvasEnabled: Boolean,
    showTrimmerSheet: Boolean,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    dynamicPrimaryColor: Color,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenLyrics: () -> Unit,
    onToggleMoreTools: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenDjStudio: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    onOpenDriveMode: () -> Unit
) {
    val derivedToolsMenuOpenState = remember(showMoreToolsState) {
        derivedStateOf { showMoreToolsState.value }
    }
    val isToolsOpen = derivedToolsMenuOpenState.value

    FullPlayerActionCapsule(
        showDspSheet = showDspSheet,
        visActive = visActive,
        showMoreToolsState = derivedToolsMenuOpenState,
        dynamicPrimaryColor = dynamicPrimaryColor,
        compactWidth = compactWidth,
        onOpenDsp = onOpenDsp,
        onOpenVisuals = onOpenVisualizerSheet,
        onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
        onOpenLyrics = onOpenLyrics,
        onToggleMoreTools = onToggleMoreTools,
        modifier = Modifier.padding(bottom = 4.dp)
    )

    // Pure GPU fade avoids per-frame height relayout of ArtworkCarousel's weight(1f) BoxWithConstraints
    AnimatedVisibility(
        visible = isToolsOpen,
        enter = if (playerIsReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeIn
        } else {
            fadeIn(animationSpec = tween(durationMillis = 110))
        },
        exit = if (playerIsReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeOut
        } else {
            fadeOut(animationSpec = tween(durationMillis = 80))
        },
        label = "full_player_tools_drawer_transition"
    ) {
        FullPlayerToolsStripSlot(
            track = track,
            isLandscape = false,
            showDspSheet = showDspSheet,
            showVisualizerSheet = showVisualizerSheet,
            backgroundVisualizer = backgroundVisualizer,
            visualizerMasterEnabled = visualizerMasterEnabled,
            isVisualizerVisibleActive = isVisualizerVisibleActive,
            showCanvasSheet = showCanvasSheet,
            isCanvasEnabled = isCanvasEnabled,
            showTrimmerSheet = showTrimmerSheet,
            speed = speed,
            pitch = pitch,
            sleepTimerMinutes = sleepTimerMinutes,
            abLoopStartMs = abLoopStartMs,
            abLoopEndMs = abLoopEndMs,
            bookmarksFlow = bookmarksFlow,
            dynamicPrimaryColor = dynamicPrimaryColor,
            onOpenDsp = onOpenDsp,
            onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
            onOpenVisualizerSheet = onOpenVisualizerSheet,
            onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
            onOpenCanvasSheet = onOpenCanvasSheet,
            onOpenLyrics = onOpenLyrics,
            onOpenSpeedSheet = onOpenSpeedSheet,
            onOpenSleepTimerSheet = onOpenSleepTimerSheet,
            onOpenDjStudio = onOpenDjStudio,
            onOpenTrimmerSheet = onOpenTrimmerSheet,
            onCycleAbLoop = onCycleAbLoop,
            onClearAbLoop = onClearAbLoop,
            onOpenBookmarks = onOpenBookmarks,
            onOpenDlnaCast = onOpenDlnaCast,
            onOpenSonicDossier = onOpenSonicDossier,
            onOpenPartyLink = onOpenPartyLink,
            onOpenMasteringStudio = onOpenMasteringStudio,
            onOpenDriveMode = onOpenDriveMode,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
        )
    }
}
