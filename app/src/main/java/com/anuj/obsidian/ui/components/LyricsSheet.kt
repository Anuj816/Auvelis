package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.data.remote.lyrics.LyricsMatchVerifier
import com.anuj.obsidian.data.remote.lyrics.LyricsMetadataNormalizer
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private class LyricClockAnchor(
    var anchorPosMs: Long = 0L,
    var anchorNanos: Long = System.nanoTime()
)

@androidx.annotation.VisibleForTesting
internal object LyricsSheetRecompositionProbes {
    @Volatile
    var enabled: Boolean = false
    val sheetRootCount = java.util.concurrent.atomic.AtomicInteger(0)
    val headerCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun reset() {
        sheetRootCount.set(0)
        headerCount.set(0)
    }
}

@Composable
fun LyricsPanel(
    track: DownloadedTrack?,
    lyricsOverride: String? = null,
    currentPositionFlow: StateFlow<Float>,
    isPlaying: Boolean = true,
    playbackSpeed: Float = 1.0f,
    isFetchingOnline: Boolean = false,
    lyricsStatusHint: String? = null,
    onFetchOnlineLyrics: () -> Unit = {},
    onSearchCustomLyrics: (String, String) -> Unit = { _, _ -> },
    onSeek: (Float, Boolean) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    languageOptions: List<LyricsLanguageOption> = emptyList(),
    selectedLanguageIndex: Int = 0,
    onSelectLanguageIndex: (Int) -> Unit = {},
    onSelectLanguageOption: (LyricsLanguageOption) -> Unit = {},
    embedded: Boolean = false,
    /** Called with true while the user drags the lyrics forward (reading down), false backward. */
    onReadingDirectionChanged: ((readingDown: Boolean) -> Unit)? = null
) {
    if (track == null) return
    if (LyricsSheetRecompositionProbes.enabled) {
        LyricsSheetRecompositionProbes.sheetRootCount.incrementAndGet()
    }
    val appColors = ObsidianTheme.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    var showRomanized by remember { mutableStateOf(true) }
    var showTranslation by remember { mutableStateOf(true) }
    var showCustomSearchDialog by remember { mutableStateOf(false) }
    var showSourceSelection by remember(track.id) { mutableStateOf(false) }
    var showWordHighlight by remember(track.id) { mutableStateOf(true) }

    var searchTitleInput by remember(track.id) { mutableStateOf(track.title) }
    var searchArtistInput by remember(track.id) { mutableStateOf(track.artist) }

    val effectiveLyrics = remember(track.lyrics, lyricsOverride, languageOptions, selectedLanguageIndex) {
        val selectedOption = languageOptions.getOrNull(selectedLanguageIndex)
        val override = lyricsOverride?.trim()
        when {
            selectedOption != null && selectedOption.lyrics.isNotBlank() -> selectedOption.lyrics
            !override.isNullOrBlank() -> override
            else -> track.lyrics
        }
    }

    val initialSyncedLines = remember(effectiveLyrics) {
        if (effectiveLyrics.isBlank()) {
            emptyList()
        } else {
            SyncedLyricsParser.getCached(effectiveLyrics)
                ?: if (effectiveLyrics.length <= 2048 && effectiveLyrics.all { it.code < 0x80 }) {
                    SyncedLyricsParser.parse(effectiveLyrics)
                } else {
                    null
                }
        }
    }
    val syncedLines by androidx.compose.runtime.produceState(
        initialValue = initialSyncedLines ?: emptyList(),
        key1 = effectiveLyrics
    ) {
        if (initialSyncedLines != null) {
            value = initialSyncedLines
        } else if (effectiveLyrics.isNotBlank()) {
            value = withContext(Dispatchers.Default) {
                SyncedLyricsParser.parse(effectiveLyrics)
            }
        } else {
            value = emptyList()
        }
    }

    val parsedLines = remember(syncedLines) {
        syncedLines.map { line ->
            LyricLine(
                timeSeconds = line.timeSeconds,
                text = line.rawText,
                translation = line.translationText,
                romanized = line.romanizedText,
                syncedLine = line
            )
        }
    }

    val hasAnyRomanization = remember(parsedLines) {
        parsedLines.any { it.romanized.isNotBlank() }
    }
    val hasAnyTranslation = remember(parsedLines) {
        parsedLines.any { it.translation.isNotBlank() }
    }
    val isSyncedLyrics = remember(parsedLines) {
        parsedLines.isNotEmpty() && parsedLines.any { it.timeSeconds >= 0f }
    }

    var trackLyricOffsetMs by remember(track.id) { mutableLongStateOf(0L) }
    LaunchedEffect(context, track.id) {
        trackLyricOffsetMs = withContext(Dispatchers.IO) {
            KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, track.id)
        }
    }

    val bypassAndShadow by remember {
        DevicePerformanceManager.budgetFlow
            .map { (it.isReducedMotion || it.tier == DevicePerformanceTier.POTATO) to it.enableShadowElevation }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            (it.isReducedMotion || it.tier == DevicePerformanceTier.POTATO) to it.enableShadowElevation
        }
    )
    val bypassRowAnimation = com.anuj.obsidian.ui.animation.LocalReducedMotion.current || bypassAndShadow.first
    val enableShadowElevation = bypassAndShadow.second

    // Interpolated playhead clock (non-delegated -> zero root recompositions on playback ticks!)
    val clockAnchor = remember(track.id) {
        LyricClockAnchor(
            anchorPosMs = (currentPositionFlow.value * 1000f).toLong().coerceAtLeast(0L),
            anchorNanos = System.nanoTime()
        )
    }
    val interpolatedPosMsState = remember(track.id) {
        mutableLongStateOf(clockAnchor.anchorPosMs)
    }
    val latestIsPlaying = androidx.compose.runtime.rememberUpdatedState(isPlaying)
    val latestSpeed = androidx.compose.runtime.rememberUpdatedState(playbackSpeed.coerceIn(0.25f, 3.0f))

    // Lifecycle-scoped phase-lock to ExoPlayer's 10Hz position updates (pauses cleanly when backgrounded)
    LaunchedEffect(lifecycleOwner, track.id, currentPositionFlow) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            currentPositionFlow.collect { posSec ->
                val rawMs = (posSec * 1000f).toLong().coerceAtLeast(0L)
                val nowNanos = System.nanoTime()
                val curDisplayed = interpolatedPosMsState.longValue
                val drift = rawMs - curDisplayed
                if (!latestIsPlaying.value || abs(drift) > 320L || rawMs < 150L) {
                    clockAnchor.anchorPosMs = rawMs
                    clockAnchor.anchorNanos = nowNanos
                    interpolatedPosMsState.longValue = rawMs
                } else if (drift >= 0L) {
                    clockAnchor.anchorPosMs = rawMs
                    clockAnchor.anchorNanos = nowNanos
                } else if (drift >= -120L) {
                    val speed = latestSpeed.value.toDouble().coerceAtLeast(0.25)
                    val waitNanos = ((-drift) * 1_000_000.0 / speed).toLong()
                    clockAnchor.anchorPosMs = curDisplayed
                    clockAnchor.anchorNanos = nowNanos + waitNanos
                } else {
                    clockAnchor.anchorPosMs = rawMs
                    clockAnchor.anchorNanos = nowNanos
                    interpolatedPosMsState.longValue = rawMs
                }
            }
        }
    }

    // Cooperative 30Hz/20Hz lyrics clock interpolation while playing & foregrounded
    LaunchedEffect(lifecycleOwner, track.id, isPlaying, playbackSpeed, isSyncedLyrics) {
        if (!isSyncedLyrics || !isPlaying) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val resumePosMs = (currentPositionFlow.value * 1000f).toLong().coerceAtLeast(0L)
            clockAnchor.anchorPosMs = resumePosMs
            clockAnchor.anchorNanos = System.nanoTime()
            interpolatedPosMsState.longValue = resumePosMs

            while (isActive) {
                val budget = DevicePerformanceManager.currentBudget
                val stepMs = if (budget.isReducedMotion || budget.tier == DevicePerformanceTier.POTATO) {
                    60L
                } else {
                    33L
                }
                delay(stepMs)
                val nowNanos = System.nanoTime()
                val speed = latestSpeed.value.toDouble()
                val elapsedMs = (((nowNanos - clockAnchor.anchorNanos).coerceAtLeast(0L) / 1_000_000.0) * speed)
                    .toLong()
                    .coerceIn(0L, 650L)
                val projected = (clockAnchor.anchorPosMs + elapsedMs).coerceAtLeast(0L)
                if (abs(projected - interpolatedPosMsState.longValue) >= 24L) {
                    interpolatedPosMsState.longValue = projected
                }
            }
        }
    }

    // Non-delegated derivedStateOf: active line transitions NEVER recompose LyricsSheet or its header/controls!
    val activeIndexState = remember(syncedLines, isSyncedLyrics) {
        derivedStateOf {
            if (syncedLines.isEmpty() || !isSyncedLyrics) {
                -1
            } else {
                val shiftedPosMs = (interpolatedPosMsState.longValue + trackLyricOffsetMs).coerceAtLeast(0L)
                SyncedLyricsParser.findActiveLineIndex(syncedLines, shiftedPosMs)
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                DevicePerformanceManager.setListScrolling(listState, scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose { DevicePerformanceManager.setListScrolling(listState, false) }
    }
    var hasInitialScrolled by remember(track.id, effectiveLyrics) { mutableStateOf(false) }
    var isUserScrollingManual by remember { mutableStateOf(false) }
    var userManualScrollTimestamp by remember { mutableLongStateOf(0L) }
    var isAutoScrollEnabled by remember { mutableStateOf(true) }
    var lyricsDragActive by remember { mutableStateOf(false) }

    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    isUserScrollingManual = true
                    lyricsDragActive = true
                    userManualScrollTimestamp = System.currentTimeMillis()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    lyricsDragActive = false
                    userManualScrollTimestamp = System.currentTimeMillis()
                }
            }
        }
    }

    // Direction comes from the list's actual visible window, only while the user drags:
    // nested-scroll deltas were unreliable (source enum + sign convention differ per version),
    // and programmatic karaoke auto-scroll must never toggle the player chrome.
    val latestReadingDirectionCallback by androidx.compose.runtime.rememberUpdatedState(onReadingDirectionChanged)
    LaunchedEffect(listState, lyricsDragActive) {
        val notify = latestReadingDirectionCallback ?: return@LaunchedEffect
        if (!lyricsDragActive) return@LaunchedEffect
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        var lastNotified: Boolean? = null
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                val readingDown = when {
                    index > lastIndex || (index == lastIndex && offset > lastOffset) -> true
                    index < lastIndex || (index == lastIndex && offset < lastOffset) -> false
                    else -> null
                }
                if (readingDown != null && readingDown != lastNotified) {
                    lastNotified = readingDown
                    notify(readingDown)
                }
                lastIndex = index
                lastOffset = offset
            }
    }

    LaunchedEffect(isUserScrollingManual, userManualScrollTimestamp) {
        if (isUserScrollingManual) {
            delay(4000)
            if (!listState.isScrollInProgress && System.currentTimeMillis() - userManualScrollTimestamp >= 3800) {
                isUserScrollingManual = false
            }
        }
    }

    // Initial alignment + recovery when the active line is off-screen; steady-state
    // motion is handled by the continuous drift collector below (Apple-style slow
    // glide instead of a spring snap at every line boundary).
    LaunchedEffect(isUserScrollingManual, isAutoScrollEnabled, isSyncedLyrics, parsedLines, bypassRowAnimation) {
        if (!isSyncedLyrics || !isAutoScrollEnabled || isUserScrollingManual || parsedLines.isEmpty()) {
            return@LaunchedEffect
        }
        snapshotFlow { activeIndexState.value }
            .distinctUntilChanged()
            .collect { activeIndex ->
                if (activeIndex in parsedLines.indices) {
                    val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == activeIndex }
                    val immediate = !hasInitialScrolled || bypassRowAnimation
                    val shouldAlign = immediate || !visible
                    hasInitialScrolled = true
                    if (shouldAlign) {
                        val fallbackOffsetPx = -with(density) { 160.dp.roundToPx() }
                        try {
                            smoothScrollToLyricLine(
                                listState = listState,
                                targetIndex = activeIndex,
                                fallbackOffsetPx = fallbackOffsetPx,
                                immediate = immediate
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "LyricsSheet.smoothScrollToLyricLine")
                        }
                    }
                }
            }
    }

    // Continuous slow drift: as playback advances through the active line, the
    // viewport glides fractionally toward the next line's focal alignment, so
    // text keeps moving slowly and continuously (Apple Music-style) instead of
    // jumping at line boundaries. Runs on the 30Hz interpolated clock.
    LaunchedEffect(isUserScrollingManual, isAutoScrollEnabled, isSyncedLyrics, parsedLines, bypassRowAnimation) {
        if (!isSyncedLyrics || !isAutoScrollEnabled || parsedLines.isEmpty() || bypassRowAnimation) {
            return@LaunchedEffect
        }
        var lastDriftWallMs = 0L
        snapshotFlow { interpolatedPosMsState.longValue }
            .collect { posMs ->
                if (isUserScrollingManual || !isAutoScrollEnabled || listState.isScrollInProgress) {
                    return@collect
                }
                val nowWallMs = System.currentTimeMillis()
                if (nowWallMs - lastDriftWallMs < 80L) return@collect
                lastDriftWallMs = nowWallMs
                val idx = activeIndexState.value
                if (idx !in parsedLines.indices) return@collect
                val line = syncedLines.getOrNull(idx) ?: return@collect
                if (line.startMs < 0L) return@collect
                val nextStartMs = syncedLines.getOrNull(idx + 1)?.startMs ?: line.endMs
                val durationMs = (nextStartMs - line.startMs).coerceAtLeast(400L)
                val progress = (((posMs + trackLyricOffsetMs) - line.startMs).toFloat() / durationMs.toFloat())
                    .coerceIn(0f, 1f)
                val info = listState.layoutInfo
                val viewportHeight = info.viewportSize.height
                if (viewportHeight <= 0) return@collect
                val focalY = viewportHeight * 0.36f
                val activeItem = info.visibleItemsInfo.firstOrNull { it.index == idx } ?: return@collect
                val activeCenter = activeItem.offset + activeItem.size * 0.5f
                val deltaActive = activeCenter - focalY
                val nextItem = info.visibleItemsInfo.firstOrNull { it.index == idx + 1 }
                val targetDelta = if (nextItem != null) {
                    val nextCenter = nextItem.offset + nextItem.size * 0.5f
                    deltaActive + ((nextCenter - focalY) - deltaActive) * progress
                } else {
                    deltaActive
                }
                val step = targetDelta * 0.28f
                if (abs(step) > 1.5f) {
                    try {
                        // No instant scrollBy in this Compose version; snap-spec animateScrollBy is the instant equivalent.
                        listState.animateScrollBy(step, animationSpec = snap())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                    }
                }
            }
    }

    val sheetBackdropBrush = remember(appColors.primary, appColors.secondary) {
        Brush.radialGradient(
            colors = listOf(
                appColors.primary.copy(alpha = 0.22f),
                appColors.secondary.copy(alpha = 0.08f),
                Color.Black
            ),
            center = Offset(320f, 180f),
            radius = 1200f
        )
    }
    val activeWordBrush = remember {
        // Karaoke highlight is a white glow, not a second accent hue.
        Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0.72f)))
    }
    val activeContainerBaseColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    val offsetMsProvider = remember(track.id) { { trackLyricOffsetMs } }
    val latestOnSeek = androidx.compose.runtime.rememberUpdatedState(onSeek)
    val stableLyricSeekToMs = remember(track.id, haptic, clockAnchor, interpolatedPosMsState, offsetMsProvider) {
        { targetMs: Long ->
            haptic.safePerform(HapticFeedbackType.LongPress)
            isUserScrollingManual = false
            val rawTargetMs = (targetMs - offsetMsProvider()).coerceAtLeast(0L)
            clockAnchor.anchorPosMs = rawTargetMs
            clockAnchor.anchorNanos = System.nanoTime()
            interpolatedPosMsState.longValue = rawTargetMs
            latestOnSeek.value(rawTargetMs / 1000f, false)
        }
    }

    if (showCustomSearchDialog) {
        LyricsCustomSearchDialog(
            searchTitleInput = searchTitleInput,
            searchArtistInput = searchArtistInput,
            onTitleChange = { searchTitleInput = it },
            onArtistChange = { searchArtistInput = it },
            onConfirm = {
                showCustomSearchDialog = false
                onSearchCustomLyrics(searchTitleInput, searchArtistInput)
            },
            onDismiss = { showCustomSearchDialog = false }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (embedded) {
                    // Blend into the player's ambient backdrop: no rectangle, no scrim.
                    // The backdrop's own scrims already guarantee lyric contrast.
                    Modifier
                } else {
                    Modifier.background(Color.Black).background(sheetBackdropBrush)
                }
            )
            .then(if (embedded) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
            Column(modifier = Modifier.fillMaxSize()) {
                LyricsHeaderBar(
                    track = track,
                    hasLines = parsedLines.isNotEmpty(),
                    onShareQuoteCard = {
                        haptic.safePerform(HapticFeedbackType.LongPress)
                        val chosen = parsedLines.getOrNull(activeIndexState.value.coerceAtLeast(0))
                            ?: parsedLines.firstOrNull()
                            ?: return@LyricsHeaderBar
                        val sub = chosen.translation.ifBlank { chosen.romanized }
                        scope.launch {
                            KaraokeEnhancerAndCardExporter.shareLyricQuoteCard(
                                context = context,
                                track = track,
                                primaryLyric = chosen.text,
                                secondaryLyric = sub,
                                primaryAccentArgb = appColors.primary.toArgb(),
                                secondaryAccentArgb = appColors.secondary.toArgb()
                            )
                        }
                    },
                    onDismiss = onDismiss
                )

                LyricsSecondaryActionBar(
                    isFetchingOnline = isFetchingOnline,
                    onOpenCustomSearch = {
                        searchTitleInput = track.title
                        searchArtistInput = track.artist
                        showCustomSearchDialog = true
                    },
                    onFetchOnline = {
                        haptic.safePerform(HapticFeedbackType.LongPress)
                        onFetchOnlineLyrics()
                    }
                )

                if (isSyncedLyrics && parsedLines.isNotEmpty()) {
                    LyricsSyncOffsetBar(
                        trackLyricOffsetMs = trackLyricOffsetMs,
                        onAdjustMinus50 = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            trackLyricOffsetMs = KaraokeEnhancerAndCardExporter.setTrackOffsetMs(
                                context, track.id, trackLyricOffsetMs - 50L
                            )
                        },
                        onResetOffset = {
                            haptic.safePerform(HapticFeedbackType.LongPress)
                            trackLyricOffsetMs = KaraokeEnhancerAndCardExporter.setTrackOffsetMs(
                                context, track.id, 0L
                            )
                        },
                        onAdjustPlus50 = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            trackLyricOffsetMs = KaraokeEnhancerAndCardExporter.setTrackOffsetMs(
                                context, track.id, trackLyricOffsetMs + 50L
                            )
                        }
                    )
                }

                if (parsedLines.isNotEmpty()) {
                    LyricsSourceSwitchButton(
                        currentOption = languageOptions.getOrNull(selectedLanguageIndex),
                        optionsCount = languageOptions.size,
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            showSourceSelection = true
                        }
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    if (showSourceSelection) {
                        // Frozen snapshot for the open sheet: live alternates updates
                        // and position-tick recompositions must never change the
                        // list under the user's finger (the old live-list sheet
                        // jumped/reordered as discovery tiers landed).
                        val frozenOptions = remember(showSourceSelection, track.id) { languageOptions }
                        val frozenSelectedIndex = remember(showSourceSelection, track.id) { selectedLanguageIndex }
                        val savedLyricsOption = remember(showSourceSelection, track.id, track.lyrics, frozenOptions) {
                            if (track.lyrics.isNotBlank() &&
                                frozenOptions.none { it.providerId == "saved" || it.providerId == "existing_track" }
                            ) {
                                val (code, label) = LyricsMetadataNormalizer.detectLyricsLanguage(track.lyrics)
                                LyricsLanguageOption(
                                    providerId = "saved",
                                    languageCode = code,
                                    languageLabel = label,
                                    lyrics = track.lyrics,
                                    isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(track.lyrics) != null
                                )
                            } else {
                                null
                            }
                        }
                        LyricsSourceSelectionSheet(
                            track = track,
                            options = frozenOptions,
                            selectedIndex = frozenSelectedIndex,
                            savedOption = savedLyricsOption,
                            onDismiss = { showSourceSelection = false },
                            onSelectOption = { option ->
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                onSelectLanguageOption(option)
                                showSourceSelection = false
                            },
                            showRomanized = showRomanized,
                            showTranslation = showTranslation,
                            hasAnyRomanization = hasAnyRomanization,
                            hasAnyTranslation = hasAnyTranslation,
                            onToggleRomanized = {
                                showRomanized = !showRomanized
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            },
                            onToggleTranslation = {
                                showTranslation = !showTranslation
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            },
                            showWordHighlight = showWordHighlight,
                            hasWordHighlight = isSyncedLyrics && parsedLines.any { !it.syncedLine?.words.isNullOrEmpty() },
                            onToggleWordHighlight = {
                                showWordHighlight = !showWordHighlight
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            }
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(4.dp))
                }

                if (parsedLines.isEmpty()) {
                    LyricsEmptyState(
                        isFetchingOnline = isFetchingOnline,
                        statusHint = lyricsStatusHint,
                        onFetchOnlineLyrics = onFetchOnlineLyrics,
                        onOpenCustomSearch = {
                            searchTitleInput = track.title
                            searchArtistInput = track.artist
                            showCustomSearchDialog = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                } else {
                    LyricsLazyList(
                        listState = listState,
                        parsedLines = parsedLines,
                        syncedLines = syncedLines,
                        activeIndexState = activeIndexState,
                        isSyncedLyrics = isSyncedLyrics,
                        showRomanized = showRomanized,
                        showTranslation = showTranslation,
                        bypassRowAnimation = bypassRowAnimation,
                        interpolatedPosMsState = interpolatedPosMsState,
                        offsetMsProvider = offsetMsProvider,
                        activeWordBrush = activeWordBrush,
                        activeContainerBaseColor = activeContainerBaseColor,
                        primaryColor = appColors.primary,
                        secondaryColor = appColors.secondary,
                        textPrimaryColor = appColors.textPrimary,
                        textMutedColor = appColors.textMuted,
                        onWordSeekTargetMs = stableLyricSeekToMs,
                        onLineSeekTargetMs = stableLyricSeekToMs,
                        showWordHighlight = showWordHighlight,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }

                LyricsFooterBar(
                    isAutoScrollEnabled = isAutoScrollEnabled,
                    isUserScrollingManual = isUserScrollingManual,
                    onToggleAutoScroll = { isAutoScrollEnabled = !isAutoScrollEnabled }
                )
            }

            LyricsResumeSyncFab(
                visible = isUserScrollingManual && parsedLines.isNotEmpty() && isSyncedLyrics,
                enableShadowElevation = enableShadowElevation,
                onResumeSync = {
                    isUserScrollingManual = false
                    haptic.safePerform(HapticFeedbackType.LongPress)
                    scope.launch {
                        val fallbackOffsetPx = -with(density) { 160.dp.roundToPx() }
                        val curIdx = activeIndexState.value
                        if (curIdx in parsedLines.indices) {
                            smoothScrollToLyricLine(
                                listState = listState,
                                targetIndex = curIdx,
                                fallbackOffsetPx = fallbackOffsetPx,
                                immediate = false
                            )
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 48.dp)
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    track: DownloadedTrack?,
    lyricsOverride: String? = null,
    currentPositionFlow: StateFlow<Float>,
    isPlaying: Boolean = true,
    playbackSpeed: Float = 1.0f,
    isFetchingOnline: Boolean = false,
    lyricsStatusHint: String? = null,
    onFetchOnlineLyrics: () -> Unit = {},
    onSearchCustomLyrics: (String, String) -> Unit = { _, _ -> },
    onSeek: (Float, Boolean) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    languageOptions: List<LyricsLanguageOption> = emptyList(),
    selectedLanguageIndex: Int = 0,
    onSelectLanguageIndex: (Int) -> Unit = {},
    onSelectLanguageOption: (LyricsLanguageOption) -> Unit = {}
) {
    if (track == null) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Black,
        dragHandle = null,
        modifier = Modifier.fillMaxSize()
    ) {
        LyricsPanel(
            track = track,
            lyricsOverride = lyricsOverride,
            currentPositionFlow = currentPositionFlow,
            isPlaying = isPlaying,
            playbackSpeed = playbackSpeed,
            isFetchingOnline = isFetchingOnline,
            lyricsStatusHint = lyricsStatusHint,
            onFetchOnlineLyrics = onFetchOnlineLyrics,
            onSearchCustomLyrics = onSearchCustomLyrics,
            onSeek = onSeek,
            onDismiss = onDismiss,
            modifier = Modifier.fillMaxSize(),
            languageOptions = languageOptions,
            selectedLanguageIndex = selectedLanguageIndex,
            onSelectLanguageIndex = onSelectLanguageIndex,
            onSelectLanguageOption = onSelectLanguageOption
        )
    }
}
