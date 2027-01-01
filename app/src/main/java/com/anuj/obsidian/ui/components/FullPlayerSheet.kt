package com.anuj.obsidian.ui.components

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.model.PlayerControlPrefs
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.JankStateTag
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.components.player.BackgroundVisualizerLayer
import com.anuj.obsidian.ui.components.player.FullPlayerAmbientBackdrop
import com.anuj.obsidian.ui.components.player.FullPlayerLandscapeDeck
import com.anuj.obsidian.ui.components.player.FullPlayerOverlaysSlot
import com.anuj.obsidian.ui.components.player.FullPlayerPortraitDeck
import com.anuj.obsidian.ui.components.player.FullPlayerQueueStateHolder
import com.anuj.obsidian.ui.components.player.FullPlayerSettingsSlice
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.util.ArtworkPaletteCache
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Composable
fun FullPlayerSheet(
    track: DownloadedTrack?,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    isPlaying: Boolean,
    currentPositionFlow: StateFlow<Float>,
    durationSeconds: Int,
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode = AdvancedShuffleMode.SHUFFLE_OFF,
    smartShuffleMode: ShuffleMode = ShuffleMode.OFF,
    autoplayMode: AutoplayMode,
    speed: Float,
    pitch: Float = 1.0f,
    loadingType: PlaybackLoadingType = PlaybackLoadingType.NONE,
    onVerticalDrag: (Float) -> Unit = {},
    onVerticalDragEnd: (Float) -> Unit = {},
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrevious: (Boolean) -> Unit,
    onSkipToNextCategory: () -> Unit = {},
    onSkipToPreviousCategory: () -> Unit = {},
    onSeek: (Float, Boolean) -> Unit,
    onToggleShuffle: () -> Unit,
    onSelectShuffleMode: (AdvancedShuffleMode) -> Unit = {},
    onSelectSmartShuffleMode: (ShuffleMode) -> Unit = {},
    onLongToggleShuffle: () -> Unit = {},
    onToggleRepeat: () -> Unit,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onSpeedChange: (Float) -> Unit = {},
    onPitchChange: (Float) -> Unit = {},
    onCycleSpeed: () -> Unit = {},
    onOpenQueue: () -> Unit = {},
    onSelectAutoplayMode: (AutoplayMode) -> Unit = {},
    isSheet: Boolean = true,
    sleepTimerMinutes: Int? = null,
    onSetSleepTimer: (Int) -> Unit = {},
    onCancelSleepTimer: () -> Unit = {},
    initialVisualizerPresetId: Int = 3,
    initialBackgroundVisualizer: Boolean = false,
    initialVisualizerAlpha: Float = 1.0f,
    initialVisualizerCycleMode: String = "off",
    initialVisualizerColorMode: String = "ORIGINAL",
    onSaveVisualizerSettings: (presetId: Int, bgEnabled: Boolean, alpha: Float) -> Unit = { _, _, _ -> },
    onSaveVisualizerCycleMode: (String) -> Unit = {},
    onSaveVisualizerColorMode: (String) -> Unit = {},
    initialDynamicCanvasEnabled: Boolean = false,
    initialDynamicCanvasPreset: String = "cosmic_nebula",
    initialDynamicCanvasAlpha: Float = 0.85f,
    onSaveDynamicCanvasSettings: (enabled: Boolean, preset: String, alpha: Float) -> Unit = { _, _, _ -> },
    onOpenImmersiveVisualizer: () -> Unit = {},
    onClosePlayer: () -> Unit = {},
    queueEntries: List<QueueEntry> = emptyList(),
    upcomingEntries: List<QueueEntry> = emptyList(),
    isAudioMixEnabled: Boolean = false,
    audioMixDurationSec: Float = 6.0f,
    playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs(),
    onPlayerControlPrefsChange: ((PlayerControlPrefs) -> PlayerControlPrefs) -> Unit = {},
    onToggleAudioMix: (Boolean, Float) -> Unit = { _, _ -> },
    onPlayQueueIndex: (Int) -> Unit = {},
    onPlayUpcomingTrack: (DownloadedTrack) -> Unit = {},
    onMoveQueueTrack: (Int, Int) -> Unit = { _, _ -> },
    onReorderUpcomingTrack: (Int, Int) -> Unit = { _, _ -> },
    onCommitQueueOrder: (List<QueueEntry>) -> Unit = {},
    onCommitUpcomingOrder: (List<QueueEntry>) -> Unit = {},
    onRemoveQueueTrack: (Int) -> Unit = {},
    onRemoveQueueEntries: ((Set<String>) -> Unit)? = null,
    onClearAllQueue: () -> Unit = {},
    onReshuffleQueue: (() -> Unit)? = null,
    queueUndoLabel: String? = null,
    onUndoQueueAction: (() -> Unit)? = null,
    onDismissQueueUndo: (() -> Unit)? = null,
    abLoopStartMs: Long? = null,
    abLoopEndMs: Long? = null,
    onSetLoopA: () -> Unit = {},
    onSetLoopB: () -> Unit = {},
    onClearAbLoop: () -> Unit = {},
    bookmarksFlow: Flow<List<TrackBookmarkEntity>> = flowOf(emptyList()),
    onAddBookmark: () -> Unit = {},
    onJumpToBookmark: (TrackBookmarkEntity) -> Unit = {},
    onDeleteBookmark: (TrackBookmarkEntity) -> Unit = {},
    liveLyricsFlow: StateFlow<String>? = null,
    isFetchingLyricsFlow: StateFlow<Boolean>? = null,
    lyricsStatusHintFlow: StateFlow<String?>? = null,
    lyricsAlternativesFlow: StateFlow<List<LyricsLanguageOption>>? = null,
    selectedLyricsAlternativeIndexFlow: StateFlow<Int>? = null,
    onSelectLyricsAlternative: (Int) -> Unit = {},
    onSelectLyricsAlternativeOption: (LyricsLanguageOption) -> Unit = {},
    onFetchOnlineLyrics: () -> Unit = {},
    onSearchCustomLyrics: (String, String) -> Unit = { _, _ -> },
    suspendVisualizerGl: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (track == null) return
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors

    // Isolate queue mutations in a stable holder so background queue changes never recompose
    // ArtworkCarousel, WaveformSeekbar, or FullPlayerTransportBar when the inline queue is closed.
    val queueStateHolder = remember { FullPlayerQueueStateHolder(queueEntries, upcomingEntries) }
    SideEffect {
        if (queueStateHolder.queueEntries !== queueEntries) {
            queueStateHolder.queueEntries = queueEntries
        }
        if (queueStateHolder.upcomingEntries !== upcomingEntries) {
            queueStateHolder.upcomingEntries = upcomingEntries
        }
    }

    val initialCached = remember(track.id) {
        try {
            ArtworkPaletteCache.getCachedColors(track)
        } catch (e: Throwable) {
            Log.w("FullPlayerSheet", "getCachedColors failed for track=${track.id}: ${e.message}")
            null
        }
    }
    // Kept across track changes (no track.id key) so the palette can glide instead of resetting.
    var extractedPrimary by remember {
        mutableStateOf(initialCached?.primary ?: appColors.primary)
    }
    var extractedSecondary by remember {
        mutableStateOf(initialCached?.secondary ?: appColors.secondary)
    }
    var extractedBackground by remember {
        mutableStateOf(initialCached?.background ?: appColors.background)
    }
    // Slow palette crossfade on song change / swipe: nothing new is rendered instantly.
    val dynamicPrimaryColor by androidx.compose.animation.animateColorAsState(
        targetValue = extractedPrimary,
        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Player.ColorExtractTween,
        label = "dynamic_primary_color"
    )
    val dynamicSecondaryColor by androidx.compose.animation.animateColorAsState(
        targetValue = extractedSecondary,
        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Player.ColorExtractTween,
        label = "dynamic_secondary_color"
    )
    val dynamicBackgroundColor by androidx.compose.animation.animateColorAsState(
        targetValue = extractedBackground,
        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Player.ColorExtractTween,
        label = "dynamic_background_color"
    )

    var showSpeedSheet by remember { mutableStateOf(false) }
    var showDspSheet by remember { mutableStateOf(false) }
    var showVolumeDialog by remember { mutableStateOf(false) }
    var showVisualizerSheet by remember { mutableStateOf(false) }
    var showShuffleSheet by remember { mutableStateOf(false) }
    var showCanvasSheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showTrimmerSheet by remember { mutableStateOf(false) }
    var showUsbDacDialog by remember { mutableStateOf(false) }
    var showDlnaCastSheet by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var showSonicDossierSheet by remember { mutableStateOf(false) }
    var showPartyLinkSheet by remember { mutableStateOf(false) }
    var showMasteringStudioSheet by remember { mutableStateOf(false) }
    val showMoreToolsState = remember { mutableStateOf(false) }
    val derivedMoreToolsState = remember { androidx.compose.runtime.derivedStateOf { showMoreToolsState.value } }
    var showInlineQueue by remember { mutableStateOf(false) }
    var showInlineLyrics by remember { mutableStateOf(false) }
    val toggleInlineLyrics = remember {
        {
            showInlineLyrics = !showInlineLyrics
            if (showInlineLyrics) showInlineQueue = false
        }
    }

    val settings by remember {
        ObsidianApplication.repository.settings
            .map { s ->
                FullPlayerSettingsSlice(
                    dynamicCanvasEnabled = s.dynamicCanvasEnabled,
                    dynamicCanvasPreset = s.dynamicCanvasPreset,
                    dynamicCanvasAlpha = s.dynamicCanvasAlpha,
                    visualizerBackgroundMode = s.visualizerBackgroundMode,
                    lastVisualizerPresetId = s.lastVisualizerPresetId,
                    backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                    visualizerAlpha = s.visualizerAlpha,
                    visualizerColorMode = s.visualizerColorMode,
                    visualizerCycleMode = s.visualizerCycleMode,
                    visualizerMasterEnabled = s.visualizerMasterEnabled,
                    visualizerAboveChrome = s.visualizerAboveChrome,
                    visualizerPerformanceMode = s.visualizerPerformanceMode,
                    visualizerFpsLimit = s.visualizerFpsLimit,
                    playerControlsFadeEnabled = s.playerControlsFadeEnabled,
                    playerControlsFadeOpacity = s.playerControlsFadeOpacity
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = ObsidianApplication.repository.settings.value.let { s ->
            FullPlayerSettingsSlice(
                dynamicCanvasEnabled = s.dynamicCanvasEnabled,
                dynamicCanvasPreset = s.dynamicCanvasPreset,
                dynamicCanvasAlpha = s.dynamicCanvasAlpha,
                visualizerBackgroundMode = s.visualizerBackgroundMode,
                lastVisualizerPresetId = s.lastVisualizerPresetId,
                backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                visualizerAlpha = s.visualizerAlpha,
                visualizerColorMode = s.visualizerColorMode,
                visualizerCycleMode = s.visualizerCycleMode,
                visualizerMasterEnabled = s.visualizerMasterEnabled,
                visualizerAboveChrome = s.visualizerAboveChrome,
                visualizerPerformanceMode = s.visualizerPerformanceMode,
                visualizerFpsLimit = s.visualizerFpsLimit,
                playerControlsFadeEnabled = s.playerControlsFadeEnabled,
                playerControlsFadeOpacity = s.playerControlsFadeOpacity
            )
        }
    )

    val playerIsReducedMotionFlag by remember {
        DevicePerformanceManager.budgetFlow
            .map { it.isReducedMotion }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = DevicePerformanceManager.currentBudget.isReducedMotion)
    val playerIsReducedMotion = LocalReducedMotion.current || playerIsReducedMotionFlag

    var isCanvasEnabled by remember(initialDynamicCanvasEnabled, settings.dynamicCanvasEnabled) {
        mutableStateOf(settings.dynamicCanvasEnabled)
    }
    var canvasPreset by remember(initialDynamicCanvasPreset, settings.dynamicCanvasPreset) {
        mutableStateOf(settings.dynamicCanvasPreset)
    }
    var canvasAlpha by remember(initialDynamicCanvasAlpha, settings.dynamicCanvasAlpha) {
        mutableFloatStateOf(settings.dynamicCanvasAlpha.coerceIn(0.15f, 1.0f))
    }

    LaunchedEffect(track.id, settings.visualizerBackgroundMode) {
        if (settings.visualizerBackgroundMode == "fixed") {
            extractedPrimary = appColors.primary
            extractedSecondary = appColors.secondary
            extractedBackground = appColors.background
        } else {
            val cached = runCatching { ArtworkPaletteCache.getCachedColors(track) }.getOrNull()
            if (cached != null) {
                extractedPrimary = cached.primary
                extractedSecondary = cached.secondary
                extractedBackground = cached.background
            } else {
                try {
                    val colors = ArtworkPaletteCache.extractColors(
                        context = context,
                        track = track,
                        fallbackPrimary = appColors.primary,
                        fallbackSecondary = appColors.secondary,
                        fallbackBackground = Color.Black
                    )
                    extractedPrimary = colors.primary
                    extractedSecondary = colors.secondary
                    extractedBackground = colors.background
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ObsidianCrashLogger.logException(e, "FullPlayerSheet.extractColors")
                }
            }
        }
    }

    // Warm the next track's palette so a skip adapts the backdrop immediately instead of
    // waiting for a cold decode + Palette pass after the track has already changed.
    LaunchedEffect(nextTrack?.id, settings.visualizerBackgroundMode) {
        val upcoming = nextTrack ?: return@LaunchedEffect
        if (settings.visualizerBackgroundMode == "fixed") return@LaunchedEffect
        try {
            ArtworkPaletteCache.extractColors(
                context = context,
                track = upcoming,
                fallbackPrimary = appColors.primary,
                fallbackSecondary = appColors.secondary,
                fallbackBackground = Color.Black
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "FullPlayerSheet.prewarmPalette")
        }
    }

    // Pre-parse the next track's lyrics off the main thread so a skip shows its lines instantly.
    LaunchedEffect(nextTrack?.id) {
        val upcoming = nextTrack ?: return@LaunchedEffect
        try {
            val lyricsText = upcoming.lyrics.ifBlank {
                if (upcoming.id > 0L) {
                    withContext(Dispatchers.IO) {
                        com.anuj.obsidian.ObsidianApplication.getRepositoryOrNull()
                            ?.fetchLyricsTextForTrackId(upcoming.id).orEmpty()
                    }
                } else {
                    ""
                }
            }
            if (lyricsText.isBlank()) return@LaunchedEffect
            withContext(Dispatchers.Default) { SyncedLyricsParser.parse(lyricsText) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "FullPlayerSheet.prewarmLyrics")
        }
    }

    var visualizerPresetId by remember(initialVisualizerPresetId, settings.lastVisualizerPresetId) {
        mutableIntStateOf(settings.lastVisualizerPresetId)
    }
    var backgroundVisualizer by remember(initialBackgroundVisualizer, settings.backgroundVisualizerEnabled) {
        mutableStateOf(initialBackgroundVisualizer)
    }
    var visualizerAlpha by remember(initialVisualizerAlpha, settings.visualizerAlpha) {
        mutableFloatStateOf(settings.visualizerAlpha.coerceIn(0f, 1.0f))
    }
    var visualizerColorMode by remember(initialVisualizerColorMode, settings.visualizerColorMode) {
        mutableStateOf(settings.visualizerColorMode)
    }
    var visualizerCycleMode by remember(initialVisualizerCycleMode, settings.visualizerCycleMode) {
        mutableStateOf(settings.visualizerCycleMode)
    }

    LaunchedEffect(visualizerCycleMode, backgroundVisualizer, settings.visualizerMasterEnabled, isPlaying, showInlineQueue) {
        val intervalMs = when (visualizerCycleMode) {
            "seq_10", "shuf_10" -> 10_000L
            "15s" -> 15_000L
            "seq_20", "shuf_20" -> 20_000L
            "30s", "seq_30", "shuf_30" -> 30_000L
            "60s", "seq_60" -> 60_000L
            "energy_match", "random_wild" -> 25_000L
            else -> 0L
        }
        val isSequential = visualizerCycleMode.startsWith("seq_") || visualizerCycleMode in listOf("15s", "30s", "60s")
        if (intervalMs > 0L && backgroundVisualizer && settings.visualizerMasterEnabled && isPlaying && !showInlineQueue) {
            while (isActive) {
                delay(intervalMs)
                val allPresets = VisualizerLibrary.presetsStateFlow.value
                if (allPresets.isNotEmpty()) {
                    val nextPreset = when {
                        isSequential -> {
                            val curIdx = allPresets.indexOfFirst { it.id == visualizerPresetId }
                            allPresets[(curIdx + 1).coerceAtLeast(0) % allPresets.size]
                        }
                        visualizerCycleMode == "energy_match" -> {
                            VisualizerLibrary.generatePresetForEnergy(isHighEnergy = true, excludeId = visualizerPresetId)
                        }
                        else -> {
                            VisualizerLibrary.generateRandomMilkdropPreset(excludeId = visualizerPresetId)
                        }
                    }
                    visualizerPresetId = nextPreset.id
                    onSaveVisualizerSettings(nextPreset.id, backgroundVisualizer, visualizerAlpha)
                }
            }
        }
    }

    val lastCycleTrackIdHolder = remember { longArrayOf(track.id) }
    LaunchedEffect(track.id) {
        val prevId = lastCycleTrackIdHolder[0]
        lastCycleTrackIdHolder[0] = track.id
        if (prevId != track.id && visualizerCycleMode == "on_track_change" && backgroundVisualizer && settings.visualizerMasterEnabled) {
            val allPresets = VisualizerLibrary.presetsStateFlow.value
            if (allPresets.isNotEmpty()) {
                val curIdx = allPresets.indexOfFirst { it.id == visualizerPresetId }
                val nextPreset = allPresets[(curIdx + 1).coerceAtLeast(0) % allPresets.size]
                visualizerPresetId = nextPreset.id
                onSaveVisualizerSettings(nextPreset.id, backgroundVisualizer, visualizerAlpha)
            }
        }
    }

    JankStateTag(
        key = "Overlay",
        value = "VisualizerSelector",
        active = showVisualizerSheet
    )

    val closeAllModalSheets = remember {
        {
            showSpeedSheet = false
            showDspSheet = false
            showVolumeDialog = false
            showVisualizerSheet = false
            showShuffleSheet = false
            showCanvasSheet = false
            showSleepTimerSheet = false
            showTrimmerSheet = false
            showUsbDacDialog = false
            showDlnaCastSheet = false
            showBookmarksDialog = false
            showSonicDossierSheet = false
            showPartyLinkSheet = false
            showMasteringStudioSheet = false
        }
    }

    val anyModalSheetOpen = showShuffleSheet ||
        showDspSheet || showVisualizerSheet || showCanvasSheet || showSpeedSheet ||
        showSleepTimerSheet || showTrimmerSheet || showUsbDacDialog || showVolumeDialog ||
        showPartyLinkSheet || showMasteringStudioSheet || showBookmarksDialog ||
        showDlnaCastSheet || showSonicDossierSheet

    val closeInlineQueue = remember { { showInlineQueue = false } }
    val closeInlineLyrics = remember { { showInlineLyrics = false } }
    val closeMoreTools = remember { { showMoreToolsState.value = false } }
    FullPlayerBackHandlerEffect(
        anyModalSheetOpen = anyModalSheetOpen,
        showInlineQueue = showInlineQueue,
        showInlineLyrics = showInlineLyrics,
        showMoreToolsState = derivedMoreToolsState,
        onCloseModals = closeAllModalSheets,
        onCloseInlineQueue = closeInlineQueue,
        onCloseInlineLyrics = closeInlineLyrics,
        onCloseMoreTools = closeMoreTools
    )

    val saveVisSettingsState by rememberUpdatedState(onSaveVisualizerSettings)
    val saveVisCycleState by rememberUpdatedState(onSaveVisualizerCycleMode)
    val saveVisColorState by rememberUpdatedState(onSaveVisualizerColorMode)
    val saveCanvasSettingsState by rememberUpdatedState(onSaveDynamicCanvasSettings)
    val durationState by rememberUpdatedState(durationSeconds)
    val onSeekState by rememberUpdatedState(onSeek)
    val abStartState by rememberUpdatedState(abLoopStartMs)
    val abEndState by rememberUpdatedState(abLoopEndMs)
    val onSetLoopAState by rememberUpdatedState(onSetLoopA)
    val onSetLoopBState by rememberUpdatedState(onSetLoopB)
    val onClearAbLoopState by rememberUpdatedState(onClearAbLoop)

    val onQuickSeekDeltaMemo = remember(currentPositionFlow) {
        { deltaSec: Float ->
            val dur = durationState.coerceAtLeast(1).toFloat()
            val cur = currentPositionFlow.value.let { if (it.isFinite()) it else 0f }
            onSeekState((cur + deltaSec).coerceIn(0f, dur), false)
        }
    }
    val toggleBackgroundVisualizerAction = remember {
        {
            backgroundVisualizer = !backgroundVisualizer
            saveVisSettingsState(visualizerPresetId, backgroundVisualizer, visualizerAlpha)
        }
    }
    val cycleAbLoopAction = remember {
        {
            when {
                abStartState == null -> onSetLoopAState()
                abEndState == null -> onSetLoopBState()
                else -> onClearAbLoopState()
            }
        }
    }

    val dismissSpeed = remember { { showSpeedSheet = false } }
    val dismissSleep = remember { { showSleepTimerSheet = false } }
    val dismissShuffle = remember { { showShuffleSheet = false } }
    val dismissVisualizer = remember { { showVisualizerSheet = false } }
    val dismissCanvas = remember { { showCanvasSheet = false } }
    val dismissDsp = remember { { showDspSheet = false } }
    val dismissVolume = remember { { showVolumeDialog = false } }
    val dismissTrimmer = remember { { showTrimmerSheet = false } }
    val dismissUsbDac = remember { { showUsbDacDialog = false } }
    val dismissDlna = remember { { showDlnaCastSheet = false } }
    val dismissDossier = remember { { showSonicDossierSheet = false } }
    val dismissParty = remember { { showPartyLinkSheet = false } }
    val dismissMastering = remember { { showMasteringStudioSheet = false } }
    val dismissBookmarks = remember { { showBookmarksDialog = false } }

    val openSpeed = remember { { closeAllModalSheets(); showSpeedSheet = true } }
    val openSleep = remember { { closeAllModalSheets(); showSleepTimerSheet = true } }
    val openShuffle = remember { { closeAllModalSheets(); showShuffleSheet = true } }
    val openVisualizer = remember { { closeAllModalSheets(); showVisualizerSheet = true } }
    val openCanvas = remember { { closeAllModalSheets(); showCanvasSheet = true } }
    val openDsp = remember { { closeAllModalSheets(); showDspSheet = true } }
    val openVolume = remember { { closeAllModalSheets(); showVolumeDialog = true } }
    val openTrimmer = remember { { closeAllModalSheets(); showTrimmerSheet = true } }
    val openUsbDac = remember { { closeAllModalSheets(); showUsbDacDialog = true } }
    val openDlna = remember { { closeAllModalSheets(); showDlnaCastSheet = true } }
    val openDossier = remember { { closeAllModalSheets(); showSonicDossierSheet = true } }
    val openParty = remember { { closeAllModalSheets(); showPartyLinkSheet = true } }
    val openMastering = remember { { closeAllModalSheets(); showMasteringStudioSheet = true } }
    val openBookmarks = remember { { closeAllModalSheets(); showBookmarksDialog = true } }
    val latestOnOpenLyrics by rememberUpdatedState(onOpenLyrics)
    val openLyricsExclusive = remember {
        {
            closeAllModalSheets()
            latestOnOpenLyrics()
        }
    }
    val toggleMoreTools = remember {
        {
            closeAllModalSheets()
            showMoreToolsState.value = !showMoreToolsState.value
        }
    }
    val toggleInlineQueue = remember {
        {
            closeAllModalSheets()
            showInlineQueue = !showInlineQueue
            if (showInlineQueue) showInlineLyrics = false
        }
    }
    val setInlineQueue = remember {
        { active: Boolean ->
            if (active) {
                closeAllModalSheets()
                showInlineLyrics = false
            }
            showInlineQueue = active
        }
    }

    val onSelectVisualizerPresetMemo = remember {
        { presetId: Int ->
            visualizerPresetId = presetId
            backgroundVisualizer = true
            if (visualizerAlpha <= 0.02f) {
                visualizerAlpha = 0.85f
            }
            saveVisSettingsState(presetId, true, visualizerAlpha)
        }
    }
    val onToggleBackgroundVisualizerMemo = remember {
        { enabled: Boolean ->
            backgroundVisualizer = enabled
            saveVisSettingsState(visualizerPresetId, enabled, visualizerAlpha)
        }
    }
    val onVisualizerAlphaChangedMemo = remember {
        { alpha: Float ->
            visualizerAlpha = alpha
            saveVisSettingsState(visualizerPresetId, backgroundVisualizer, alpha)
        }
    }
    val onVisualizerCycleModeChangedMemo = remember {
        { mode: String ->
            visualizerCycleMode = mode
            saveVisCycleState(mode)
        }
    }
    val onVisualizerColorModeChangedMemo = remember {
        { mode: String ->
            visualizerColorMode = mode
            saveVisColorState(mode)
        }
    }
    val onToggleCanvasEnabledMemo = remember {
        { enabled: Boolean ->
            isCanvasEnabled = enabled
            saveCanvasSettingsState(enabled, canvasPreset, canvasAlpha)
        }
    }
    val onSelectCanvasPresetMemo = remember {
        { presetId: String ->
            isCanvasEnabled = true
            canvasPreset = presetId
            saveCanvasSettingsState(true, presetId, canvasAlpha)
        }
    }
    val onCanvasAlphaChangedMemo = remember {
        { nextAlpha: Float ->
            val clamped = nextAlpha.coerceIn(0.15f, 1.0f)
            isCanvasEnabled = true
            canvasAlpha = clamped
            saveCanvasSettingsState(true, canvasPreset, clamped)
        }
    }

    if (anyModalSheetOpen) {
        FullPlayerOverlaysSlot(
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
            queueStateHolder = queueStateHolder,
            bookmarksFlow = bookmarksFlow,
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
            onDismissSpeedSheet = dismissSpeed,
            onDismissSleepTimerSheet = dismissSleep,
            onDismissShuffleSheet = dismissShuffle,
            onDismissVisualizerSheet = dismissVisualizer,
            onDismissCanvasSheet = dismissCanvas,
            onDismissDspSheet = dismissDsp,
            onDismissVolumeDialog = dismissVolume,
            onDismissTrimmerSheet = dismissTrimmer,
            onDismissUsbDacDialog = dismissUsbDac,
            onDismissDlnaCastSheet = dismissDlna,
            onDismissSonicDossierSheet = dismissDossier,
            onDismissPartyLinkSheet = dismissParty,
            onDismissMasteringStudioSheet = dismissMastering,
            onDismissBookmarksDialog = dismissBookmarks,
            onSpeedChange = onSpeedChange,
            onPitchChange = onPitchChange,
            onSetSleepTimer = onSetSleepTimer,
            onCancelSleepTimer = onCancelSleepTimer,
            onSelectShuffleMode = onSelectShuffleMode,
            onSelectSmartShuffleMode = onSelectSmartShuffleMode,
            onSelectVisualizerPreset = onSelectVisualizerPresetMemo,
            onToggleBackgroundVisualizer = onToggleBackgroundVisualizerMemo,
            onVisualizerAlphaChanged = onVisualizerAlphaChangedMemo,
            onVisualizerCycleModeChanged = onVisualizerCycleModeChangedMemo,
            onVisualizerColorModeChanged = onVisualizerColorModeChangedMemo,
            onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
            onToggleCanvasEnabled = onToggleCanvasEnabledMemo,
            onSelectCanvasPreset = onSelectCanvasPresetMemo,
            onCanvasAlphaChanged = onCanvasAlphaChangedMemo,
            onCommitUpcomingOrder = onCommitUpcomingOrder,
            onPlayUpcomingTrack = onPlayUpcomingTrack,
            onAddBookmark = onAddBookmark,
            onJumpToBookmark = onJumpToBookmark,
            onDeleteBookmark = onDeleteBookmark
        )
    }

    val progressProviderMemo = remember(currentPositionFlow) {
        {
            val dur = durationState.coerceAtLeast(1)
            (currentPositionFlow.value / dur.toFloat()).coerceIn(0f, 1f)
        }
    }
    val latestVisualizerAlpha by rememberUpdatedState(visualizerAlpha)
    val visAlphaProvider = remember { { latestVisualizerAlpha.coerceIn(0f, 1.0f) } }
    val visAboveChromeAlphaProvider = remember { { latestVisualizerAlpha.coerceIn(0f, 0.65f) } }
    val isVisualizerVisibleActive = visualizerAlpha > 0.01f

    val latestOnVerticalDrag by rememberUpdatedState(onVerticalDrag)
    val latestOnVerticalDragEnd by rememberUpdatedState(onVerticalDragEnd)
    val latestCanVerticalDrag by rememberUpdatedState(isSheet && !showInlineQueue && !showInlineLyrics && !anyModalSheetOpen)

    val chromeFadeState = remember { FullPlayerChromeFadeState() }
    val controlsAlphaProvider = remember(chromeFadeState) { { chromeFadeState.alphaState.floatValue } }
    val anyOverlaySheetOpen = showInlineQueue || showInlineLyrics || anyModalSheetOpen

    FullPlayerChromeFadeEffect(
        chromeFadeState = chromeFadeState,
        fadeEnabled = settings.playerControlsFadeEnabled,
        fadeOpacity = settings.playerControlsFadeOpacity,
        isPlaying = isPlaying,
        anyOverlaySheetOpen = anyOverlaySheetOpen,
        isReducedMotion = playerIsReducedMotion,
        showMoreToolsState = derivedMoreToolsState
    )

    val isOpaqueOverlayCoveringStage = showDspSheet || showSpeedSheet || showSleepTimerSheet ||
        showShuffleSheet || showTrimmerSheet || showUsbDacDialog || showVolumeDialog ||
        showDlnaCastSheet || showSonicDossierSheet || showPartyLinkSheet ||
        showMasteringStudioSheet || showBookmarksDialog

    Box(
        modifier = modifier
            .fillMaxSize()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                // Keep pointerInput structurally stable so toggling inline queue or modals
                // never tears down and reallocates the gesture coroutine scope.
                .pointerInput(Unit) {
                    val velocityTracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!latestCanVerticalDrag) return@awaitEachGesture
                        velocityTracker.resetTracking()
                        velocityTracker.addPosition(down.uptimeMillis, down.position)
                        val currentPointerId = down.id
                        val touchSlop = viewConfiguration.touchSlop
                        var totalDragX = 0f
                        var totalDragY = 0f
                        var isVerticalDrag = false
                        var isHorizontalOrConsumedAbort = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == currentPointerId }
                                ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed || !latestCanVerticalDrag) break
                            if (!isVerticalDrag && change.isConsumed) {
                                isHorizontalOrConsumedAbort = true
                                break
                            }
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val delta = change.positionChange()
                            if (!isVerticalDrag) {
                                totalDragX += abs(delta.x)
                                totalDragY += delta.y
                                if (totalDragX > touchSlop && totalDragX >= abs(totalDragY)) {
                                    isHorizontalOrConsumedAbort = true
                                    break
                                }
                                if (totalDragY > touchSlop && totalDragY > totalDragX * 1.25f) {
                                    isVerticalDrag = true
                                    change.consume()
                                }
                            } else {
                                change.consume()
                                latestOnVerticalDrag(delta.y)
                            }
                        }
                        if (isVerticalDrag && !isHorizontalOrConsumedAbort) {
                            val velocityY = velocityTracker.calculateVelocity().y.coerceIn(-5000f, 5000f)
                            latestOnVerticalDragEnd(velocityY)
                        }
                    }
                }
        ) {
            val isLandscapeViewport = maxWidth > maxHeight
            val isStageVisualPlaying = isPlaying && (!showInlineQueue || isLandscapeViewport)
            val isCanvasActiveOnStage = isStageVisualPlaying && (!isOpaqueOverlayCoveringStage || showCanvasSheet)
            val isVisualizerActiveOnStage = isStageVisualPlaying && (!isOpaqueOverlayCoveringStage || showVisualizerSheet)

            // Raw extracted targets in: the backdrop runs the single
            // 850ms glide itself. Passing the already-animated dynamic*
            // colors made it chase a moving target (double-filtered
            // motion that stuttered/teleported mid-change).
            FullPlayerAmbientBackdrop(
                isFixedMode = settings.visualizerBackgroundMode == "fixed",
                artworkModel = track,
                targetPrimaryColor = extractedPrimary,
                targetSecondaryColor = extractedSecondary,
                backgroundColor = extractedBackground,
                isReducedMotion = playerIsReducedMotion
            )

            if (isCanvasEnabled) {
                DynamicCanvasBackground(
                    presetId = canvasPreset,
                    primaryColor = dynamicPrimaryColor,
                    isPlaying = isCanvasActiveOnStage,
                    alpha = canvasAlpha.coerceIn(0f, 1.0f),
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (settings.visualizerMasterEnabled && backgroundVisualizer && visualizerAlpha > 0.01f) {
                BackgroundVisualizerLayer(
                    presetId = visualizerPresetId,
                    isPlaying = isVisualizerActiveOnStage && !suspendVisualizerGl,
                    progressProvider = progressProviderMemo,
                    alphaProvider = if (settings.visualizerAboveChrome) visAboveChromeAlphaProvider else visAlphaProvider,
                    colorMode = visualizerColorMode,
                    performanceMode = settings.visualizerPerformanceMode,
                    fpsLimit = settings.visualizerFpsLimit,
                    suspendGlRendering = suspendVisualizerGl || showVisualizerSheet || isOpaqueOverlayCoveringStage,
                    modifier = Modifier.fillMaxSize()
                )
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(settings.playerControlsFadeEnabled, playerIsReducedMotion) {
                        if (settings.playerControlsFadeEnabled && !playerIsReducedMotion) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.any { it.pressed }) {
                                        chromeFadeState.notifyInteraction()
                                    }
                                }
                            }
                        }
                    }
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(vertical = 2.dp)
            ) {
                val layoutMetrics = remember(
                    maxWidth, maxHeight,
                    playerControlPrefs.transportScale, playerControlPrefs.seekbarScale
                ) {
                    val baseMetrics = computeFullPlayerLayoutMetrics(maxWidth, maxHeight)
                    val transportScale = playerControlPrefs.transportScale
                    val seekbarScale = playerControlPrefs.seekbarScale
                    if (transportScale != 1f || seekbarScale != 1f) {
                        baseMetrics.copy(
                            playBtnSize = (baseMetrics.playBtnSize.value * transportScale).dp,
                            playIconSize = (baseMetrics.playIconSize.value * transportScale).dp,
                            sideBtnSize = (baseMetrics.sideBtnSize.value * transportScale).dp,
                            sideIconSize = (baseMetrics.sideIconSize.value * transportScale).dp,
                            waveformHeight = (baseMetrics.waveformHeight.value * seekbarScale).dp
                        )
                    } else {
                        baseMetrics
                    }
                }

                if (layoutMetrics.isLandscape) {
                    FullPlayerLandscapeDeck(
                        track = track,
                        playerControlPrefs = playerControlPrefs,
                        onPlayerControlPrefsChange = onPlayerControlPrefsChange,
                        previousTrack = previousTrack,
                        nextTrack = nextTrack,
                        liveLyricsFlow = liveLyricsFlow,
                        lyricsAlternativesFlow = lyricsAlternativesFlow,
                        selectedLyricsAlternativeIndexFlow = selectedLyricsAlternativeIndexFlow,
                        onSelectLyricsAlternative = onSelectLyricsAlternative,
                        onSelectLyricsAlternativeOption = onSelectLyricsAlternativeOption,
                        isPlaying = isPlaying,
                        currentPositionFlow = currentPositionFlow,
                        durationSeconds = durationSeconds,
                        isShuffle = isShuffle,
                        shuffleMode = shuffleMode,
                        smartShuffleMode = smartShuffleMode,
                        autoplayMode = autoplayMode,
                        speed = speed,
                        pitch = pitch,
                        loadingType = loadingType,
                        isSheet = isSheet,
                        showInlineQueue = showInlineQueue,
                        isArtworkVisible = !isOpaqueOverlayCoveringStage,
                        playerIsReducedMotion = playerIsReducedMotion,
                        appColors = appColors,
                        dynamicPrimaryColor = dynamicPrimaryColor,
                        layoutMetrics = layoutMetrics,
                        controlsAlphaProvider = controlsAlphaProvider,
                        showDspSheet = showDspSheet,
                        showVisualizerSheet = showVisualizerSheet,
                        backgroundVisualizer = backgroundVisualizer,
                        visualizerMasterEnabled = settings.visualizerMasterEnabled,
                        isVisualizerVisibleActive = isVisualizerVisibleActive,
                        showCanvasSheet = showCanvasSheet,
                        isCanvasEnabled = isCanvasEnabled,
                        showTrimmerSheet = showTrimmerSheet,
                        sleepTimerMinutes = sleepTimerMinutes,
                        abLoopStartMs = abLoopStartMs,
                        abLoopEndMs = abLoopEndMs,
                        bookmarksFlow = bookmarksFlow,
                        onDismiss = onDismiss,
                        onToggleInlineQueue = toggleInlineQueue,
                        onOpenQueue = onOpenQueue,
                        onOpenUsbDacDialog = openUsbDac,
                        onOpenTagInspector = onOpenTagInspector,
                        onPlayNext = onPlayNext,
                        onPlayPrevious = onPlayPrevious,
                        onSkipToPreviousCategory = onSkipToPreviousCategory,
                        onSkipToNextCategory = onSkipToNextCategory,
                        onToggleFavorite = onToggleFavorite,
                        onQuickSeekDelta = onQuickSeekDeltaMemo,
                        onSeek = onSeek,
                        onOpenLyrics = openLyricsExclusive,
                        onTogglePlayPause = onTogglePlayPause,
                        onToggleShuffle = onToggleShuffle,
                        onOpenShuffleSheet = openShuffle,
                        onToggleRepeat = onToggleRepeat,
                        onOpenDsp = openDsp,
                        onToggleBackgroundVisualizer = toggleBackgroundVisualizerAction,
                        onOpenVisualizerSheet = openVisualizer,
                        onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
                        onOpenCanvasSheet = openCanvas,
                        onOpenSpeedSheet = openSpeed,
                        onOpenSleepTimerSheet = openSleep,
                        onOpenTrimmerSheet = openTrimmer,
                        onCycleAbLoop = cycleAbLoopAction,
                        onClearAbLoop = onClearAbLoop,
                        onOpenBookmarks = openBookmarks,
                        onOpenDlnaCast = openDlna,
                        onOpenSonicDossier = openDossier,
                        onOpenPartyLink = openParty,
                        onOpenMasteringStudio = openMastering,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    FullPlayerPortraitDeck(
                        track = track,
                        playerControlPrefs = playerControlPrefs,
                        onPlayerControlPrefsChange = onPlayerControlPrefsChange,
                        previousTrack = previousTrack,
                        nextTrack = nextTrack,
                        liveLyricsFlow = liveLyricsFlow,
                        isFetchingLyricsFlow = isFetchingLyricsFlow,
                        lyricsStatusHintFlow = lyricsStatusHintFlow,
                        lyricsAlternativesFlow = lyricsAlternativesFlow,
                        selectedLyricsAlternativeIndexFlow = selectedLyricsAlternativeIndexFlow,
                        onSelectLyricsAlternative = onSelectLyricsAlternative,
                        onSelectLyricsAlternativeOption = onSelectLyricsAlternativeOption,
                        onFetchOnlineLyrics = onFetchOnlineLyrics,
                        onSearchCustomLyrics = onSearchCustomLyrics,
                        isPlaying = isPlaying,
                        currentPositionFlow = currentPositionFlow,
                        durationSeconds = durationSeconds,
                        isShuffle = isShuffle,
                        shuffleMode = shuffleMode,
                        smartShuffleMode = smartShuffleMode,
                        autoplayMode = autoplayMode,
                        speed = speed,
                        pitch = pitch,
                        loadingType = loadingType,
                        isSheet = isSheet,
                        showInlineQueue = showInlineQueue,
                        isArtworkVisible = !isOpaqueOverlayCoveringStage,
                        showMoreToolsState = derivedMoreToolsState,
                        playerIsReducedMotion = playerIsReducedMotion,
                        appColors = appColors,
                        dynamicPrimaryColor = dynamicPrimaryColor,
                        layoutMetrics = layoutMetrics,
                        controlsAlphaProvider = controlsAlphaProvider,
                        backgroundVisualizer = backgroundVisualizer,
                        visualizerMasterEnabled = settings.visualizerMasterEnabled,
                        isVisualizerVisibleActive = isVisualizerVisibleActive,
                        sleepTimerMinutes = sleepTimerMinutes,
                        abLoopStartMs = abLoopStartMs,
                        abLoopEndMs = abLoopEndMs,
                        bookmarksFlow = bookmarksFlow,
                        queueStateHolder = queueStateHolder,
                        isAudioMixEnabled = isAudioMixEnabled,
                        audioMixDurationSec = audioMixDurationSec,
                        queueUndoLabel = queueUndoLabel,
                        onDismiss = onDismiss,
                        onSetShowInlineQueue = setInlineQueue,
                        onToggleInlineQueue = toggleInlineQueue,
                        onOpenQueue = onOpenQueue,
                        onOpenUsbDacDialog = openUsbDac,
                        onOpenVolumeDialog = openVolume,
                        onToggleMoreTools = toggleMoreTools,
                        onOpenTagInspector = onOpenTagInspector,
                        onPlayNext = onPlayNext,
                        onPlayPrevious = onPlayPrevious,
                        onSkipToPreviousCategory = onSkipToPreviousCategory,
                        onSkipToNextCategory = onSkipToNextCategory,
                        onToggleFavorite = onToggleFavorite,
                        onQuickSeekDelta = onQuickSeekDeltaMemo,
                        onSeek = onSeek,
                        showInlineLyrics = showInlineLyrics,
                        onToggleInlineLyrics = toggleInlineLyrics,
                        onTogglePlayPause = onTogglePlayPause,
                        onToggleShuffle = onToggleShuffle,
                        onOpenShuffleSheet = openShuffle,
                        onToggleRepeat = onToggleRepeat,
                        onSelectAutoplayMode = onSelectAutoplayMode,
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
                        onUndoQueueAction = onUndoQueueAction,
                        onDismissQueueUndo = onDismissQueueUndo,
                        onOpenDsp = openDsp,
                        onToggleBackgroundVisualizer = toggleBackgroundVisualizerAction,
                        onOpenVisualizerSheet = openVisualizer,
                        onOpenImmersiveVisualizer = onOpenImmersiveVisualizer,
                        onOpenCanvasSheet = openCanvas,
                        onOpenSpeedSheet = openSpeed,
                        onOpenSleepTimerSheet = openSleep,
                        onOpenTrimmerSheet = openTrimmer,
                        onCycleAbLoop = cycleAbLoopAction,
                        onOpenBookmarks = openBookmarks,
                        onOpenDlnaCast = openDlna,
                        onOpenSonicDossier = openDossier,
                        onOpenPartyLink = openParty,
                        onOpenMasteringStudio = openMastering,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }
        }
    }
}
