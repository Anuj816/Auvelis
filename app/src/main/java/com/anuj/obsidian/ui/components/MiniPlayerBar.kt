package com.anuj.obsidian.ui.components

import com.anuj.obsidian.ui.theme.LocalGlassIntensity
import com.anuj.obsidian.ui.theme.glassAlphaFor
import com.anuj.obsidian.ui.theme.DesignTokens
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.anuj.obsidian.ui.animation.AnimatedPlayPauseIcon
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.SharedArtworkCacheRegistry
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.luminance
import com.anuj.obsidian.ui.util.ArtworkPaletteCache
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.animation.nonArtContentTransition
import com.anuj.obsidian.ui.animation.sharedAlbumArt
import com.anuj.obsidian.ui.animation.sharedTrackArtist
import com.anuj.obsidian.ui.animation.sharedTrackTitle
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val MiniPreviewShape = ObsidianShapes.Dp20
private val MiniBarCardShape = ObsidianShapes.Dp20
private val MiniArtShape = ObsidianShapes.Dp12
private val MiniFormatChipShape = ObsidianShapes.Dp6
private val MiniThumbSmallShape = ObsidianShapes.Dp9
private val MiniThumbNextShape = ObsidianShapes.Dp9

@Composable
fun MiniPlayerBar(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    track: DownloadedTrack?,
    isPlaying: Boolean,
    playbackSpeed: Float = 1.0f,
    currentPositionFlow: StateFlow<Float> = MutableStateFlow(0f),
    durationSeconds: Int = 1,
    previousTrack: DownloadedTrack? = null,
    nextTrack: DownloadedTrack? = null,
    loadingType: PlaybackLoadingType = PlaybackLoadingType.NONE,
    onVerticalDrag: (Float) -> Unit = {},
    onVerticalDragEnd: (Float) -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
    onPlayNext: () -> Unit = {},
    onPlayPrevious: (Boolean) -> Unit = {},
    onSeek: (Float, Boolean) -> Unit = { _, _ -> },
    onClosePlayer: () -> Unit = {},
    onClickBar: () -> Unit = {}
) {
    val currentTrack = track ?: return
    val colors = ObsidianTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val staticPerfFlags by remember {
        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
            .map { it.allowRgb565 to it.isReducedMotion }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.let {
            it.allowRgb565 to it.isReducedMotion
        }
    )
    val allowRgb565 = staticPerfFlags.first
    val isReducedMotion = LocalReducedMotion.current || staticPerfFlags.second
    val safeDuration = durationSeconds.coerceAtLeast(currentTrack.durationSeconds).coerceAtLeast(1)
    val horizontalDragAnim = remember { Animatable(0f) }
    var horizontalSnapJob by remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val dragOffsetPx = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val compactArtSize by animateDpAsState(
        targetValue = if (compact) 38.dp else 46.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
            stiffness = 420f
        ),
        label = "mini_art_size"
    )
    val compactButtonSize by animateDpAsState(
        targetValue = if (compact) 40.dp else 48.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
            stiffness = 420f
        ),
        label = "mini_button_size"
    )
    val compactIconSize by animateDpAsState(
        targetValue = if (compact) 23.dp else 27.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
            stiffness = 420f
        ),
        label = "mini_icon_size"
    )
    val compactRowPadV by animateDpAsState(
        targetValue = if (compact) 5.dp else 9.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
            stiffness = 420f
        ),
        label = "mini_row_pad_v"
    )
    var isDraggingHorizontally by remember { androidx.compose.runtime.mutableStateOf(false) }
    val latestTrackId by androidx.compose.runtime.rememberUpdatedState(currentTrack.id)
    val latestOnVerticalDrag by androidx.compose.runtime.rememberUpdatedState(onVerticalDrag)
    val latestOnVerticalDragEnd by androidx.compose.runtime.rememberUpdatedState(onVerticalDragEnd)
    val latestOnPlayNext by androidx.compose.runtime.rememberUpdatedState(onPlayNext)
    val latestOnPlayPrevious by androidx.compose.runtime.rememberUpdatedState(onPlayPrevious)
    val playbackArtRevision by ArtworkAvailabilityCache.playbackArtworkRevision.collectAsStateWithLifecycle()

    // Palette prewarm: extract the playing track's colors now (miniplayer
    // is composed at playback start) so the full player's adapted
    // background is a cache hit the moment it opens.
    LaunchedEffect(currentTrack.id) {
        try {
            ArtworkPaletteCache.extractColors(
                context = context,
                track = currentTrack,
                fallbackPrimary = colors.primary,
                fallbackSecondary = colors.secondary,
                fallbackBackground = Color.Black
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Cache warm is best-effort; the sheet extracts on demand.
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        val colorScheme = MaterialTheme.colorScheme
        val glassFillAlpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)
        val m3Border = BorderStroke(0.75.dp, colorScheme.outlineVariant.copy(alpha = 0.35f))
        // Tint an opaque palette surface: lerping the near-transparent glass token with
        // the accent produced a washed-out near-white bar whose light text was unreadable.
        val miniBarBaseColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha)
        val miniBarSheenBrush = remember(isReducedMotion) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (isReducedMotion) 0f else 0.07f),
                0.42f to Color.Transparent,
                1f to Color.Black.copy(alpha = if (isReducedMotion) 0f else 0.10f)
            )
        }
        val miniBarContainerColor = remember(miniBarBaseColor, colors.primary) {
            androidx.compose.ui.graphics.lerp(miniBarBaseColor, colors.primary, 0.07f).copy(alpha = 0.98f)
        }
        val miniArtRimColor = remember(colorScheme.outlineVariant) {
            colorScheme.outlineVariant.copy(alpha = 0.42f)
        }
        // Left Edge Peeking Previous Song Preview (mounted strictly during active horizontal drag)
        if (isDraggingHorizontally && previousTrack != null) {
            Surface(
                shape = MiniPreviewShape,
                color = colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha),
                border = m3Border,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .height(58.dp)
                    .widthIn(max = 170.dp)
                    .graphicsLayer {
                        val d = dragOffsetPx.floatValue
                        val revealAlpha = if (d > 4f) (d / 110f).coerceIn(0f, 1f) else 0f
                        alpha = revealAlpha
                        scaleX = 0.92f + 0.08f * revealAlpha
                        scaleY = 0.92f + 0.08f * revealAlpha
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer {
                                shape = MiniThumbSmallShape
                                clip = true
                            }
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha))
                            .border(0.75.dp, miniArtRimColor, MiniThumbSmallShape)
                    ) {
                        val hasPrevMiniArt = remember(previousTrack.id, previousTrack.albumArtUrl, previousTrack.localFilePath, playbackArtRevision) {
                            hasRealArtwork(previousTrack)
                        }
                        var prevMiniFailed by remember(previousTrack.id, previousTrack.albumArtUrl, previousTrack.localFilePath, playbackArtRevision) {
                            mutableStateOf(false)
                        }
                        if (hasPrevMiniArt && !prevMiniFailed) {
                            AsyncImage(
                                model = remember(previousTrack.id, previousTrack.albumArtUrl, previousTrack.localFilePath, allowRgb565, playbackArtRevision) {
                                    ImageRequest.Builder(context)
                                        .data(previousTrack)
                                        .memoryCacheKey("mini_peek_${previousTrack.id}_${previousTrack.albumArtUrl.hashCode()}")
                                        .size(128)
                                        .allowRgb565(allowRgb565)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(false)
                                        .build()
                                },
                                onSuccess = { prevMiniFailed = false },
                                onError = { prevMiniFailed = true },
                                contentDescription = previousTrack.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            TrackArtworkPlaceholder(
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 7.dp,
                                iconSize = 16.dp
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Previous",
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = previousTrack.title,
                            color = colors.textPrimary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = DesignTokens.Type.caption,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.15).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Right Edge Peeking Next Song Preview (mounted strictly during active horizontal drag)
        if (isDraggingHorizontally && nextTrack != null) {
            Surface(
                onClick = {
                    ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                    onPlayNext()
                },
                shape = MiniPreviewShape,
                color = colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha),
                border = m3Border,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(58.dp)
                    .widthIn(max = 175.dp)
                    .graphicsLayer {
                        val d = dragOffsetPx.floatValue
                        val revealAlpha = if (d < -4f) ((-d) / 110f).coerceIn(0f, 1f) else 0f
                        alpha = revealAlpha
                        scaleX = 0.92f + 0.08f * revealAlpha
                        scaleY = 0.92f + 0.08f * revealAlpha
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .graphicsLayer {
                                val d = dragOffsetPx.floatValue
                                alpha = if (d < -18f) ((-d - 18f) / 60f).coerceIn(0f, 1f) else 0f
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next",
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = nextTrack.title,
                            color = colors.textPrimary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = DesignTokens.Type.caption,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.15).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer {
                                shape = MiniThumbNextShape
                                clip = true
                            }
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha))
                            .border(0.75.dp, miniArtRimColor, MiniThumbNextShape)
                    ) {
                        val hasNextMiniArt = remember(nextTrack.id, nextTrack.albumArtUrl, nextTrack.localFilePath, playbackArtRevision) {
                            hasRealArtwork(nextTrack)
                        }
                        var nextMiniFailed by remember(nextTrack.id, nextTrack.albumArtUrl, nextTrack.localFilePath, playbackArtRevision) {
                            mutableStateOf(false)
                        }
                        if (hasNextMiniArt && !nextMiniFailed) {
                            AsyncImage(
                                model = remember(nextTrack.id, nextTrack.albumArtUrl, nextTrack.localFilePath, allowRgb565, playbackArtRevision) {
                                    ImageRequest.Builder(context)
                                        .data(nextTrack)
                                        .memoryCacheKey("mini_peek_${nextTrack.id}_${nextTrack.albumArtUrl.hashCode()}")
                                        .size(128)
                                        .allowRgb565(allowRgb565)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(false)
                                        .build()
                                },
                                onSuccess = { nextMiniFailed = false },
                                onError = { nextMiniFailed = true },
                                contentDescription = "Next: ${nextTrack.title}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            TrackArtworkPlaceholder(
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 7.dp,
                                iconSize = 16.dp
                            )
                        }
                    }
                }
            }
        }

        // Main MiniPlayer Card with smooth horizontal drag offset (centered cleanly with zero overlap)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val d = dragOffsetPx.floatValue
                    translationX = d
                    if (!isReducedMotion && kotlin.math.abs(d) > 0.5f) {
                        val dragFrac = (kotlin.math.abs(d) / 220f).coerceIn(0f, 1f)
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
                            pivotFractionX = if (d > 0f) 0f else 1f,
                            pivotFractionY = 0.5f
                        )
                        val s = 1f - dragFrac * 0.032f
                        scaleX = s
                        scaleY = s
                    }
                }
                // Gesture arbitration strategy:
                // 1) `.clickable { onClickBar() }` is outer to `.pointerInput`, so in PointerEventPass.Main
                //    children (Play/Pause, Next IconButtons, MiniPlayerSeekbar) run FIRST, then this
                //    unified drag recognizer runs SECOND, and `.clickable` runs LAST.
                // 2) We do NOT consume down or sub-touchSlop moves, so clean taps on Play/Pause, Next,
                //    or the bar body always fire reliably without gesture theft, and child seekbar drags
                //    (which consume in Main) immediately abort bar dragging.
                // 3) Once movement exceeds `viewConfiguration.touchSlop`, we lock strictly to a single
                //    axis (horizontal track swipe vs vertical expand drag) and consume pointer changes so
                //    `.clickable` cancels and never accidentally expands the player after a swipe.
                .clickable { onClickBar() }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val touchSlop = viewConfiguration.touchSlop
                        var totalDx = 0f
                        var totalDy = 0f
                        // 0 = undecided, 1 = horizontal track swipe, 2 = vertical expand drag
                        var lockedAxis = 0
                        var velocityTracker: VelocityTracker? = null
                        var endedCleanly = false

                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                if (change.changedToUpIgnoreConsumed()) {
                                    if (lockedAxis != 0) {
                                        change.consume()
                                        endedCleanly = true
                                    }
                                    break
                                }

                                // If a child control (e.g., MiniPlayerSeekbar) already claimed this pointer, yield immediately.
                                if (lockedAxis == 0 && change.isConsumed) {
                                    break
                                }

                                val delta = change.positionChange()
                                if (delta.x == 0f && delta.y == 0f) continue

                                if (lockedAxis == 0) {
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    val absX = kotlin.math.abs(totalDx)
                                    val absY = kotlin.math.abs(totalDy)
                                    if (kotlin.math.hypot(absX.toDouble(), absY.toDouble()) >= touchSlop) {
                                        val tracker = VelocityTracker()
                                        tracker.addPosition(down.uptimeMillis, down.position)
                                        tracker.addPosition(change.uptimeMillis, change.position)
                                        velocityTracker = tracker
                                        change.consume()
                                        if (absX >= absY) {
                                            lockedAxis = 1
                                            isDraggingHorizontally = true
                                            horizontalSnapJob?.cancel()
                                            horizontalSnapJob = null
                                            dragOffsetPx.floatValue = (dragOffsetPx.floatValue + totalDx).coerceIn(-220f, 220f)
                                        } else {
                                            lockedAxis = 2
                                            latestOnVerticalDrag(totalDy)
                                        }
                                    }
                                } else {
                                    change.consume()
                                    velocityTracker?.addPosition(change.uptimeMillis, change.position)
                                    if (lockedAxis == 1) {
                                        dragOffsetPx.floatValue = (dragOffsetPx.floatValue + delta.x).coerceIn(-220f, 220f)
                                    } else {
                                        latestOnVerticalDrag(delta.y)
                                    }
                                }
                            }
                        } finally {
                            when (lockedAxis) {
                                1 -> {
                                    val finalDelta = dragOffsetPx.floatValue
                                    val velX = if (endedCleanly) {
                                        (velocityTracker?.calculateVelocity()?.x ?: 0f).coerceIn(-3000f, 3000f)
                                    } else {
                                        0f
                                    }
                                    horizontalSnapJob?.cancel()
                                    horizontalSnapJob = scope.launch {
                                        try {
                                            if (endedCleanly) {
                                                if (finalDelta < -62f || (velX < -580f && finalDelta < -20f)) {
                                                    ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                                                    latestOnPlayNext()
                                                } else if (finalDelta > 62f || (velX > 580f && finalDelta > 20f)) {
                                                    ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                                                    latestOnPlayPrevious(true)
                                                }
                                            }
                                            horizontalDragAnim.snapTo(finalDelta)
                                            horizontalDragAnim.animateTo(
                                                targetValue = 0f,
                                                initialVelocity = (velX * 0.25f).coerceIn(-1000f, 1000f),
                                                animationSpec = ObsidianMotion.GestureSettlingSpring
                                            ) {
                                                dragOffsetPx.floatValue = value
                                            }
                                        } finally {
                                            if (kotlin.math.abs(dragOffsetPx.floatValue) < 1f) {
                                                isDraggingHorizontally = false
                                            }
                                        }
                                    }
                                }
                                2 -> {
                                    val velY = if (endedCleanly) {
                                        (velocityTracker?.calculateVelocity()?.y ?: 0f).coerceIn(-3000f, 3000f)
                                    } else {
                                        0f
                                    }
                                    latestOnVerticalDragEnd(velY)
                                }
                            }
                        }
                    }
                }
                .testTag("mini_player_bar"),
            shape = MiniBarCardShape,
            color = miniBarContainerColor,
            border = m3Border,
            tonalElevation = 0.dp,
            shadowElevation = 10.dp
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(miniBarSheenBrush)
            ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = if (compact) 8.dp else 10.dp, end = 4.dp, top = compactRowPadV, bottom = compactRowPadV - 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val previousArtCacheKeySlot = remember { arrayOfNulls<coil.memory.MemoryCache.Key>(1) }
                    val currentArtCacheKey = remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath) {
                        coil.memory.MemoryCache.Key("mini_art_${currentTrack.id}_${currentTrack.albumArtUrl.hashCode()}")
                    }
                    val miniImageLoader = remember(context) { coil.Coil.imageLoader(context) }
                    val warmSharedPlaceholder = remember(currentTrack.id, currentArtCacheKey, playbackArtRevision, miniImageLoader) {
                        val candidate = SharedArtworkCacheRegistry.getWarmPlaceholder(currentTrack.id)
                        val memCache = miniImageLoader.memoryCache
                        when {
                            memCache?.get(currentArtCacheKey) != null -> currentArtCacheKey
                            candidate != null && memCache?.get(candidate) != null -> candidate
                            else -> null
                        }
                    }
                    val resolvedPlaceholderKey = remember(currentTrack.id, warmSharedPlaceholder) {
                        // Never seed a new track with the previous cover - that stale placeholder
                        // is exactly the mini flash. Warm art for this track, or nothing.
                        warmSharedPlaceholder
                    }
                    val hasWarmSameTrackArt = warmSharedPlaceholder != null
                    Box(
                        modifier = Modifier
                            .size(compactArtSize)
                            .testTag("mini_player_artwork")
                            .sharedAlbumArt(currentTrack.id, MiniArtShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassFillAlpha))
                            .border(0.75.dp, miniArtRimColor, MiniArtShape),
                        contentAlignment = Alignment.Center
                    ) {
                        val hasCurrentMiniArt = remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, playbackArtRevision) {
                            hasRealArtwork(currentTrack)
                        }
                        var currentMiniLoaded by remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, playbackArtRevision) {
                            mutableStateOf(hasWarmSameTrackArt)
                        }
                        var currentMiniFailed by remember(currentTrack.id, currentTrack.albumArtUrl, currentTrack.localFilePath, playbackArtRevision) {
                            mutableStateOf(false)
                        }
                        if (!hasCurrentMiniArt || (currentMiniFailed && !hasWarmSameTrackArt) || (!currentMiniLoaded && !hasWarmSameTrackArt)) {
                            TrackArtworkPlaceholder(
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 11.dp,
                                iconSize = 20.dp
                            )
                        }
                        if (hasCurrentMiniArt && (!currentMiniFailed || hasWarmSameTrackArt)) {
                            val expectedTrackId = currentTrack.id
                            AsyncImage(
                                model = remember(
                                    currentTrack.id,
                                    currentTrack.albumArtUrl,
                                    currentTrack.localFilePath,
                                    allowRgb565,
                                    isReducedMotion,
                                    resolvedPlaceholderKey,
                                    hasWarmSameTrackArt,
                                    playbackArtRevision
                                ) {
                                    ImageRequest.Builder(context)
                                        .data(currentTrack)
                                        .size(160)
                                        .allowRgb565(allowRgb565)
                                        .precision(coil.size.Precision.INEXACT)
                                        .memoryCacheKey(currentArtCacheKey)
                                        .placeholderMemoryCacheKey(resolvedPlaceholderKey)
                                        .apply {
                                            if (isReducedMotion || hasWarmSameTrackArt) {
                                                crossfade(false)
                                            } else {
                                                crossfade(MotionSpec.TrackCrossfadeDurationMs)
                                            }
                                        }
                                        .build()
                                },
                                onSuccess = {
                                    currentMiniLoaded = true
                                    currentMiniFailed = false
                                    SharedArtworkCacheRegistry.recordMini(expectedTrackId, currentArtCacheKey)
                                    if (latestTrackId == expectedTrackId) {
                                        previousArtCacheKeySlot[0] = currentArtCacheKey
                                    }
                                },
                                onError = {
                                    if (!hasWarmSameTrackArt) {
                                        currentMiniFailed = true
                                        currentMiniLoaded = false
                                    }
                                },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    AnimatedContent(
                        targetState = currentTrack,
                        contentKey = { it.id },
                        transitionSpec = {
                            val spec = if (isReducedMotion) {
                                ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut
                            } else {
                                (fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                                    slideInVertically(MotionSpec.SpringSmoothIntOffset) { it / 3 })
                                    .togetherWith(
                                        fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                                            slideOutVertically(MotionSpec.SpringSmoothIntOffset) { -it / 3 }
                                    )
                            }
                            spec.using(SizeTransform(clip = false) { _, _ -> snap() })
                        },
                        label = "mini_player_track_text",
                        modifier = Modifier.weight(1f)
                    ) { animTrack ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            MarqueeText(
                                text = animTrack.title,
                                style = TextStyle(
                                    color = colors.textPrimary,
                                    fontFamily = ObsidianTheme.displayFont,
                                    fontSize = DesignTokens.Type.headline,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.23).sp
                                ),
                                reducedMotion = isReducedMotion,
                                active = isPlaying,
                                modifier = Modifier
                                    .sharedTrackTitle(animTrack.id, alignment = Alignment.CenterStart)
                                    .testTag("mini_player_title")
                            )
                            Spacer(modifier = Modifier.height(1.dp))
                            MarqueeText(
                                text = animTrack.artist.ifBlank { "Unknown Artist" },
                                style = TextStyle(
                                    color = androidx.compose.ui.graphics.lerp(
                                        colorScheme.onSurfaceVariant,
                                        colorScheme.onSurface,
                                        if (colorScheme.background.luminance() < 0.5f) 0.7f else 0.6f
                                    ),
                                    fontFamily = ObsidianTheme.bodyFont,
                                    fontSize = DesignTokens.Type.body,
                                    letterSpacing = (-0.08).sp
                                ),
                                reducedMotion = isReducedMotion,
                                active = isPlaying,
                                modifier = Modifier
                                    .sharedTrackArtist(animTrack.id, alignment = Alignment.CenterStart)
                                    .testTag("mini_player_artist")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.nonArtContentTransition(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val miniPlayPauseLabel = when {
                            loadingType.isRecovering -> "Recovering audio"
                            loadingType != PlaybackLoadingType.NONE -> "Loading playback"
                            isPlaying -> "Pause ${currentTrack.title}"
                            else -> "Play ${currentTrack.title}"
                        }
                        IconButton(
                            onClick = {
                                ObsidianHapticService.onPlayPause(isPlayingAfterToggle = !isPlaying, view = view)
                                onTogglePlayPause()
                            },
                            modifier = Modifier
                                .size(compactButtonSize)
                                .semantics {
                                    contentDescription = miniPlayPauseLabel
                                }
                                .pressSpring(scaleDown = 0.86f)
                                .testTag("mini_player_play_pause")
                        ) {
                            if (loadingType != PlaybackLoadingType.NONE) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(21.dp),
                                    color = colors.textPrimary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                AnimatedPlayPauseIcon(
                                    isPlaying = isPlaying,
                                    tint = colors.textPrimary,
                                    size = compactIconSize
                                )
                            }
                        }
                    }
                }

                if (!compact) {
                MiniPlayerSeekbar(
                    trackId = currentTrack.id,
                    safeDuration = safeDuration,
                    isPlaying = isPlaying,
                    playbackSpeed = playbackSpeed,
                    currentPositionFlow = currentPositionFlow,
                    primaryColor = colors.primary,
                    trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    onSeek = onSeek,
                    modifier = Modifier.nonArtContentTransition()
                )
                }
            }
            }
        }
    }
}

private class MiniSeekClockAnchor(
    var anchorSec: Float = 0f,
    var timeSinceAnchorSec: Float = 0f
)

@androidx.annotation.VisibleForTesting
internal object MiniPlayerSeekbarRecompositionProbes {
    @Volatile
    var enabled: Boolean = false
    val seekbarBodyCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun reset() {
        seekbarBodyCount.set(0)
    }
}

@Composable
internal fun MiniPlayerSeekbar(
    trackId: Long,
    safeDuration: Int,
    isPlaying: Boolean,
    playbackSpeed: Float,
    currentPositionFlow: StateFlow<Float>,
    primaryColor: Color,
    trackColor: Color,
    onSeek: (Float, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (MiniPlayerSeekbarRecompositionProbes.enabled) {
        MiniPlayerSeekbarRecompositionProbes.seekbarBodyCount.incrementAndGet()
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestDuration by androidx.compose.runtime.rememberUpdatedState(safeDuration)
    val latestOnSeek by androidx.compose.runtime.rememberUpdatedState(onSeek)
    val latestIsPlaying by androidx.compose.runtime.rememberUpdatedState(isPlaying)
    val latestSpeed by androidx.compose.runtime.rememberUpdatedState(playbackSpeed.coerceIn(0.25f, 3.0f))

    val isScrubbingMiniState = remember { androidx.compose.runtime.mutableStateOf(false) }
    val scrubPositionState = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val postSeekHoldMiniState = remember { androidx.compose.runtime.mutableStateOf<Float?>(null) }
    val postSeekCommitTimeMsState = remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val postSeekHoldGenState = remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    val clockAnchor = remember {
        val initSec = currentPositionFlow.value.let { if (it.isFinite() && it >= 0f) it else 0f }
        MiniSeekClockAnchor(anchorSec = initSec, timeSinceAnchorSec = 0.65f)
    }
    val wakeVSyncChannel = remember {
        kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    }
    val smoothPosState = remember { androidx.compose.runtime.mutableFloatStateOf(clockAnchor.anchorSec) }
    val boundMiniTrackId = remember { androidx.compose.runtime.mutableLongStateOf(trackId) }
    if (boundMiniTrackId.longValue != trackId) {
        boundMiniTrackId.longValue = trackId
        val initSec = currentPositionFlow.value.let { if (it.isFinite() && it >= 0f) it else 0f }
        isScrubbingMiniState.value = false
        scrubPositionState.floatValue = initSec
        postSeekHoldMiniState.value = null
        clockAnchor.anchorSec = initSec
        clockAnchor.timeSinceAnchorSec = 0f
        smoothPosState.floatValue = initSec
    }

    val seekView = LocalView.current

    // Lifecycle-scoped position collector: pauses automatically when app is backgrounded or FullPlayer covers it
    androidx.compose.runtime.LaunchedEffect(lifecycleOwner, trackId, currentPositionFlow) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            currentPositionFlow.collect { pos ->
                // STRICT SCRUB GATE: never let live position ticks fight the user's scrub thumb
                if (isScrubbingMiniState.value) return@collect
                if (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.fullPlayerOpaqueFlow.value) return@collect

                val safeSec = if (pos.isFinite() && pos >= 0f) pos else 0f
                val target = postSeekHoldMiniState.value
                if (target != null) {
                    val elapsedSinceCommit = System.currentTimeMillis() - postSeekCommitTimeMsState.longValue
                    if (elapsedSinceCommit >= 250L && kotlin.math.abs(safeSec - target) < 0.75f) {
                        postSeekHoldMiniState.value = null
                    }
                }
                if (postSeekHoldMiniState.value != null) return@collect

                clockAnchor.anchorSec = safeSec
                clockAnchor.timeSinceAnchorSec = 0f
                wakeVSyncChannel.trySend(Unit)
                val driftSec = safeSec - smoothPosState.floatValue
                if (!latestIsPlaying || kotlin.math.abs(driftSec) > 0.65f || safeSec < 0.08f) {
                    smoothPosState.floatValue = safeSec
                }
            }
        }
    }

    // Display-VSync phase-locked interpolator: glides continuously at 60/90/120Hz in drawWithCache
    // (0 recompositions, single GPU drawRoundRect), suspending cleanly on stalls, scrubbing, or
    // when FullPlayer covers the MiniPlayer.
    val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current
    androidx.compose.runtime.LaunchedEffect(lifecycleOwner, trackId, isPlaying, isReducedMotion) {
        if (!isPlaying || isReducedMotion) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!isScrubbingMiniState.value && postSeekHoldMiniState.value == null) {
                val resumeSec = currentPositionFlow.value.let { if (it.isFinite() && it >= 0f) it else 0f }
                clockAnchor.anchorSec = resumeSec
                clockAnchor.timeSinceAnchorSec = 0f
                // Glide on resume; snap only for real discontinuities (seeks,
                // long player sessions) so reopening never teleports the bar.
                if (kotlin.math.abs(resumeSec - smoothPosState.floatValue) > 0.65f) {
                    smoothPosState.floatValue = resumeSec
                }
            }

            var lastFrameNanos = 0L
            while (isActive) {
                if (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.fullPlayerOpaqueFlow.value ||
                    isScrubbingMiniState.value ||
                    postSeekHoldMiniState.value != null ||
                    clockAnchor.timeSinceAnchorSec >= 1.25f
                ) {
                    lastFrameNanos = 0L
                    wakeVSyncChannel.receive()
                    continue
                }
                androidx.compose.runtime.withFrameNanos { frameNanos ->
                    if (!isScrubbingMiniState.value &&
                        postSeekHoldMiniState.value == null &&
                        !com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.fullPlayerOpaqueFlow.value
                    ) {
                        val dt = if (lastFrameNanos == 0L) 0.016f
                        else (((frameNanos - lastFrameNanos).coerceAtLeast(0L)) / 1_000_000_000.0)
                            .toFloat()
                            .coerceIn(0f, 0.1f)
                        if (dt > 0f) {
                            clockAnchor.timeSinceAnchorSec += dt
                            if (clockAnchor.timeSinceAnchorSec <= 0.65f) {
                                val dur = latestDuration.coerceAtLeast(1).toFloat()
                                val speed = latestSpeed
                                val targetSec = (clockAnchor.anchorSec + clockAnchor.timeSinceAnchorSec * speed)
                                    .coerceIn(0f, dur)
                                val current = smoothPosState.floatValue
                                val error = targetSec - current
                                val next = when {
                                    kotlin.math.abs(error) > 0.65f -> targetSec
                                    error >= -0.02f -> {
                                        val correction = error * (dt * 6.5f).coerceIn(0f, 0.35f)
                                        (current + (dt * speed + correction).coerceAtLeast(0f)).coerceIn(0f, dur)
                                    }
                                    else -> {
                                        (current + dt * speed * 0.30f).coerceIn(0f, dur)
                                    }
                                }
                                if (next != current) {
                                    smoothPosState.floatValue = next
                                }
                            }
                        }
                    }
                    lastFrameNanos = frameNanos
                }
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(trackId) {
        androidx.compose.runtime.snapshotFlow { postSeekHoldGenState.longValue }
            .collect {
                if (postSeekHoldMiniState.value != null) {
                    kotlinx.coroutines.delay(1600L)
                    postSeekHoldMiniState.value = null
                    clockAnchor.timeSinceAnchorSec = 0f
                    wakeVSyncChannel.trySend(Unit)
                }
            }
    }

    // Non-delegated derivedStateOf read strictly inside .semantics { ... } -> 0 recompositions during playback!
    val semanticMiniPosSecState = androidx.compose.runtime.remember(trackId) {
        androidx.compose.runtime.derivedStateOf { smoothPosState.floatValue.toInt().coerceAtLeast(0) }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
            .semantics(mergeDescendants = true) {
                val durFloat = safeDuration.coerceAtLeast(1).toFloat()
                val curFrac = (semanticMiniPosSecState.value.toFloat() / durFloat).coerceIn(0f, 1f)
                contentDescription = "Playback progress"
                progressBarRangeInfo = ProgressBarRangeInfo(current = curFrac, range = 0f..1f)
                setProgress { targetFraction ->
                    val clamped = targetFraction.coerceIn(0f, 1f)
                    val targetSec = clamped * durFloat
                    smoothPosState.floatValue = targetSec
                    ObsidianHapticService.onSeekCommit(view = seekView)
                    latestOnSeek(targetSec, false)
                    true
                }
            }
            .testTag("mini_player_seekbar")
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat()
                        val dur = latestDuration.coerceAtLeast(1)
                        if (w > 0f && offset.x.isFinite()) {
                            val frac = (offset.x / w).coerceIn(0f, 1f)
                            ObsidianHapticService.onSeekStart(initialFraction = frac, view = seekView)
                            val targetPos = (frac * dur).coerceIn(0f, dur.toFloat())
                            scrubPositionState.floatValue = targetPos
                            isScrubbingMiniState.value = true
                            latestOnSeek(targetPos, true)
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        val w = size.width.toFloat()
                        val dur = latestDuration.coerceAtLeast(1)
                        if (w > 0f && change.position.x.isFinite()) {
                            change.consume()
                            val frac = (change.position.x / w).coerceIn(0f, 1f)
                            val targetPos = (frac * dur).coerceIn(0f, dur.toFloat())
                            scrubPositionState.floatValue = targetPos
                            isScrubbingMiniState.value = true
                            latestOnSeek(targetPos, true)
                            ObsidianHapticService.onSeekScrubProgress(fraction = frac, view = seekView)
                        }
                    },
                    onDragEnd = {
                        val dur = latestDuration.coerceAtLeast(1)
                        val finalPos = scrubPositionState.floatValue.coerceIn(0f, dur.toFloat())
                        postSeekCommitTimeMsState.longValue = System.currentTimeMillis()
                        postSeekHoldMiniState.value = finalPos
                        postSeekHoldGenState.longValue++
                        clockAnchor.anchorSec = finalPos
                        clockAnchor.timeSinceAnchorSec = 0f
                        smoothPosState.floatValue = finalPos
                        latestOnSeek(finalPos, false)
                        isScrubbingMiniState.value = false
                        ObsidianHapticService.onSeekCommit(view = seekView)
                    },
                    onDragCancel = {
                        val dur = latestDuration.coerceAtLeast(1)
                        val finalPos = scrubPositionState.floatValue.coerceIn(0f, dur.toFloat())
                        postSeekCommitTimeMsState.longValue = System.currentTimeMillis()
                        postSeekHoldMiniState.value = finalPos
                        postSeekHoldGenState.longValue++
                        clockAnchor.anchorSec = finalPos
                        clockAnchor.timeSinceAnchorSec = 0f
                        smoothPosState.floatValue = finalPos
                        latestOnSeek(finalPos, false)
                        isScrubbingMiniState.value = false
                        ObsidianHapticService.onSeekCancel()
                    }
                )
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        MiniPlayerSeekbarTrackCanvas(
            safeDuration = safeDuration,
            primaryColor = primaryColor,
            trackColor = trackColor,
            isScrubbingMiniState = isScrubbingMiniState,
            scrubPositionState = scrubPositionState,
            postSeekHoldMiniState = postSeekHoldMiniState,
            smoothPosState = smoothPosState
        )
    }
}

@Composable
private fun MiniPlayerSeekbarTrackCanvas(
    safeDuration: Int,
    primaryColor: Color,
    trackColor: Color,
    isScrubbingMiniState: androidx.compose.runtime.State<Boolean>,
    scrubPositionState: androidx.compose.runtime.FloatState,
    postSeekHoldMiniState: androidx.compose.runtime.State<Float?>,
    smoothPosState: androidx.compose.runtime.FloatState
) {
    val seekbarThicknessFractionState = animateFloatAsState(
        targetValue = if (isScrubbingMiniState.value) 1f else 0.5f,
        animationSpec = MotionSpec.SpringSmooth,
        label = "mini_seekbar_thickness"
    )
    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .height(5.dp)
            .drawWithCache {
                val safeDurFloat = safeDuration.coerceAtLeast(1).toFloat()
                val invDur = 1f / safeDurFloat
                val trackBgColor = trackColor.copy(alpha = 0.55f)
                onDrawBehind {
                    if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
                    val thicknessFrac = seekbarThicknessFractionState.value.takeIf { it.isFinite() } ?: 0.5f
                    val barHeight = (size.height * thicknessFrac).coerceIn(minOf(2f, size.height), size.height)
                    val barTopY = size.height - barHeight
                    val corner = androidx.compose.ui.geometry.CornerRadius(barHeight * 0.5f, barHeight * 0.5f)
                    val barTopLeft = androidx.compose.ui.geometry.Offset(0f, barTopY)
                    drawRoundRect(
                        color = trackBgColor,
                        topLeft = barTopLeft,
                        size = androidx.compose.ui.geometry.Size(size.width, barHeight),
                        cornerRadius = corner
                    )
                    val raw = smoothPosState.floatValue
                    val safeCur = if (raw.isFinite() && raw >= 0f) raw else 0f
                    val hold = postSeekHoldMiniState.value
                    val effectivePosSec = when {
                        isScrubbingMiniState.value -> scrubPositionState.floatValue
                        hold != null -> hold
                        else -> safeCur
                    }
                    val progressFraction = (effectivePosSec * invDur).coerceIn(0f, 1f)
                    if (progressFraction > 0f) {
                        drawRoundRect(
                            color = primaryColor,
                            topLeft = barTopLeft,
                            size = androidx.compose.ui.geometry.Size(size.width * progressFraction, barHeight),
                            cornerRadius = corner
                        )
                        if (isScrubbingMiniState.value) {
                            val dotRadius = barHeight * 0.95f
                            val dotX = (size.width * progressFraction)
                                .coerceIn(dotRadius, (size.width - dotRadius).coerceAtLeast(dotRadius))
                            drawCircle(
                                color = Color.White,
                                radius = dotRadius,
                                center = androidx.compose.ui.geometry.Offset(dotX, barTopY + barHeight * 0.5f)
                            )
                        }
                    }
                }
            }
    )
}

/**
 * Single-line text that slides smoothly when it overflows: brief pause,
 * constant-speed linear travel (45dp/s), seamless wrap (second copy lands
 * exactly where the first started), pause, repeat. Offset is read in the
 * draw phase only — scrolling costs zero recomposition. Static ellipsis
 * when the text fits or reduced motion is on.
 */
@Composable
private fun MarqueeText(
    text: String,
    style: TextStyle,
    reducedMotion: Boolean,
    active: Boolean = true,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fullWidthPx = remember(text, style, textMeasurer) {
        textMeasurer.measure(
            text = text,
            style = style,
            maxLines = 1,
            constraints = Constraints(maxWidth = Int.MAX_VALUE)
        ).size.width
    }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val containerWidthPx = with(density) { maxWidth.toPx() }
        val overflows = !reducedMotion && active && fullWidthPx > containerWidthPx && containerWidthPx > 0f
        if (!overflows) {
            Text(
                text = text,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            val offsetAnim = remember(text) { Animatable(0f) }
            val gapPx = with(density) { 48.dp.toPx() }
            val velocityPxPerSec = with(density) { 45.dp.toPx() }
            LaunchedEffect(text, fullWidthPx) {
                val travelPx = fullWidthPx + gapPx
                val durationMs = (travelPx / velocityPxPerSec * 1000f)
                    .toInt().coerceAtLeast(600)
                // Mornye OverflowMarquee: reveal overflow for two cycles while
                // playing, then rest (avoids endless repaint under glass).
                repeat(2) {
                    kotlinx.coroutines.delay(1200L)
                    offsetAnim.snapTo(0f)
                    offsetAnim.animateTo(
                        targetValue = travelPx,
                        animationSpec = tween(durationMillis = durationMs, easing = LinearEasing)
                    )
                    kotlinx.coroutines.delay(2000L)
                }
                offsetAnim.snapTo(0f)
            }
            Box(modifier = Modifier.clip(androidx.compose.ui.graphics.RectangleShape)) {
                Row(
                    modifier = Modifier.graphicsLayer {
                        translationX = -offsetAnim.value
                    }
                ) {
                    Text(text = text, style = style, maxLines = 1, softWrap = false)
                    Spacer(modifier = Modifier.width(48.dp))
                    Text(
                        text = text,
                        style = style,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.clearAndSetSemantics { }
                    )
                }
            }
        }
    }
}
