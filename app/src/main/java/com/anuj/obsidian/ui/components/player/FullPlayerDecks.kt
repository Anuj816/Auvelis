package com.anuj.obsidian.ui.components.player

import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.ui.unit.IntOffset
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.PlayerControlPrefs
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.AnimatedFavoriteIcon
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.inlineQueueSharedFavorite
import com.anuj.obsidian.ui.animation.nonArtContentTransition
import com.anuj.obsidian.ui.components.ArtworkCarousel
import com.anuj.obsidian.ui.components.ArtworkSkipController
import com.anuj.obsidian.ui.components.FullPlayerActionCapsule
import com.anuj.obsidian.ui.components.FullPlayerAudioSpecPill
import com.anuj.obsidian.ui.components.FullPlayerLayoutMetrics
import com.anuj.obsidian.ui.components.FullPlayerToolsStrip
import com.anuj.obsidian.ui.components.FullPlayerTopHeaderBar
import com.anuj.obsidian.ui.components.FullPlayerTrackMetadataText
import com.anuj.obsidian.ui.components.FullPlayerTransportBar
import com.anuj.obsidian.ui.components.InlineSyncedLyricTicker
import com.anuj.obsidian.ui.components.LyricsPanel
import com.anuj.obsidian.ui.components.MadeByAnujPill
import com.anuj.obsidian.ui.components.TimelineDisplayMode
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.ui.components.launchShareTrackIntent
import com.anuj.obsidian.ui.components.mornye.MornyeActionMenu
import com.anuj.obsidian.ui.components.mornye.MornyeSheetAction
import com.anuj.obsidian.ui.components.mornye.MornyeSquircleArtwork
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.LocalObsidianColors
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.util.BluetoothAudioCodecManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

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
    modifier: Modifier = Modifier,
    plain: Boolean = false,
    textScale: Float = 1f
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
        plain = plain,
        textScale = textScale,
        showPlaceholderWhenEmpty = true,
        onClick = onClick,
        modifier = modifier
    )
}

@Composable
internal fun FullPlayerAudioSpecSlot(
    track: DownloadedTrack,
    dynamicPrimaryColor: Color,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    compact: Boolean = false,
    showAudioSpec: Boolean = true
) {
    if (!showAudioSpec) return
    val usbHardwareStatus by UsbDacOutputManager.hardwareStatus.collectAsStateWithLifecycle()
    val btAudioInfo by BluetoothAudioCodecManager.bluetoothAudioInfo.collectAsStateWithLifecycle()
    FullPlayerAudioSpecPill(
        track = track,
        usbHardwareStatus = usbHardwareStatus,
        btAudioInfo = btAudioInfo,
        dynamicPrimaryColor = dynamicPrimaryColor,
        onOpenTagInspector = onOpenTagInspector,
        onOpenUsbDacDialog = onOpenUsbDacDialog,
        compact = compact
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
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    modifier: Modifier = Modifier,
    showToolsStrip: Boolean = true
) {
    val bookmarksCount by remember(bookmarksFlow) {
        bookmarksFlow.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)

    if (showToolsStrip) FullPlayerToolsStrip(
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
        onOpenTrimmerSheet = onOpenTrimmerSheet,
        onCycleAbLoop = onCycleAbLoop,
        onClearAbLoop = onClearAbLoop,
        onOpenBookmarks = onOpenBookmarks,
        onOpenDlnaCast = onOpenDlnaCast,
        onOpenSonicDossier = onOpenSonicDossier,
        onOpenPartyLink = onOpenPartyLink,
        onOpenMasteringStudio = onOpenMasteringStudio,
        modifier = modifier
    )
}

@Composable
internal fun FullPlayerLandscapeDeck(
    track: DownloadedTrack,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    liveLyricsFlow: StateFlow<String>?,
    lyricsAlternativesFlow: StateFlow<List<LyricsLanguageOption>>? = null,
    selectedLyricsAlternativeIndexFlow: StateFlow<Int>? = null,
    onSelectLyricsAlternative: (Int) -> Unit = {},
    onSelectLyricsAlternativeOption: (LyricsLanguageOption) -> Unit = {},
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
    onSkipToPreviousCategory: () -> Unit,
    onSkipToNextCategory: () -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onQuickSeekDelta: (Float) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    onOpenLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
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
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    modifier: Modifier = Modifier,
    playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs(),
    onPlayerControlPrefsChange: ((PlayerControlPrefs) -> PlayerControlPrefs) -> Unit = {}
) {
    val toggleFavMemo = remember(track, onToggleFavorite) { { onToggleFavorite(track) } }
    val artworkSkipController = remember { ArtworkSkipController() }
    val currentPositionSecondsProvider = remember(currentPositionFlow) { { currentPositionFlow.value } }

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
                    isVisible = isArtworkVisible,
                    skipController = artworkSkipController,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .graphicsLayer {
                            scaleX = playerControlPrefs.artworkScale
                            scaleY = playerControlPrefs.artworkScale
                        }
                )

                if (layoutMetrics.showInlineLyricTicker && playerControlPrefs.showLyricTicker) {
                    Spacer(modifier = Modifier.height(4.dp))
                    PlayerModulePlacementBox(
                        editing = playerControlPrefs.editLayoutMode,
                        baseOffsetX = playerControlPrefs.tickerOffsetX,
                        baseOffsetY = playerControlPrefs.tickerOffsetY,
                        onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(tickerOffsetX = x, tickerOffsetY = y) } }
                    ) {
                    FullPlayerInlineLyricTickerSlot(
                        trackId = track.id,
                        fallbackLyrics = track.lyrics,
                        liveLyricsFlow = liveLyricsFlow,
                        currentPositionFlow = currentPositionFlow,
                        isPlaying = isPlaying,
                        accentColor = dynamicPrimaryColor,
                        centered = true,
                        // Landscape: give the lyric preview a taller area (and larger
                        // text) so it does not feel squeezed under the artwork.
                        textScale = playerControlPrefs.lyricsTextScale *
                            if (layoutMetrics.isShortLandscape) 1.15f else 1.3f,
                        onClick = onOpenLyrics,
                        modifier = Modifier
                            .height(if (layoutMetrics.isShortLandscape) 44.dp else 54.dp)
                            .padding(horizontal = 6.dp)
                            .nonArtContentTransition()
                            .testTag("land_inline_lyric_ticker")
                    )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.metadataOffsetX,
                    baseOffsetY = playerControlPrefs.metadataOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(metadataOffsetX = x, metadataOffsetY = y) } }
                ) {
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
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier
                        .graphicsLayer { alpha = controlsAlphaProvider() }
                        .nonArtContentTransition(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (playerControlPrefs.showFavoriteButton) {
                    Surface(
                        shape = CircleShape,
                        color = if (track.isFavorite) dynamicPrimaryColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
                        modifier = Modifier
                            .size((48f * playerControlPrefs.controlScale).dp)
                            .circularBounceClickable(onClick = toggleFavMemo)
                            .testTag("land_player_favorite")
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            AnimatedFavoriteIcon(
                                isFavorite = track.isFavorite,
                                activeTint = dynamicPrimaryColor,
                                inactiveTint = Color.White.copy(alpha = 0.88f),
                                size = (19f * playerControlPrefs.controlScale).dp
                            )
                        }
                    }
                    }

                    Surface(
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        modifier = Modifier
                            .size((48f * playerControlPrefs.controlScale).dp)
                            .circularBounceClickable(onClick = onOpenQueue)
                            .testTag("land_player_open_queue")
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = "Open Queue",
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size((19f * playerControlPrefs.controlScale).dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (!layoutMetrics.isShortLandscape) {
                    MadeByAnujPill(
                        compact = true,
                        accentColor = dynamicPrimaryColor,
                        modifier = Modifier
                            .graphicsLayer { alpha = controlsAlphaProvider() }
                            .nonArtContentTransition()
                    )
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
                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.transportOffsetX,
                    baseOffsetY = playerControlPrefs.transportOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(transportOffsetX = x, transportOffsetY = y) } }
                ) {
                FullPlayerTransportBar(
                    isPlaying = isPlaying,
                    loadingType = loadingType,
                    isShuffle = isShuffle,
                    shuffleMode = shuffleMode,
                    smartShuffleMode = smartShuffleMode,
                    autoplayMode = autoplayMode,
                    playBtnSize = layoutMetrics.playBtnSize * playerControlPrefs.transportScale,
                    playIconSize = layoutMetrics.playIconSize * playerControlPrefs.transportScale,
                    sideBtnSize = layoutMetrics.sideBtnSize * playerControlPrefs.transportScale,
                    sideIconSize = layoutMetrics.sideIconSize * playerControlPrefs.transportScale,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    isLandscape = true,
                    onTogglePlayPause = onTogglePlayPause,
                    onPlayNext = onPlayNext,
                    onPlayPrevious = onPlayPrevious,
                    onSkipToPreviousCategory = onSkipToPreviousCategory,
                    onSkipToNextCategory = onSkipToNextCategory,
                    onToggleShuffle = onToggleShuffle,
                    onOpenShuffleSheet = onOpenShuffleSheet,
                    onToggleRepeat = onToggleRepeat,
                    skipController = artworkSkipController,
                    currentPositionSecondsProvider = currentPositionSecondsProvider
                )
                }

                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.seekbarOffsetX,
                    baseOffsetY = playerControlPrefs.seekbarOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(seekbarOffsetX = x, seekbarOffsetY = y) } }
                ) {
                WaveformSeekbar(
                    currentPositionFlow = currentPositionFlow,
                    durationSeconds = durationSeconds,
                    onSeek = onSeek,
                    trackId = track,
                    waveformHeight = layoutMetrics.waveformHeight * playerControlPrefs.seekbarScale,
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
                }

                FullPlayerAudioSpecSlot(
                    track = track,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    onOpenTagInspector = onOpenTagInspector,
                    onOpenUsbDacDialog = onOpenUsbDacDialog,
                    showAudioSpec = playerControlPrefs.showAudioSpecPill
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
            onOpenTrimmerSheet = onOpenTrimmerSheet,
            onCycleAbLoop = onCycleAbLoop,
            onClearAbLoop = onClearAbLoop,
            onOpenBookmarks = onOpenBookmarks,
            onOpenDlnaCast = onOpenDlnaCast,
            onOpenSonicDossier = onOpenSonicDossier,
            onOpenPartyLink = onOpenPartyLink,
            onOpenMasteringStudio = onOpenMasteringStudio,
            modifier = Modifier
                .padding(top = 2.dp, bottom = 4.dp)
                .graphicsLayer { alpha = controlsAlphaProvider() }
                .nonArtContentTransition(slideOffsetFraction = 0.06f),
            showToolsStrip = playerControlPrefs.showToolsStrip
        )
    }
}

/**
 * Free-placement wrapper: in edit mode the module can be dragged anywhere
 * (Initial-pass gesture wins over children) and the offset persists in
 * PlayerControlPrefs on drag end. Outside edit mode it is a plain offset box.
 */
@Composable
private fun PlayerModulePlacementBox(
    editing: Boolean,
    baseOffsetX: Float,
    baseOffsetY: Float,
    onPersistOffset: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    // Stable state holders: pointerInput(Unit) keeps the first lambda forever, so
    // keying remember() on the persisted offsets replaced the state instance after
    // every persist while drags kept writing the stale one (freeze/jump glitch).
    val offXState = remember { mutableFloatStateOf(baseOffsetX.coerceIn(-140f, 140f)) }
    val offYState = remember { mutableFloatStateOf(baseOffsetY.coerceIn(-100f, 100f)) }
    val draggingState = remember { mutableStateOf(false) }
    LaunchedEffect(baseOffsetX, baseOffsetY) {
        if (!draggingState.value) {
            offXState.floatValue = baseOffsetX.coerceIn(-140f, 140f)
            offYState.floatValue = baseOffsetY.coerceIn(-100f, 100f)
        }
    }
    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    (offXState.floatValue * density).roundToInt(),
                    (offYState.floatValue * density).roundToInt()
                )
            }
            .then(
                if (editing) {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                } else {
                    Modifier
                }
            )
            .then(
                if (editing) {
                    Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                                val down = downEvent.changes.firstOrNull { it.pressed } ?: continue
                                // Edit mode owns the gesture: children (seekbar scrub,
                                // transport clicks) must not fire while arranging.
                                down.consume()
                                val downId = down.id
                                val downPosition = down.position
                                val startX = offXState.floatValue
                                val startY = offYState.floatValue
                                var dragging = false
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == downId }
                                    if (change == null) {
                                        if (dragging) {
                                            onPersistOffset(offXState.floatValue, offYState.floatValue)
                                            draggingState.value = false
                                        }
                                        break
                                    }
                                    if (!change.pressed) {
                                        if (dragging) {
                                            onPersistOffset(offXState.floatValue, offYState.floatValue)
                                            draggingState.value = false
                                        }
                                        break
                                    }
                                    val dxPx = change.position.x - downPosition.x
                                    val dyPx = change.position.y - downPosition.y
                                    if (!dragging && (dxPx * dxPx + dyPx * dyPx) > viewConfiguration.touchSlop * viewConfiguration.touchSlop) {
                                        dragging = true
                                        draggingState.value = true
                                    }
                                    if (dragging) {
                                        change.consume()
                                        val newX = (startX + dxPx / density).coerceIn(-140f, 140f)
                                        val newY = (startY + dyPx / density).coerceIn(-100f, 100f)
                                        // Quantize to 0.5dp steps: layout passes only
                                        // when the applied offset actually changes.
                                        if (kotlin.math.abs(newX - offXState.floatValue) >= 0.5f || kotlin.math.abs(newY - offYState.floatValue) >= 0.5f) {
                                            offXState.floatValue = newX
                                            offYState.floatValue = newY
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
    ) {
        content()
    }
}

@Composable
internal fun FullPlayerPortraitDeck(
    track: DownloadedTrack,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    liveLyricsFlow: StateFlow<String>?,
    isFetchingLyricsFlow: StateFlow<Boolean>?,
    lyricsStatusHintFlow: StateFlow<String?>?,
    lyricsAlternativesFlow: StateFlow<List<LyricsLanguageOption>>? = null,
    selectedLyricsAlternativeIndexFlow: StateFlow<Int>? = null,
    onSelectLyricsAlternative: (Int) -> Unit = {},
    onSelectLyricsAlternativeOption: (LyricsLanguageOption) -> Unit = {},
    onFetchOnlineLyrics: () -> Unit,
    onSearchCustomLyrics: (String, String) -> Unit,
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
    showMoreToolsState: State<Boolean>,
    playerIsReducedMotion: Boolean,
    appColors: AppThemePalette,
    dynamicPrimaryColor: Color,
    layoutMetrics: FullPlayerLayoutMetrics,
    controlsAlphaProvider: () -> Float,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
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
    onSkipToPreviousCategory: () -> Unit,
    onSkipToNextCategory: () -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onQuickSeekDelta: (Float) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    showInlineLyrics: Boolean,
    onToggleInlineLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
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
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    modifier: Modifier = Modifier,
    playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs(),
    onPlayerControlPrefsChange: ((PlayerControlPrefs) -> PlayerControlPrefs) -> Unit = {}
) {
    val portraitScrollModifier = if (layoutMetrics.needsVerticalScrollFallback && !showInlineQueue && !showInlineLyrics) {
        Modifier.verticalScroll(rememberScrollState())
    } else {
        Modifier
    }
    val openInlineQueueMemo = remember(onSetShowInlineQueue) { { onSetShowInlineQueue(true) } }
    val closeInlineQueueMemo = remember(onSetShowInlineQueue) { { onSetShowInlineQueue(false) } }
    val toggleFavoriteMemo = remember(track, onToggleFavorite) { { onToggleFavorite(track) } }
    val artworkSkipController = remember { ArtworkSkipController() }
    val currentPositionSecondsProvider = remember(currentPositionFlow) { { currentPositionFlow.value } }
    // The output footer anchors the bottom edge like the reference screenshot, so the bottom
    // stack needs no artificial lift; keep a small cushion above the nav inset.
    val showBottomExtras = !layoutMetrics.isUltraCompactHeight &&
        !layoutMetrics.needsVerticalScrollFallback
    // Immersive lyrics: reading further hides the surrounding chrome so the lyrics get the
    // screen; scrolling back up (never down), pressing back, or leaving the lyrics restores it.
    var lyricsChromeHidden by remember(showInlineLyrics) { mutableStateOf(false) }
    BackHandler(enabled = lyricsChromeHidden) { lyricsChromeHidden = false }
    // Real layout collapse (not alpha): the header folds into the top edge and the controls
    // into the bottom edge, so the lyrics stage grows to fill the freed space. Reduced motion
    // snaps instead of springing.
    fun chromeEnter(edge: Alignment.Vertical) = if (playerIsReducedMotion) {
        fadeIn(animationSpec = snap()) + expandVertically(animationSpec = snap(), expandFrom = edge)
    } else {
        fadeIn(animationSpec = ObsidianMotion.Player.FadeEnterSpring) +
            expandVertically(animationSpec = ObsidianMotion.Component.ExpandVerticalSpring, expandFrom = edge)
    }
    fun chromeExit(edge: Alignment.Vertical) = if (playerIsReducedMotion) {
        fadeOut(animationSpec = snap()) + shrinkVertically(animationSpec = snap(), shrinkTowards = edge)
    } else {
        fadeOut(animationSpec = ObsidianMotion.Player.FadeExitSpring) +
            shrinkVertically(animationSpec = ObsidianMotion.Component.ShrinkVerticalSpring, shrinkTowards = edge)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = layoutMetrics.contentMaxWidth)
            .padding(start = layoutMetrics.horizontalPadding, end = layoutMetrics.horizontalPadding, bottom = 8.dp)
            .then(portraitScrollModifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = !lyricsChromeHidden,
            enter = chromeEnter(Alignment.Top),
            exit = chromeExit(Alignment.Top)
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
        }

        // Direct GPU-only AnimatedContent without nested SharedTransitionLayout lookahead passes.
        // Eliminates artwork drag frame-by-frame lookahead thrashing and the 800-song inline queue open hitch.
        val portraitStage = if (showInlineQueue) 1 else if (showInlineLyrics) 2 else 0
        AnimatedContent(
            targetState = portraitStage,
            transitionSpec = {
                if (playerIsReducedMotion) {
                    (ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut)
                        .using(SizeTransform(clip = false) { _, _ -> snap() })
                } else {
                    // Each stage enters along its own axis: the queue pops up over the artwork
                    // (scale + short rise) instead of sliding in like a page; lyrics rise from below.
                    val enter = when (targetState) {
                        1 -> fadeIn(tween(170)) +
                            scaleIn(
                                initialScale = 0.93f,
                                animationSpec = ObsidianMotion.Sheets.OnboardingCardSpring
                            ) +
                            slideInVertically(ObsidianMotion.Player.NonArtSlideOffsetSpring) { it / 14 }
                        2 -> fadeIn(tween(260)) +
                            slideInVertically(ObsidianMotion.Player.NonArtSlideOffsetSpring) { it / 8 }
                        else -> fadeIn(tween(200))
                    }
                    val exit = when (initialState) {
                        1 -> fadeOut(tween(130)) +
                            scaleOut(
                                targetScale = 0.95f,
                                animationSpec = tween(130)
                            )
                        2 -> fadeOut(tween(160)) +
                            slideOutVertically(ObsidianMotion.Player.NonArtSlideOffsetSpring) { -it / 10 }
                        else -> fadeOut(tween(150))
                    }
                    (enter togetherWith exit)
                        .using(SizeTransform(clip = false) { _, _ -> snap() })
                }
            },
            label = "obsidian_hero_stage_morph",
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (layoutMetrics.needsVerticalScrollFallback && !showInlineQueue && !showInlineLyrics) {
                        Modifier.height(176.dp)
                    } else {
                        Modifier.weight(1f)
                    }
                )
                .padding(top = 2.dp, bottom = 4.dp)
        ) { stage ->
            if (stage == 1) {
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
            } else if (stage == 2) {
                // Pull the handle down to close lyrics; the list itself keeps its normal scroll.
                var lyricsPull by remember { mutableFloatStateOf(0f) }
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .pointerInput(onToggleInlineLyrics) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (lyricsPull > 110f) onToggleInlineLyrics()
                                        lyricsPull = 0f
                                    },
                                    onVerticalDrag = { change, delta ->
                                        change.consume()
                                        lyricsPull = (lyricsPull + delta).coerceIn(0f, 220f)
                                    }
                                )
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 3.5.dp)
                                .background(Color.White.copy(alpha = 0.30f), CircleShape)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer {
                                translationY = lyricsPull * 0.5f
                                alpha = 1f - (lyricsPull / 440f).coerceIn(0f, 0.35f)
                            }
                    ) {
                        FullPlayerInlineLyricsSection(
                            track = track,
                            liveLyricsFlow = liveLyricsFlow,
                            isFetchingLyricsFlow = isFetchingLyricsFlow,
                            lyricsStatusHintFlow = lyricsStatusHintFlow,
                            lyricsAlternativesFlow = lyricsAlternativesFlow,
                            selectedLyricsAlternativeIndexFlow = selectedLyricsAlternativeIndexFlow,
                            onSelectLyricsAlternative = onSelectLyricsAlternative,
                            onSelectLyricsAlternativeOption = onSelectLyricsAlternativeOption,
                            currentPositionFlow = currentPositionFlow,
                            isPlaying = isPlaying,
                            speed = speed,
                            onFetchOnlineLyrics = onFetchOnlineLyrics,
                            onSearchCustomLyrics = onSearchCustomLyrics,
                            onSeek = onSeek,
                            onDismiss = onToggleInlineLyrics,
                            onReadingDirectionChanged = { readingDown -> lyricsChromeHidden = readingDown }
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    if (playerControlPrefs.metadataZone == "above") {
                    PlayerModulePlacementBox(
                        editing = playerControlPrefs.editLayoutMode,
                        baseOffsetX = playerControlPrefs.metadataOffsetX,
                        baseOffsetY = playerControlPrefs.metadataOffsetY,
                        onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(metadataOffsetX = x, metadataOffsetY = y) } }
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .graphicsLayer { alpha = controlsAlphaProvider() }
                            .nonArtContentTransition(),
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

                        playerControlPrefs.metadataOrder.forEach { actionId ->
                            when (actionId) {
                                "favorite" -> if (playerControlPrefs.showFavoriteButton) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size((48f * playerControlPrefs.controlScale).dp)
                                .inlineQueueSharedFavorite(track.id)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = if (track.isFavorite) {
                                        "Remove from favorites"
                                    } else {
                                        "Add to favorites"
                                    }
                                }
                                .circularBounceClickable(onClick = toggleFavoriteMemo)
                                .testTag("full_player_favorite_button")
                        ) {
                            AnimatedFavoriteIcon(
                                isFavorite = track.isFavorite,
                                activeTint = Color.White,
                                inactiveTint = Color.White,
                                size = (24f * playerControlPrefs.controlScale).dp
                            )
                        }

                                }
                                "more" -> {
                        Box {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size((48f * playerControlPrefs.controlScale).dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription = "More player tools"
                                    }
                                    .circularBounceClickable(onClick = onToggleMoreTools)
                                    .testTag("full_player_more_tools_button")
                            ) {
                                MoreToolsTriggerIcon(showMoreToolsState)
                            }
                            FullPlayerPortraitMoreToolsSheet(
                                track = track,
                                playerControlPrefs = playerControlPrefs,
                                bookmarksFlow = bookmarksFlow,
                                showMoreToolsState = showMoreToolsState,
                                backgroundVisualizer = backgroundVisualizer,
                                visualizerMasterEnabled = visualizerMasterEnabled,
                                isVisualizerVisibleActive = isVisualizerVisibleActive,
                                speed = speed,
                                pitch = pitch,
                                sleepTimerMinutes = sleepTimerMinutes,
                                abLoopStartMs = abLoopStartMs,
                                abLoopEndMs = abLoopEndMs,
                                onToggleMoreTools = onToggleMoreTools,
                                onOpenDsp = onOpenDsp,
                                onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
                                onOpenVisualizerSheet = onOpenVisualizerSheet,
                                onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
                                onOpenSpeedSheet = onOpenSpeedSheet,
                                onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                                onOpenCanvasSheet = onOpenCanvasSheet,
                                onOpenTrimmerSheet = onOpenTrimmerSheet,
                                onCycleAbLoop = onCycleAbLoop,
                                onOpenBookmarks = onOpenBookmarks,
                                onOpenDlnaCast = onOpenDlnaCast,
                                onOpenSonicDossier = onOpenSonicDossier,
                                onOpenPartyLink = onOpenPartyLink,
                                onOpenMasteringStudio = onOpenMasteringStudio,
                                onToggleShuffle = onToggleShuffle,
                                onToggleRepeat = onToggleRepeat,
                                onOpenVolumeDialog = onOpenVolumeDialog,
                                onOpenUsbDacDialog = onOpenUsbDacDialog
                            )
                        }                                }
                            }
                        }

                    }                    }
                    }

                    if (playerControlPrefs.tickerZone == "above") {
                    PlayerModulePlacementBox(
                        editing = playerControlPrefs.editLayoutMode,
                        baseOffsetX = playerControlPrefs.tickerOffsetX,
                        baseOffsetY = playerControlPrefs.tickerOffsetY,
                        onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(tickerOffsetX = x, tickerOffsetY = y) } }
                    ) {
                    if (layoutMetrics.showInlineLyricTicker && playerControlPrefs.showLyricTicker) {
                        FullPlayerInlineLyricTickerSlot(
                            trackId = track.id,
                            fallbackLyrics = track.lyrics,
                            liveLyricsFlow = liveLyricsFlow,
                            currentPositionFlow = currentPositionFlow,
                            isPlaying = isPlaying,
                            accentColor = dynamicPrimaryColor,
                            centered = true,
                            plain = true,
                            textScale = playerControlPrefs.lyricsTextScale,
                            onClick = onToggleInlineLyrics,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                                .graphicsLayer { alpha = controlsAlphaProvider() }
                                .nonArtContentTransition()
                                .testTag("port_inline_lyric_ticker")
                        )
                    }                    }

                    }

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
                        skipController = artworkSkipController,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .graphicsLayer {
                                scaleX = playerControlPrefs.artworkScale
                                scaleY = playerControlPrefs.artworkScale
                            }
                    )

                    if (playerControlPrefs.metadataZone != "above") {
                    PlayerModulePlacementBox(
                        editing = playerControlPrefs.editLayoutMode,
                        baseOffsetX = playerControlPrefs.metadataOffsetX,
                        baseOffsetY = playerControlPrefs.metadataOffsetY,
                        onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(metadataOffsetX = x, metadataOffsetY = y) } }
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .graphicsLayer { alpha = controlsAlphaProvider() }
                            .nonArtContentTransition(),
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

                        playerControlPrefs.metadataOrder.forEach { actionId ->
                            when (actionId) {
                                "favorite" -> if (playerControlPrefs.showFavoriteButton) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size((48f * playerControlPrefs.controlScale).dp)
                                .inlineQueueSharedFavorite(track.id)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = if (track.isFavorite) {
                                        "Remove from favorites"
                                    } else {
                                        "Add to favorites"
                                    }
                                }
                                .circularBounceClickable(onClick = toggleFavoriteMemo)
                                .testTag("full_player_favorite_button")
                        ) {
                            AnimatedFavoriteIcon(
                                isFavorite = track.isFavorite,
                                activeTint = Color.White,
                                inactiveTint = Color.White,
                                size = (24f * playerControlPrefs.controlScale).dp
                            )
                        }

                                }
                                "more" -> {
                        Box {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size((48f * playerControlPrefs.controlScale).dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription = "More player tools"
                                    }
                                    .circularBounceClickable(onClick = onToggleMoreTools)
                                    .testTag("full_player_more_tools_button")
                            ) {
                                MoreToolsTriggerIcon(showMoreToolsState)
                            }
                            FullPlayerPortraitMoreToolsSheet(
                                track = track,
                                playerControlPrefs = playerControlPrefs,
                                bookmarksFlow = bookmarksFlow,
                                showMoreToolsState = showMoreToolsState,
                                backgroundVisualizer = backgroundVisualizer,
                                visualizerMasterEnabled = visualizerMasterEnabled,
                                isVisualizerVisibleActive = isVisualizerVisibleActive,
                                speed = speed,
                                pitch = pitch,
                                sleepTimerMinutes = sleepTimerMinutes,
                                abLoopStartMs = abLoopStartMs,
                                abLoopEndMs = abLoopEndMs,
                                onToggleMoreTools = onToggleMoreTools,
                                onOpenDsp = onOpenDsp,
                                onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
                                onOpenVisualizerSheet = onOpenVisualizerSheet,
                                onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
                                onOpenSpeedSheet = onOpenSpeedSheet,
                                onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                                onOpenCanvasSheet = onOpenCanvasSheet,
                                onOpenTrimmerSheet = onOpenTrimmerSheet,
                                onCycleAbLoop = onCycleAbLoop,
                                onOpenBookmarks = onOpenBookmarks,
                                onOpenDlnaCast = onOpenDlnaCast,
                                onOpenSonicDossier = onOpenSonicDossier,
                                onOpenPartyLink = onOpenPartyLink,
                                onOpenMasteringStudio = onOpenMasteringStudio,
                                onToggleShuffle = onToggleShuffle,
                                onToggleRepeat = onToggleRepeat,
                                onOpenVolumeDialog = onOpenVolumeDialog,
                                onOpenUsbDacDialog = onOpenUsbDacDialog
                            )
                        }                                }
                            }
                        }

                    }                    }
                    }

                    if (playerControlPrefs.tickerZone != "above") {
                    PlayerModulePlacementBox(
                        editing = playerControlPrefs.editLayoutMode,
                        baseOffsetX = playerControlPrefs.tickerOffsetX,
                        baseOffsetY = playerControlPrefs.tickerOffsetY,
                        onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(tickerOffsetX = x, tickerOffsetY = y) } }
                    ) {
                    if (layoutMetrics.showInlineLyricTicker && playerControlPrefs.showLyricTicker) {
                        FullPlayerInlineLyricTickerSlot(
                            trackId = track.id,
                            fallbackLyrics = track.lyrics,
                            liveLyricsFlow = liveLyricsFlow,
                            currentPositionFlow = currentPositionFlow,
                            isPlaying = isPlaying,
                            accentColor = dynamicPrimaryColor,
                            centered = true,
                            plain = true,
                            textScale = playerControlPrefs.lyricsTextScale,
                            onClick = onToggleInlineLyrics,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                                .graphicsLayer { alpha = controlsAlphaProvider() }
                                .nonArtContentTransition()
                                .testTag("port_inline_lyric_ticker")
                        )
                    }                    }

                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !lyricsChromeHidden,
            enter = chromeEnter(Alignment.Bottom),
            exit = chromeExit(Alignment.Bottom)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = controlsAlphaProvider() }
                    .nonArtContentTransition(slideOffsetFraction = 0.06f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                playerControlPrefs.bottomChromeOrder.forEach { moduleId ->
                    when (moduleId) {
                        "seekbar" -> {
                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.seekbarOffsetX,
                    baseOffsetY = playerControlPrefs.seekbarOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(seekbarOffsetX = x, seekbarOffsetY = y) } }
                ) {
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
                    thinLine = true,
                    displayMode = TimelineDisplayMode.REMAINING_TOTAL,
                    centerContent = if (layoutMetrics.isUltraCompactHeight) {
                        null
                    } else {
                        {
                            FullPlayerAudioSpecSlot(
                                track = track,
                                dynamicPrimaryColor = dynamicPrimaryColor,
                                onOpenTagInspector = onOpenTagInspector,
                                onOpenUsbDacDialog = onOpenUsbDacDialog,
                                compact = true,
                                showAudioSpec = playerControlPrefs.showAudioSpecPill
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                )                }


                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        "transport" -> {
                            Spacer(modifier = Modifier.height(6.dp))

                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.transportOffsetX,
                    baseOffsetY = playerControlPrefs.transportOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(transportOffsetX = x, transportOffsetY = y) } }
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
                    isLandscape = false,
                    onTogglePlayPause = onTogglePlayPause,
                    onPlayNext = onPlayNext,
                    onPlayPrevious = onPlayPrevious,
                    onSkipToPreviousCategory = onSkipToPreviousCategory,
                    onSkipToNextCategory = onSkipToNextCategory,
                    onToggleShuffle = onToggleShuffle,
                    onOpenShuffleSheet = onOpenShuffleSheet,
                    onToggleRepeat = onToggleRepeat,
                    showShuffle = false,
                    showRepeat = false,
                    skipController = artworkSkipController,
                    currentPositionSecondsProvider = currentPositionSecondsProvider
                )                }

                        }
                        "volume" -> {
                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.volumeOffsetX,
                    baseOffsetY = playerControlPrefs.volumeOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(volumeOffsetX = x, volumeOffsetY = y) } }
                ) {
                if (showBottomExtras && playerControlPrefs.showVolumeRow) {
                    FullPlayerVolumeRow(modifier = Modifier.padding(top = 10.dp))
                }                }

                        }
                        "capsule" -> {
                            Spacer(modifier = Modifier.height(if (layoutMetrics.isCompactHeight) 10.dp else 14.dp))

                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.capsuleOffsetX,
                    baseOffsetY = playerControlPrefs.capsuleOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(capsuleOffsetX = x, capsuleOffsetY = y) } }
                ) {
                FullPlayerActionCapsule(
                    isSheet = isSheet,
                    showInlineQueue = showInlineQueue,
                    showInlineLyrics = showInlineLyrics,
                    compactWidth = layoutMetrics.isNarrowWidth,
                    buttonOrder = playerControlPrefs.capsuleOrder,
                    buttonScale = when (playerControlPrefs.capsuleButtonSize) {
                        "compact" -> 0.8f
                        "large" -> 1.25f
                        "xlarge" -> 1.45f
                        else -> 1f
                    },
                    onOpenLyrics = onToggleInlineLyrics,
                    onOpenDsp = onOpenDsp,
                    onToggleInlineQueue = onToggleInlineQueue
                )                }

                        }
                        "footer" -> {
                PlayerModulePlacementBox(
                    editing = playerControlPrefs.editLayoutMode,
                    baseOffsetX = playerControlPrefs.footerOffsetX,
                    baseOffsetY = playerControlPrefs.footerOffsetY,
                    onPersistOffset = { x, y -> onPlayerControlPrefsChange { it.copy(footerOffsetX = x, footerOffsetY = y) } }
                ) {
                if (showBottomExtras && playerControlPrefs.showOutputFooter) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FullPlayerOutputFooter()
                }                }

                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SleekVolumeSlider(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    // No spring here: the thumb and fill must track the finger/system volume instantly.
    val shownFraction = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(28.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        onFractionChange((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        onFractionChange((change.position.x / size.width.toFloat()).coerceIn(0f, 1f))
                    }
                )
            }
            .semantics {
                contentDescription = "Media volume"
                progressBarRangeInfo = ProgressBarRangeInfo(shownFraction, 0f..1f)
                setProgress { target ->
                    onFractionChange(target.coerceIn(0f, 1f))
                    true
                }
            }
            .drawBehind {
                // Same single-line language as the song's time teller: rail plus filled span, no knob.
                val trackHeight = 4.dp.toPx()
                val centerY = size.height / 2f
                val radius = trackHeight / 2f
                val corner = CornerRadius(radius, radius)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.16f),
                    topLeft = Offset(0f, centerY - radius),
                    size = Size(size.width, trackHeight),
                    cornerRadius = corner
                )
                val filled = (size.width * shownFraction).coerceIn(0f, size.width)
                if (filled > 0f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.88f),
                        topLeft = Offset(0f, centerY - radius),
                        size = Size(filled, trackHeight),
                        cornerRadius = corner
                    )
                }
            }
    )
}

@Composable
private fun FullPlayerVolumeRow(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVolume = remember(audioManager) {
        runCatching { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrNull()?.coerceAtLeast(1) ?: 15
    }
    var volumeLevel by remember(audioManager, maxVolume) {
        mutableFloatStateOf(
            (runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 0)
                .toFloat()
                .coerceIn(0f, maxVolume.toFloat())
        )
    }
    DisposableEffect(context, audioManager, maxVolume) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action == "android.media.VOLUME_CHANGED_ACTION") {
                    volumeLevel = (runCatching {
                        audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)
                    }.getOrNull() ?: 0).toFloat().coerceIn(0f, maxVolume.toFloat())
                }
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        val registered = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.isSuccess
        onDispose {
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    val applyVolume: (Float) -> Unit = { requested ->
        val clamped = requested.coerceIn(0f, maxVolume.toFloat())
        volumeLevel = clamped
        runCatching {
            audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, clamped.roundToInt(), 0)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.VolumeDown,
            contentDescription = "Lower volume",
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier
                .size(16.dp)
                .clickable { applyVolume(volumeLevel - 1f) }
        )
        SleekVolumeSlider(
            fraction = volumeLevel / maxVolume.toFloat(),
            onFractionChange = { fraction -> applyVolume(fraction * maxVolume) },
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .testTag("full_player_volume_slider")
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = "Raise volume",
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier
                .size(16.dp)
                .clickable { applyVolume(volumeLevel + 1f) }
        )
    }
}

@Composable
private fun FullPlayerOutputFooter(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val usbStatus by UsbDacOutputManager.hardwareStatus.collectAsStateWithLifecycle()
    val btAudioInfo by BluetoothAudioCodecManager.bluetoothAudioInfo.collectAsStateWithLifecycle()
    // Route changes (unplug, unpair, BT handoff) don't always update the codec flows; refresh on them.
    var routeRevision by remember { mutableFloatStateOf(0f) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) routeRevision += 1f
            }
        }
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.isSuccess
        onDispose {
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    // Always resolve the real routed device; the codec flows only decide when to re-read it.
    val outputName = remember(audioManager, btAudioInfo, usbStatus, routeRevision) {
        resolveOutputDeviceName(audioManager)
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Cast,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = "Playing on $outputName",
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Name of the device actually serving media right now, straight from the audio system. */
private fun resolveOutputDeviceName(audioManager: AudioManager?): String {
    val am = audioManager ?: return "this device"
    val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            am.getAudioDevicesForAttributes(attributes).firstOrNull()
        }.getOrNull()
    } else {
        null
    } ?: runCatching {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.isSink }
            .minByOrNull { outputDevicePriority(it.type) }
    }.getOrNull()
    return routed?.productName?.toString()?.trim().orEmpty().ifBlank { "this device" }
}

private fun outputDevicePriority(type: Int): Int = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 0
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 1
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> 2
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 9
    else -> 5
}

@Composable
private fun MoreToolsTriggerIcon(showMoreToolsState: State<Boolean>) {
    // Reads the menu state here so opening the popover recomposes only this icon, not the whole deck.
    Icon(
        imageVector = if (showMoreToolsState.value) Icons.Default.Close else Icons.Default.MoreHoriz,
        contentDescription = null,
        tint = Color.White,
        modifier = Modifier.size(24.dp)
    )
}

@Composable
private fun FullPlayerPortraitMoreToolsSheet(
    track: DownloadedTrack,
    bookmarksFlow: Flow<List<TrackBookmarkEntity>>,
    showMoreToolsState: State<Boolean>,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    onToggleMoreTools: () -> Unit,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onOpenVolumeDialog: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs()
) {
    if (!showMoreToolsState.value) return
    val context = LocalContext.current
    val bookmarksCount by remember(bookmarksFlow) {
        bookmarksFlow.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)
    val visSwitchOn = backgroundVisualizer && visualizerMasterEnabled && isVisualizerVisibleActive
    val timerLabel = when {
        sleepTimerMinutes == -1 -> "END"
        sleepTimerMinutes != null && sleepTimerMinutes > 0 -> "${sleepTimerMinutes}m"
        else -> "TIMER"
    }
    val speedLabel = remember(speed, pitch) {
        if (pitch != 1.0f) "${speed}x • ${pitch}p" else "${speed}x"
    }
    val abLabel = when {
        abLoopStartMs != null && abLoopEndMs != null -> "A⇄B ON"
        abLoopStartMs != null -> "SET B"
        else -> "A-B LOOP"
    }
    val bookmarksLabel = if (bookmarksCount > 0) "MARKS ($bookmarksCount)" else "MARKS"
    val title = remember(track.title) { track.title.ifBlank { "Untitled Track" } }
    val subtitle = remember(track.artist, track.album) {
        val cleanArtist = track.artist.trim()
        val cleanAlbum = track.album.trim()
        when {
            cleanArtist.isNotEmpty() && cleanAlbum.isNotEmpty() -> "$cleanArtist  •  $cleanAlbum"
            cleanArtist.isNotEmpty() -> cleanArtist
            cleanAlbum.isNotEmpty() -> cleanAlbum
            else -> "Unknown Artist"
        }
    }
    val dismissThen = remember(showMoreToolsState, onToggleMoreTools) {
        { action: () -> Unit ->
            if (showMoreToolsState.value) onToggleMoreTools()
            action()
        }
    }
    val actions = remember(
        visSwitchOn,
        speedLabel,
        timerLabel,
        abLabel,
        bookmarksLabel,
        dismissThen,
        context,
        track,
        onToggleBackgroundVisualizer,
        onOpenVisualizerSheet,
        onOpenImmersiveVisualizer,
        onOpenDsp,
        onOpenSpeedSheet,
        onOpenSleepTimerSheet,
        onOpenCanvasSheet,
        onOpenTrimmerSheet,
        onCycleAbLoop,
        onOpenBookmarks,
        onOpenDlnaCast,
        onOpenSonicDossier,
        onOpenPartyLink,
        onOpenMasteringStudio,
        onToggleShuffle,
        onToggleRepeat,
        onOpenVolumeDialog,
        onOpenUsbDacDialog
    ) {
        listOf(
            MornyeSheetAction(
                label = if (visSwitchOn) "VIS ON" else "VIS OFF",
                icon = Icons.Default.Waves,
                testTag = "full_player_vis_switch_pill",
                group = "Visual",
                onClick = { dismissThen(onToggleBackgroundVisualizer) }
            ),
            MornyeSheetAction(
                label = "VIS PRESETS",
                icon = Icons.Default.Tune,
                testTag = "full_player_visualizer_button",
                group = "Visual",
                onClick = { dismissThen(onOpenVisualizerSheet) }
            ),
            MornyeSheetAction(
                label = "FULL VIS",
                icon = Icons.Default.Fullscreen,
                testTag = "full_player_immersive_visualizer_btn",
                group = "Visual",
                onClick = { dismissThen(onOpenImmersiveVisualizer) }
            ),
            MornyeSheetAction(
                label = "DSP",
                icon = Icons.Default.Tune,
                testTag = "full_player_dsp_button",
                group = "Audio",
                onClick = { dismissThen(onOpenDsp) }
            ),
            MornyeSheetAction(
                label = speedLabel,
                icon = Icons.Default.Speed,
                testTag = "full_player_speed_button",
                group = "Audio",
                onClick = { dismissThen(onOpenSpeedSheet) }
            ),
            MornyeSheetAction(
                label = timerLabel,
                icon = Icons.Default.Bedtime,
                testTag = "full_player_timer_button",
                group = "Audio",
                onClick = { dismissThen(onOpenSleepTimerSheet) }
            ),
            MornyeSheetAction(
                label = "CANVAS",
                icon = Icons.Default.AutoAwesome,
                testTag = "full_player_canvas_button",
                group = "Studio",
                onClick = { dismissThen(onOpenCanvasSheet) }
            ),
            MornyeSheetAction(
                label = "CUTTER",
                icon = Icons.Default.ContentCut,
                testTag = "full_player_cutter_button",
                group = "Studio",
                onClick = { dismissThen(onOpenTrimmerSheet) }
            ),
            MornyeSheetAction(
                label = abLabel,
                icon = Icons.Default.RepeatOne,
                testTag = "full_player_ab_loop_button",
                group = "Studio",
                onClick = { dismissThen(onCycleAbLoop) }
            ),
            MornyeSheetAction(
                label = bookmarksLabel,
                icon = Icons.Default.LibraryMusic,
                testTag = "full_player_bookmarks_button",
                group = "Studio",
                onClick = { dismissThen(onOpenBookmarks) }
            ),
            MornyeSheetAction(
                label = "DLNA CAST",
                icon = Icons.Default.Cast,
                testTag = "full_player_dlna_cast_button",
                group = "Connect",
                onClick = { dismissThen(onOpenDlnaCast) }
            ),
            MornyeSheetAction(
                label = "SONIC RADIO",
                icon = Icons.Default.AutoAwesome,
                testTag = "full_player_sonic_radio_button",
                group = "Connect",
                onClick = { dismissThen(onOpenSonicDossier) }
            ),
            MornyeSheetAction(
                label = "PARTY LINK",
                icon = Icons.Default.Waves,
                testTag = "full_player_party_link_button",
                group = "Connect",
                onClick = { dismissThen(onOpenPartyLink) }
            ),
            MornyeSheetAction(
                label = "MASTER LAB",
                icon = Icons.Default.GraphicEq,
                testTag = "full_player_mastering_lab_button",
                group = "Connect",
                onClick = { dismissThen(onOpenMasteringStudio) }
            ),
            MornyeSheetAction(
                label = "SHUFFLE",
                icon = Icons.Default.Shuffle,
                testTag = "full_player_shuffle",
                group = "Queue",
                onClick = { dismissThen(onToggleShuffle) }
            ),
            MornyeSheetAction(
                label = "REPEAT",
                icon = Icons.Default.Repeat,
                testTag = "full_player_repeat",
                group = "Queue",
                onClick = { dismissThen(onToggleRepeat) }
            ),
            MornyeSheetAction(
                label = "VOLUME",
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                testTag = "full_player_volume_button",
                group = "Output",
                onClick = { dismissThen(onOpenVolumeDialog) }
            ),
            MornyeSheetAction(
                label = "USB DAC",
                icon = Icons.Default.Usb,
                testTag = "full_player_usb_dac_button",
                group = "Output",
                onClick = { dismissThen(onOpenUsbDacDialog) }
            ),
            MornyeSheetAction(
                label = "SHARE",
                icon = Icons.Default.Share,
                testTag = "full_player_share_button",
                group = "Output",
                onClick = {
                    dismissThen { launchShareTrackIntent(context, track) }
                }
            )
        )
    }

    FullPlayerMoreToolsMenu(
        playerControlPrefs = playerControlPrefs,
        title = title,
        subtitle = subtitle,
        artworkModel = track,
        actions = actions,
        onDismiss = onToggleMoreTools
    )
}

@Composable
private fun FullPlayerMoreToolsMenu(
    title: String,
    subtitle: String,
    artworkModel: Any?,
    actions: List<MornyeSheetAction>,
    onDismiss: () -> Unit,
    playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs()
) {
    // Restored pre-popup-menu presentation: dark Mornye glass popover (translucent
    // gradient fill + blurred artwork backdrop + edge sheen), narrower than the
    // opaque elevated dropdown it replaced.
    MornyeActionMenu(
        expanded = true,
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        artworkModel = artworkModel,
        actions = actions,
        glassMenuBlur = playerControlPrefs.glassMenuBlur
    )
}

/**
 * Inline lyrics stage: the same LyricsPanel the modal sheet hosts, embedded in the player so
 * opening lyrics no longer leaves the Now Playing surface. All sheet options stay available.
 */
@Composable
private fun FullPlayerInlineLyricsSection(
    track: DownloadedTrack,
    liveLyricsFlow: StateFlow<String>?,
    isFetchingLyricsFlow: StateFlow<Boolean>?,
    lyricsStatusHintFlow: StateFlow<String?>?,
    lyricsAlternativesFlow: StateFlow<List<LyricsLanguageOption>>? = null,
    selectedLyricsAlternativeIndexFlow: StateFlow<Int>? = null,
    onSelectLyricsAlternative: (Int) -> Unit = {},
    onSelectLyricsAlternativeOption: (LyricsLanguageOption) -> Unit = {},
    currentPositionFlow: StateFlow<Float>,
    isPlaying: Boolean,
    speed: Float,
    onFetchOnlineLyrics: () -> Unit,
    onSearchCustomLyrics: (String, String) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    onDismiss: () -> Unit,
    onReadingDirectionChanged: ((Boolean) -> Unit)? = null
) {
    // remember() must run unconditionally; only the fallback flows are remembered here.
    val fallbackLyrics = remember { MutableStateFlow("") }
    val fallbackFetching = remember { MutableStateFlow(false) }
    val fallbackHint = remember { MutableStateFlow<String?>(null) }
    val lyricsOverride by (liveLyricsFlow ?: fallbackLyrics).collectAsStateWithLifecycle()
    val isFetching by (isFetchingLyricsFlow ?: fallbackFetching).collectAsStateWithLifecycle()
    val statusHint by (lyricsStatusHintFlow ?: fallbackHint).collectAsStateWithLifecycle()
    val fallbackAlternatives = remember { MutableStateFlow<List<LyricsLanguageOption>>(emptyList()) }
    val fallbackSelectedIndex = remember { MutableStateFlow(0) }
    val languageOptions by (lyricsAlternativesFlow ?: fallbackAlternatives).collectAsStateWithLifecycle()
    val selectedLanguageIndex by (selectedLyricsAlternativeIndexFlow ?: fallbackSelectedIndex).collectAsStateWithLifecycle()
    LyricsPanel(
        track = track,
        lyricsOverride = lyricsOverride,
        currentPositionFlow = currentPositionFlow,
        isPlaying = isPlaying,
        playbackSpeed = speed,
        isFetchingOnline = isFetching,
        lyricsStatusHint = statusHint,
        languageOptions = languageOptions,
        selectedLanguageIndex = selectedLanguageIndex,
        onSelectLanguageIndex = onSelectLyricsAlternative,
        onSelectLanguageOption = onSelectLyricsAlternativeOption,
        onFetchOnlineLyrics = onFetchOnlineLyrics,
        onSearchCustomLyrics = onSearchCustomLyrics,
        onSeek = onSeek,
        onDismiss = onDismiss,
        modifier = Modifier
            .fillMaxSize()
            .testTag("full_player_inline_lyrics_panel"),
        embedded = true,
        onReadingDirectionChanged = onReadingDirectionChanged
    )
}
