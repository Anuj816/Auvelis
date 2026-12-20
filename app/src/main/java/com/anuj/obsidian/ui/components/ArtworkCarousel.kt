package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import androidx.compose.animation.ExperimentalSharedTransitionApi
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.SharedArtworkCacheRegistry
import com.anuj.obsidian.ui.animation.inlineQueueFadeScale
import com.anuj.obsidian.ui.animation.inlineQueueSharedArt
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.nonArtContentTransition
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.animation.sharedAlbumArt
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

private val PeekArtShape = ObsidianShapes.Dp20
private val CenterArtShape = ObsidianShapes.Dp26
private val NextPillShape = CircleShape
private val NextPillThumbShape = CircleShape
private val PagerArtShape = ObsidianShapes.Dp22
private val FeedbackPillShape = ObsidianShapes.Dp24
private val Black72 = Color.Black.copy(alpha = 0.72f)
private val Black35 = Color.Black.copy(alpha = 0.35f)
private val White94 = Color.White.copy(alpha = 0.94f)

private enum class ArtworkTapFeedbackKind {
    REWIND_10,
    FORWARD_10,
    FAVORITE_ON,
    FAVORITE_OFF
}

@Composable
fun ArtworkCarousel(
    currentTrack: DownloadedTrack?,
    previousTrack: DownloadedTrack?,
    nextTrack: DownloadedTrack?,
    onPlayNext: () -> Unit,
    onPlayPrevious: (Boolean) -> Unit,
    onOpenQueue: () -> Unit = {},
    onOpenTagInspector: (DownloadedTrack) -> Unit = {},
    onToggleFavorite: (DownloadedTrack) -> Unit = {},
    onQuickSeekDelta: ((Float) -> Unit)? = null,
    isFavorite: Boolean = false,
    appColors: AppThemePalette = ObsidianTheme.colors,
    isPlaying: Boolean = false,
    dynamicPrimaryColor: Color = appColors.primary,
    loadingType: PlaybackLoadingType = PlaybackLoadingType.NONE,
    showUpNextPill: Boolean = true,
    showSidePeeks: Boolean = true,
    isVisible: Boolean = true,
    modifier: Modifier = Modifier
) {
    val track = currentTrack ?: return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val dragOffsetAnim = remember { Animatable(0f) }
    var dragSettleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val dragOffsetPx = remember { mutableFloatStateOf(0f) }
    val lastSkipDirection = remember { mutableIntStateOf(0) } // -1 = next (enter from right), +1 = prev (enter from left)
    // Single unified arrival driver (1f -> 0f) drives both horizontal glide and subtle scale in one Animatable
    // instead of running two concurrent spring coroutines on every track skip.
    val arrivalProgressAnim = remember { Animatable(0f) }
    val arrivalDirState = remember { mutableIntStateOf(0) }
    val perfBudget = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
    val allowRgb565 = perfBudget.allowRgb565
    val isReducedMotion = isObsidianReducedMotion()

    // Re-evaluate playback window artwork availability if background preloader resolves previously missing art
    val playbackArtRevision by ArtworkAvailabilityCache.playbackArtworkRevision.collectAsStateWithLifecycle()

    // Unified directional arrival glide when track changes (single GPU transform, never competes with dragSettleJob)
    LaunchedEffect(track.id, isReducedMotion, isVisible) {
        dragSettleJob?.cancel()
        dragSettleJob = null
        val dir = lastSkipDirection.intValue
        lastSkipDirection.intValue = 0
        val residualDrag = dragOffsetPx.floatValue
        if (residualDrag != 0f && !isReducedMotion && isVisible) {
            // Keep the gesture continuous across the track swap: the new artwork settles
            // from where the finger left the card instead of snapping to center first.
            dragSettleJob = scope.launch {
                dragOffsetAnim.snapTo(residualDrag)
                dragOffsetAnim.animateTo(
                    targetValue = 0f,
                    animationSpec = ObsidianMotion.CarouselSnapSpring
                ) {
                    dragOffsetPx.floatValue = value
                }
            }
            arrivalDirState.intValue = 0
            if (arrivalProgressAnim.value != 0f) arrivalProgressAnim.snapTo(0f)
        } else if (dir != 0 && !isReducedMotion && isVisible) {
            // Button-driven skip has no gesture residue; keep the short directional arrival glide.
            arrivalDirState.intValue = if (dir < 0) 1 else -1
            arrivalProgressAnim.snapTo(1f)
            arrivalProgressAnim.animateTo(
                targetValue = 0f,
                animationSpec = ObsidianMotion.CarouselSnapSpring
            )
            arrivalDirState.intValue = 0
        } else {
            if (residualDrag != 0f) {
                dragOffsetPx.floatValue = 0f
                dragOffsetAnim.snapTo(0f)
            }
            arrivalDirState.intValue = 0
            if (arrivalProgressAnim.value != 0f) arrivalProgressAnim.snapTo(0f)
        }
    }

    // Double-tap feedback state (-10s left / Favorite center / +10s right)
    var feedbackKind by remember(track.id) { mutableStateOf<ArtworkTapFeedbackKind?>(null) }
    var feedbackGen by remember(track.id) { mutableIntStateOf(0) }
    val latestIsFavorite by rememberUpdatedState(isFavorite)
    val latestTrack by rememberUpdatedState(track)
    val latestOnToggleFavorite by rememberUpdatedState(onToggleFavorite)
    val latestOnQuickSeekDelta by rememberUpdatedState(onQuickSeekDelta)
    val latestOnOpenTagInspector by rememberUpdatedState(onOpenTagInspector)
    val latestOnPlayNext by rememberUpdatedState(onPlayNext)
    val latestOnPlayPrevious by rememberUpdatedState(onPlayPrevious)

    LaunchedEffect(track.id, feedbackGen) {
        if (feedbackKind != null) {
            delay(760L)
            feedbackKind = null
        }
    }

    // Obsidian signature playing/paused artwork breathing scale (GPU graphicsLayer only; pauses when offscreen/reduced-motion)
    val playBreathScale = animateFloatAsState(
        targetValue = if (isPlaying || isReducedMotion || !isVisible) 1.0f else 0.85f,
        animationSpec = if (isReducedMotion || !isVisible) {
            androidx.compose.animation.core.snap()
        } else {
            ObsidianMotion.ArtworkPlayScaleSpring
        },
        label = "artwork_play_breath_scale"
    )

    val prevBorderColor = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.6f) }
    val nextBorderColor = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.35f) }
    val prevPlaceholderTint = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.6f) }
    val nextPlaceholderTint = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.7f) }
    val upNextLabelColor = remember { Color.White.copy(alpha = 0.64f) }
    val upNextBorder = remember { BorderStroke(0.75.dp, Color.White.copy(alpha = 0.18f)) }
    val feedbackBorder = remember(dynamicPrimaryColor) { BorderStroke(1.dp, dynamicPrimaryColor.copy(alpha = 0.65f)) }
    val imageLoader = remember(context) { coil.Coil.imageLoader(context) }
    val handlePrevPeekClick = remember(view) {
        {
            ObsidianHapticService.onTrackTransition(isManual = true, view = view)
            lastSkipDirection.intValue = 1
            latestOnPlayPrevious(true)
        }
    }
    val handleNextSkipClick = remember(view) {
        {
            ObsidianHapticService.onTrackTransition(isManual = true, view = view)
            lastSkipDirection.intValue = -1
            latestOnPlayNext()
        }
    }

    fun settleDragFromGesture() {
        dragSettleJob?.cancel()
        dragSettleJob = scope.launch {
            dragOffsetAnim.snapTo(dragOffsetPx.floatValue)
            dragOffsetAnim.animateTo(
                targetValue = 0f,
                animationSpec = ObsidianMotion.CarouselSnapSpring
            ) {
                dragOffsetPx.floatValue = value
            }
        }
    }

    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                val velocityTracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        velocityTracker.resetTracking()
                        dragSettleJob?.cancel()
                        dragSettleJob = null
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        dragOffsetPx.floatValue = (dragOffsetPx.floatValue + dragAmount).coerceIn(-420f, 420f)
                    },
                    onDragEnd = {
                        val delta = dragOffsetPx.floatValue
                        val velX = velocityTracker.calculateVelocity().x.coerceIn(-3600f, 3600f)
                        dragSettleJob?.cancel()
                        when {
                            (delta < -82f || (velX < -640f && delta < -24f)) -> {
                                ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                                lastSkipDirection.intValue = -1
                                // Keep the offset through the swap so the incoming artwork
                                // continues the gesture instead of snapping back first.
                                latestOnPlayNext()
                                settleDragFromGesture()
                            }
                            (delta > 82f || (velX > 640f && delta > 24f)) -> {
                                ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                                lastSkipDirection.intValue = 1
                                latestOnPlayPrevious(true)
                                settleDragFromGesture()
                            }
                            else -> {
                                dragSettleJob = scope.launch {
                                    dragOffsetAnim.snapTo(delta)
                                    dragOffsetAnim.animateTo(
                                        targetValue = 0f,
                                        initialVelocity = (velX * 0.35f).coerceIn(-1400f, 1400f),
                                        animationSpec = ObsidianMotion.CarouselBounceSpring
                                    ) {
                                        dragOffsetPx.floatValue = value
                                    }
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        val delta = dragOffsetPx.floatValue
                        dragSettleJob?.cancel()
                        dragSettleJob = scope.launch {
                            dragOffsetAnim.snapTo(delta)
                            dragOffsetAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = ObsidianMotion.CarouselSnapSpring
                            ) {
                                dragOffsetPx.floatValue = value
                            }
                        }
                    }
                )
            }
    ) {
        // Compute deterministic responsive square size from available container bounds so artwork
        // never clips, never stretches awkwardly on tablets, and never shifts during image loads.
        val isCompactStage = maxHeight < 220.dp || maxWidth < 330.dp
        val isWideStage = maxWidth >= 500.dp
        val widthRatio = when {
            isWideStage -> 0.78f
            maxWidth < 360.dp -> 0.86f
            else -> 0.88f
        }
        val heightRatio = if (isCompactStage) 0.94f else 0.90f
        val centerArtSize = minOf(maxWidth * widthRatio, maxHeight * heightRatio)
            .coerceIn(112.dp, 420.dp)
        val peekArtSize = (centerArtSize * 0.76f).coerceIn(84.dp, 300.dp)
        val heroDecodeSizePx = if (isWideStage) 640 else 512
        val peekDecodeSizePx = if (isWideStage) 224 else 192
        val canShowPeeks = showSidePeeks && maxWidth >= 280.dp && maxHeight >= 150.dp
        val canShowUpNext = showUpNextPill && nextTrack != null && centerArtSize >= 170.dp

        // Ensure current, previous, and next artwork preload only when carousel is visible
        LaunchedEffect(isVisible, track.id, previousTrack?.id, nextTrack?.id, heroDecodeSizePx, peekDecodeSizePx, allowRgb565) {
            if (!isVisible) return@LaunchedEffect
            com.anuj.obsidian.data.local.FastAlbumArtHelper.preloadPlaybackWindowArtwork(
                context = context,
                currentTrack = track,
                previousTrack = previousTrack,
                nextTrack = nextTrack,
                heroDecodeSizePx = heroDecodeSizePx,
                peekDecodeSizePx = peekDecodeSizePx,
                allowRgb565 = allowRgb565
            )
        }

        // Left Edge Peeking Previous Track Card (drag state read strictly inside graphicsLayer)
        if (canShowPeeks && previousTrack != null) {
            val prevPeekKey = remember(previousTrack.id, previousTrack.albumArtUrl, peekDecodeSizePx) {
                "peek_art_${previousTrack.id}_${previousTrack.albumArtUrl.hashCode()}_$peekDecodeSizePx"
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = (-24).dp)
                    .nonArtContentTransition()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        val d = dragOffsetPx.floatValue
                        val dragFrac = (d / 300f).coerceIn(-1f, 1f)
                        val prevProgress = dragFrac.coerceIn(0f, 1f)
                        val prevScale = lerp(0.76f, 0.93f, prevProgress)
                        translationX = d * 0.56f
                        scaleX = prevScale
                        scaleY = prevScale
                        alpha = lerp(0.42f, 0.96f, prevProgress)
                        shape = PeekArtShape
                        clip = true
                    }
                    .size(peekArtSize)
                    .background(appColors.surfaceCard)
                    .border(1.dp, prevBorderColor, PeekArtShape)
                    .clickable(onClickLabel = "Play previous track", onClick = handlePrevPeekClick),
                contentAlignment = Alignment.Center
            ) {
                CarouselPeekArtworkLeaf(
                    track = previousTrack,
                    cacheKey = prevPeekKey,
                    decodeSizePx = peekDecodeSizePx,
                    allowRgb565 = allowRgb565,
                    playbackArtRevision = playbackArtRevision,
                    contentDescription = "Previous track: ${previousTrack.title}",
                    placeholderTint = prevPlaceholderTint
                )
            }
        }

        // Right Edge Peeking Next Track Card ("Next Song Edge Preview")
        val nextPeekKey = remember(nextTrack?.id, nextTrack?.albumArtUrl, peekDecodeSizePx) {
            nextTrack?.let { "peek_art_${it.id}_${it.albumArtUrl.hashCode()}_$peekDecodeSizePx" }
        }
        if (canShowPeeks && nextTrack != null && nextPeekKey != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = 24.dp)
                    .nonArtContentTransition()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        val d = dragOffsetPx.floatValue
                        val dragFrac = (d / 300f).coerceIn(-1f, 1f)
                        val nextProgress = (-dragFrac).coerceIn(0f, 1f)
                        val nextScale = lerp(0.78f, 0.95f, nextProgress)
                        translationX = d * 0.56f
                        scaleX = nextScale
                        scaleY = nextScale
                        alpha = lerp(0.52f, 0.98f, nextProgress)
                        shape = PeekArtShape
                        clip = true
                    }
                    .size(peekArtSize)
                    .background(appColors.surfaceCard)
                    .border(1.dp, nextBorderColor, PeekArtShape)
                    .clickable(onClickLabel = "Play next track", onClick = handleNextSkipClick),
                contentAlignment = Alignment.Center
            ) {
                CarouselPeekArtworkLeaf(
                    track = nextTrack,
                    cacheKey = nextPeekKey,
                    decodeSizePx = peekDecodeSizePx,
                    allowRgb565 = allowRgb565,
                    playbackArtRevision = playbackArtRevision,
                    contentDescription = "Next track: ${nextTrack.title}",
                    placeholderTint = nextPlaceholderTint
                )
            }
        }

        val colorScheme = androidx.compose.material3.MaterialTheme.colorScheme
        var is3dParallaxZoomed by remember(track.id) { mutableStateOf(false) }
        val parallaxZoomScaleState = animateFloatAsState(
            targetValue = if (is3dParallaxZoomed && !isReducedMotion && isVisible) 1.03f else 1.0f,
            animationSpec = if (isReducedMotion || !isVisible) androidx.compose.animation.core.snap() else ObsidianMotion.PlayerScaleSpring,
            label = "artwork_zoom_scale"
        )

        val centerBorderColor = remember(colorScheme.outlineVariant, dynamicPrimaryColor, is3dParallaxZoomed) {
            if (is3dParallaxZoomed) {
                dynamicPrimaryColor.copy(alpha = 0.50f)
            } else {
                colorScheme.outlineVariant.copy(alpha = 0.55f)
            }
        }

        @OptIn(ExperimentalSharedTransitionApi::class)
        val sharedTransitionScope = LocalSharedTransitionScope.current

        // Center Active Track Artwork Card (clean Material 3 card with single-layer GPU swipe)
        @OptIn(ExperimentalSharedTransitionApi::class)
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val isHeroTransitioning = sharedTransitionScope?.isTransitionActive == true
                    val d = dragOffsetPx.floatValue
                    val arrivalProg = arrivalProgressAnim.value
                    val arrivalShift = arrivalDirState.intValue * 64f * arrivalProg
                    val arrivalScale = lerp(1f, 0.95f, arrivalProg)
                    val dragFrac = (d / 300f).coerceIn(-1f, 1f)
                    val dragAbs = dragFrac.absoluteValue
                    val dragScale = lerp(1f, 0.93f, dragAbs)
                    val breathScale = if (isHeroTransitioning) 1f else playBreathScale.value
                    val combinedScale = dragScale * breathScale * arrivalScale * parallaxZoomScaleState.value
                    translationX = d + arrivalShift
                    scaleX = combinedScale
                    scaleY = combinedScale
                    alpha = lerp(1f, 0.92f, dragAbs)
                }
                .size(centerArtSize)
                .sharedAlbumArt(track.id, CenterArtShape)
                .shadow(elevation = 18.dp, shape = CenterArtShape)
                .background(colorScheme.surfaceContainerHigh)
                .border(
                    width = 1.dp,
                    color = centerBorderColor,
                    shape = CenterArtShape
                )
                .semantics {
                    contentDescription = "Album artwork for ${track.title} by ${track.artist}"
                }
                .testTag("artwork_carousel_center")
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            is3dParallaxZoomed = !is3dParallaxZoomed
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        },
                        onLongPress = {
                            haptic.safePerform(HapticFeedbackType.LongPress)
                            latestOnOpenTagInspector(latestTrack)
                        },
                        onDoubleTap = { offset ->
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val relX = offset.x / w
                            val seekHandler = latestOnQuickSeekDelta
                            when {
                                relX < 0.32f && seekHandler != null -> {
                                    ObsidianHapticService.onSeekCommit(view = view)
                                    seekHandler(-10f)
                                    feedbackKind = ArtworkTapFeedbackKind.REWIND_10
                                    feedbackGen++
                                }
                                relX > 0.68f && seekHandler != null -> {
                                    ObsidianHapticService.onSeekCommit(view = view)
                                    seekHandler(10f)
                                    feedbackKind = ArtworkTapFeedbackKind.FORWARD_10
                                    feedbackGen++
                                }
                                else -> {
                                    haptic.safePerform(HapticFeedbackType.LongPress)
                                    val willBeFavorite = !latestIsFavorite
                                    latestOnToggleFavorite(latestTrack)
                                    feedbackKind = if (willBeFavorite) {
                                        ArtworkTapFeedbackKind.FAVORITE_ON
                                    } else {
                                        ArtworkTapFeedbackKind.FAVORITE_OFF
                                    }
                                    feedbackGen++
                                }
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = track,
                contentKey = { it.id },
                transitionSpec = {
                    if (isReducedMotion) {
                        fadeIn(androidx.compose.animation.core.snap()) togetherWith
                            fadeOut(androidx.compose.animation.core.snap())
                    } else {
                        (fadeIn(MotionSpec.TweenTrackCrossfade) +
                            scaleIn(initialScale = 0.94f, animationSpec = MotionSpec.SpringSmooth)) togetherWith
                            (fadeOut(MotionSpec.tweenQuick(durationMillis = 140, easing = MotionSpec.EasingEmphasizedAccelerate)) +
                                scaleOut(
                                    targetScale = 1.03f,
                                    animationSpec = MotionSpec.tweenQuick(
                                        durationMillis = 140,
                                        easing = MotionSpec.EasingEmphasizedAccelerate
                                    )
                                ))
                    }
                },
                label = "carousel_center_art_swap",
                modifier = Modifier.fillMaxSize()
            ) { shownTrack ->
                CarouselCenterArtworkLeaf(
                    track = shownTrack,
                    latestTrackProvider = { latestTrack },
                    centerArtSize = centerArtSize,
                    heroDecodeSizePx = heroDecodeSizePx,
                    peekDecodeSizePx = peekDecodeSizePx,
                    allowRgb565 = allowRgb565,
                    isReducedMotion = isReducedMotion,
                    playbackArtRevision = playbackArtRevision,
                    dynamicPrimaryColor = dynamicPrimaryColor,
                    imageLoader = imageLoader
                )
            }

            // Double-Tap Overlay Pulse Feedback (-10s | Favorite | +10s)
            val activeFeedback = feedbackKind
            AnimatedVisibility(
                visible = activeFeedback != null,
                enter = if (isReducedMotion) {
                    ObsidianMotion.Sheets.ReducedFadeIn
                } else {
                    fadeIn(ObsidianMotion.Micro.QuickFadeTween) + scaleIn(MotionSpec.SpringPop, initialScale = 0.72f)
                },
                exit = if (isReducedMotion) {
                    ObsidianMotion.Sheets.ReducedFadeOut
                } else {
                    fadeOut(ObsidianMotion.Player.AmbientBackdropTween) +
                        scaleOut(ObsidianMotion.Player.AmbientBackdropTween, targetScale = 0.88f)
                },
                modifier = Modifier
                    .align(
                        when (activeFeedback) {
                            ArtworkTapFeedbackKind.REWIND_10 -> Alignment.CenterStart
                            ArtworkTapFeedbackKind.FORWARD_10 -> Alignment.CenterEnd
                            else -> Alignment.Center
                        }
                    )
                    .padding(horizontal = 20.dp)
            ) {
                Surface(
                    shape = FeedbackPillShape,
                    color = Black72,
                    border = feedbackBorder
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val icon = when (activeFeedback) {
                            ArtworkTapFeedbackKind.REWIND_10 -> Icons.Default.Replay10
                            ArtworkTapFeedbackKind.FORWARD_10 -> Icons.Default.Forward10
                            ArtworkTapFeedbackKind.FAVORITE_ON -> Icons.Default.Favorite
                            else -> Icons.Default.FavoriteBorder
                        }
                        val label = when (activeFeedback) {
                            ArtworkTapFeedbackKind.REWIND_10 -> "-10s"
                            ArtworkTapFeedbackKind.FORWARD_10 -> "+10s"
                            ArtworkTapFeedbackKind.FAVORITE_ON -> "Liked"
                            else -> "Unliked"
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = dynamicPrimaryColor,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = label,
                            color = Color.White,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (loadingType != PlaybackLoadingType.NONE) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Black35),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = dynamicPrimaryColor,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }
        }

        // Next Song Capsule Pill tucked cleanly at Bottom-Right
        if (canShowUpNext) {
            val upNextDecodePx = if (canShowPeeks) peekDecodeSizePx else 96
            val upNextCacheKey = remember(canShowPeeks, nextPeekKey, nextTrack.id, nextTrack.albumArtUrl, upNextDecodePx) {
                if (canShowPeeks && nextPeekKey != null) {
                    nextPeekKey
                } else {
                    "upnext_thumb_${nextTrack.id}_${nextTrack.albumArtUrl.hashCode()}_$upNextDecodePx"
                }
            }
            Surface(
                onClick = handleNextSkipClick,
                shape = NextPillShape,
                color = Black72,
                border = upNextBorder,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 10.dp, end = 12.dp)
                    .nonArtContentTransition()
                    .defaultMinSize(minHeight = 40.dp)
                    .widthIn(max = 192.dp)
                    .graphicsLayer {
                        val dragFrac = (dragOffsetPx.floatValue / 300f).coerceIn(-1f, 1f).absoluteValue
                        alpha = (1f - dragFrac * 2.4f).coerceIn(0f, 1f)
                        translationX = dragFrac * 24f
                    }
                    .pressSpring(scaleDown = 0.94f, shape = NextPillShape)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Up next: ${nextTrack.title}. Double tap to skip."
                    }
                    .testTag("artwork_carousel_up_next_pill")
            ) {
                Row(
                    modifier = Modifier.padding(start = 5.dp, end = 11.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .graphicsLayer {
                                shape = NextPillThumbShape
                                clip = true
                            }
                            .background(appColors.surfaceCard)
                    ) {
                        CarouselUpNextThumbLeaf(
                            track = nextTrack,
                            cacheKey = upNextCacheKey,
                            decodeSizePx = upNextDecodePx,
                            allowRgb565 = allowRgb565,
                            playbackArtRevision = playbackArtRevision,
                            dynamicPrimaryColor = dynamicPrimaryColor
                        )
                    }
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = "UP NEXT",
                            color = upNextLabelColor,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 7.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp,
                            maxLines = 1
                        )
                        Text(
                            text = nextTrack.title,
                            color = White94,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.15).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArtworkCarousel(
    tracks: List<DownloadedTrack>,
    currentTrack: DownloadedTrack?,
    onTrackSelected: (DownloadedTrack) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tracks.isEmpty()) return

    val initialIndex = (tracks.indexOfFirst { it.id == currentTrack?.id }).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialIndex) { tracks.size }
    val colors = ObsidianTheme.colors
    val context = LocalContext.current

    LaunchedEffect(currentTrack?.id) {
        val targetIdx = tracks.indexOfFirst { it.id == currentTrack?.id }
        if (targetIdx >= 0 && targetIdx != pagerState.currentPage) {
            pagerState.animateScrollToPage(targetIdx, animationSpec = MotionSpec.TabTransitionSpec)
        }
    }

    val latestTracks by rememberUpdatedState(tracks)
    val latestCurrentTrackId by rememberUpdatedState(currentTrack?.id)
    val latestOnTrackSelected by rememberUpdatedState(onTrackSelected)
    LaunchedEffect(pagerState) {
        androidx.compose.runtime.snapshotFlow { pagerState.settledPage }
            .collect { settledPage ->
                val selected = latestTracks.getOrNull(settledPage)
                if (selected != null && selected.id != latestCurrentTrackId) {
                    latestOnTrackSelected(selected)
                }
            }
    }

    val pagerBorderColor = remember(colors.primary) { colors.primary.copy(alpha = 0.3f) }
    val mutedDotColor = remember(colors.textMuted) { colors.textMuted.copy(alpha = 0.4f) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxWidth()
    ) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            contentPadding = PaddingValues(horizontal = 56.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
        ) { page ->
            val track = tracks.getOrNull(page) ?: return@HorizontalPager

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .graphicsLayer {
                            shape = PagerArtShape
                            clip = true
                        }
                        .background(colors.surfaceCard)
                        .border(1.5.dp, pagerBorderColor, PagerArtShape)
                ) {
                    AsyncImage(
                        model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                            ImageRequest.Builder(context)
                                .data(track)
                                .memoryCacheKey("hero_art_pager_${track.id}_${track.albumArtUrl.hashCode()}")
                                .size(512)
                                .allowRgb565(true)
                                .precision(coil.size.Precision.INEXACT)
                                .crossfade(false)
                                .build()
                        },
                        contentDescription = track.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        ArtworkPagerDotIndicatorsLeaf(
            totalCount = tracks.size,
            currentPageProvider = { pagerState.currentPage },
            activeColor = colors.primary,
            inactiveColor = mutedDotColor
        )
    }
}

@Composable
private fun CarouselPeekArtworkLeaf(
    track: DownloadedTrack,
    cacheKey: String,
    decodeSizePx: Int,
    allowRgb565: Boolean,
    playbackArtRevision: Int,
    contentDescription: String,
    placeholderTint: Color
) {
    val context = LocalContext.current
    val hasArt = remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        hasRealArtwork(track)
    }
    var artFailed by remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        mutableStateOf(false)
    }
    if (hasArt && !artFailed) {
        AsyncImage(
            model = remember(track.id, track.albumArtUrl, track.localFilePath, allowRgb565, cacheKey, decodeSizePx, playbackArtRevision) {
                ImageRequest.Builder(context)
                    .data(track)
                    .memoryCacheKey(cacheKey)
                    .size(decodeSizePx)
                    .allowRgb565(allowRgb565)
                    .precision(coil.size.Precision.INEXACT)
                    .crossfade(false)
                    .build()
            },
            onSuccess = { artFailed = false },
            onError = { artFailed = true },
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        TrackArtworkPlaceholder(
            modifier = Modifier.fillMaxSize(),
            cornerRadius = 18.dp,
            iconSize = 40.dp,
            tint = placeholderTint
        )
    }
}

@Composable
private fun CarouselCenterArtworkLeaf(
    track: DownloadedTrack,
    latestTrackProvider: () -> DownloadedTrack,
    centerArtSize: androidx.compose.ui.unit.Dp,
    heroDecodeSizePx: Int,
    peekDecodeSizePx: Int,
    allowRgb565: Boolean,
    isReducedMotion: Boolean,
    playbackArtRevision: Int,
    dynamicPrimaryColor: Color,
    imageLoader: coil.ImageLoader
) {
    val context = LocalContext.current
    val prevHeroArtKeyHolder = remember { arrayOfNulls<coil.memory.MemoryCache.Key>(1) }
    val prevHeroArtSourceHolder = remember { arrayOfNulls<String>(1) }
    val currentArtSourceIdentity = remember(track.id, track.albumArtUrl, track.localFilePath) {
        "${track.id}|${track.localFilePath.trim()}|${track.albumArtUrl.trim()}"
    }
    val currentHeroArtKey = remember(track.id, currentArtSourceIdentity, heroDecodeSizePx) {
        coil.memory.MemoryCache.Key(
            "hero_art_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}_$heroDecodeSizePx"
        )
    }
    val isSameDisplayedArt = remember(track.id, currentArtSourceIdentity) {
        currentArtSourceIdentity.isNotBlank() && prevHeroArtSourceHolder[0] == currentArtSourceIdentity
    }
    val previousHeroKey = remember(track.id) { prevHeroArtKeyHolder[0] }
    val warmSharedPlaceholder = remember(track.id, currentHeroArtKey, peekDecodeSizePx, playbackArtRevision, imageLoader) {
        val memCache = imageLoader.memoryCache
        SharedArtworkCacheRegistry.getWarmPlaceholder(track.id)?.takeIf { key ->
            memCache?.get(key) != null
        }
            ?: coil.memory.MemoryCache.Key("peek_art_${track.id}_${track.albumArtUrl.hashCode()}_$peekDecodeSizePx").takeIf { key ->
                memCache?.get(key) != null
            }
            ?: coil.memory.MemoryCache.Key("mini_art_${track.id}_${track.albumArtUrl.hashCode()}").takeIf { key ->
                memCache?.get(key) != null
            }
            ?: coil.memory.MemoryCache.Key("notif_art_${track.id}_${track.albumArtUrl.hashCode()}").takeIf { key ->
                memCache?.get(key) != null
            }
    }
    val resolvedPlaceholderKey = if (isSameDisplayedArt) {
        previousHeroKey ?: currentHeroArtKey
    } else {
        warmSharedPlaceholder ?: previousHeroKey
    }
    val skipCrossfade = isReducedMotion || isSameDisplayedArt || warmSharedPlaceholder != null
    val hasCenterArt = remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        hasRealArtwork(track)
    }
    var centerArtLoaded by remember(track.id, currentArtSourceIdentity, playbackArtRevision) {
        mutableStateOf(warmSharedPlaceholder != null)
    }
    var centerArtFailed by remember(track.id, currentArtSourceIdentity, playbackArtRevision) {
        mutableStateOf(false)
    }
    if (!hasCenterArt || centerArtFailed || (!centerArtLoaded && warmSharedPlaceholder == null)) {
        TrackArtworkPlaceholder(
            modifier = Modifier.fillMaxSize(),
            cornerRadius = 22.dp,
            iconSize = (centerArtSize * 0.24f).coerceIn(36.dp, 68.dp),
            tint = dynamicPrimaryColor
        )
    }
    if (hasCenterArt && !centerArtFailed) {
        val expectedTrackId = track.id
        AsyncImage(
            model = remember(
                track.id,
                currentArtSourceIdentity,
                allowRgb565,
                skipCrossfade,
                heroDecodeSizePx,
                resolvedPlaceholderKey,
                playbackArtRevision
            ) {
                ImageRequest.Builder(context)
                    .data(track)
                    .size(heroDecodeSizePx)
                    .allowRgb565(allowRgb565)
                    .precision(coil.size.Precision.INEXACT)
                    .memoryCacheKey(currentHeroArtKey)
                    .placeholderMemoryCacheKey(resolvedPlaceholderKey)
                    .apply {
                        if (skipCrossfade) {
                            crossfade(false)
                        } else {
                            crossfade(MotionSpec.TrackCrossfadeDurationMs)
                        }
                    }
                    .build()
            },
            onSuccess = {
                centerArtLoaded = true
                centerArtFailed = false
                SharedArtworkCacheRegistry.recordHero(expectedTrackId, currentHeroArtKey)
                if (latestTrackProvider().id == expectedTrackId) {
                    prevHeroArtKeyHolder[0] = currentHeroArtKey
                    prevHeroArtSourceHolder[0] = currentArtSourceIdentity
                }
            },
            onError = {
                val hasCachedWarmFallback = warmSharedPlaceholder != null &&
                    imageLoader.memoryCache?.get(warmSharedPlaceholder) != null
                if (hasCachedWarmFallback) {
                    centerArtLoaded = true
                    centerArtFailed = false
                } else {
                    centerArtFailed = true
                    centerArtLoaded = false
                }
            },
            contentDescription = track.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun CarouselUpNextThumbLeaf(
    track: DownloadedTrack,
    cacheKey: String,
    decodeSizePx: Int,
    allowRgb565: Boolean,
    playbackArtRevision: Int,
    dynamicPrimaryColor: Color
) {
    val context = LocalContext.current
    val hasUpNextArt = remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        hasRealArtwork(track)
    }
    var upNextFailed by remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        mutableStateOf(false)
    }
    if (hasUpNextArt && !upNextFailed) {
        AsyncImage(
            model = remember(track.id, track.albumArtUrl, track.localFilePath, allowRgb565, cacheKey, decodeSizePx, playbackArtRevision) {
                ImageRequest.Builder(context)
                    .data(track)
                    .memoryCacheKey(cacheKey)
                    .size(decodeSizePx)
                    .allowRgb565(allowRgb565)
                    .precision(coil.size.Precision.INEXACT)
                    .crossfade(false)
                    .build()
            },
            onSuccess = { upNextFailed = false },
            onError = { upNextFailed = true },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        TrackArtworkPlaceholder(
            modifier = Modifier.fillMaxSize(),
            cornerRadius = 11.dp,
            iconSize = 12.dp,
            tint = dynamicPrimaryColor
        )
    }
}

@Composable
private fun ArtworkPagerDotIndicatorsLeaf(
    totalCount: Int,
    currentPageProvider: () -> Int,
    activeColor: Color,
    inactiveColor: Color
) {
    if (totalCount <= 1) return
    val currentPage = currentPageProvider().coerceIn(0, totalCount - 1)
    val maxDots = 9
    val startIdx = if (totalCount <= maxDots) {
        0
    } else {
        (currentPage - maxDots / 2).coerceIn(0, totalCount - maxDots)
    }
    val visibleCount = minOf(totalCount, maxDots)

    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(visibleCount) { offset ->
            val iteration = startIdx + offset
            val isSelected = currentPage == iteration
            Box(
                modifier = Modifier
                    .padding(3.dp)
                    .size(if (isSelected) 8.dp else 5.dp)
                    .background(
                        color = if (isSelected) activeColor else inactiveColor,
                        shape = CircleShape
                    )
            )
        }
    }
}
