package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.SharedArtworkCacheRegistry
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.animation.sharedAlbumArt
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

private val CenterArtShape = ObsidianShapes.Dp18
private val PagerArtShape = ObsidianShapes.Dp22
private val FeedbackPillShape = ObsidianShapes.Dp24
private val Black72 = Color.Black.copy(alpha = 0.72f)
private val Black35 = Color.Black.copy(alpha = 0.35f)

private const val NO_TRACK_ID = Long.MIN_VALUE

private enum class ArtworkTapFeedbackKind {
    REWIND_10,
    FORWARD_10,
    FAVORITE_ON,
    FAVORITE_OFF
}

/**
 * Lets the transport bar reuse the carousel's animated artwork skip (snap-to-peek handoff)
 * instead of jumping the track and crossfading. Returns false when no neighbor exists or
 * no carousel is attached, so callers fall back to their direct skip callback.
 */
@Stable
class ArtworkSkipController {
    internal var handler: ((Boolean, Float, (() -> Unit)?) -> Boolean)? = null

    fun skip(
        towardNext: Boolean,
        velocityX: Float = if (towardNext) 1600f else -1600f,
        invokeOwner: (() -> Unit)? = null
    ): Boolean = handler?.invoke(towardNext, velocityX, invokeOwner) == true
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
    isVisible: Boolean = true,
    skipController: ArtworkSkipController? = null,
    modifier: Modifier = Modifier
) {
    val track = currentTrack ?: return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val dragOffsetPx = remember { mutableFloatStateOf(0f) }
    val dragOffsetAnim = remember { Animatable(0f) }
    var dragSettleJob by remember { mutableStateOf<Job?>(null) }
    // Non-state on purpose: AnimatedContent's transitionSpec reads this to snap-swap the
    // incoming artwork during a swipe handoff. Snapshot state here could make the transition
    // re-evaluate to crossfade once cleared, flashing the old artwork.
    val handoffSnapTargetIdHolder = remember { longArrayOf(NO_TRACK_ID) }
    // Transport taps landing mid-slide were cancelling each other and dropping skips; queue
    // them so the in-flight slide fires every tap once it lands.
    val queuedSkipCallbacks = remember { mutableListOf<() -> Unit>() }
    val renderedTrackIdHolder = remember { longArrayOf(track.id) }
    // Live gesture inputs are mirrored into holders so the pointer loop never reads stale sizes or neighbors.
    val pagePxState = remember { mutableFloatStateOf(1f) }
    val hasPrevState = remember { mutableStateOf(false) }
    val hasNextState = remember { mutableStateOf(false) }
    val nextTrackIdState = remember { mutableStateOf<Long?>(null) }
    val previousTrackIdState = remember { mutableStateOf<Long?>(null) }
    val currentTrackIdState = rememberUpdatedState(track.id)
    val perfBudget = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
    val allowRgb565 = perfBudget.allowRgb565
    val isReducedMotion = isObsidianReducedMotion()
    val reducedMotionState = rememberUpdatedState(isReducedMotion)

    // Re-evaluate playback window artwork availability if background preloader resolves previously missing art
    val playbackArtRevision by ArtworkAvailabilityCache.playbackArtworkRevision.collectAsStateWithLifecycle()

    // Seamless handoff: the outgoing drag left the incoming track's peek parked at center. Reset the
    // offset in the same composition that swaps tracks so center and peek switch places invisibly.
    if (renderedTrackIdHolder[0] != track.id) {
        renderedTrackIdHolder[0] = track.id
        dragOffsetPx.floatValue = 0f
        if (handoffSnapTargetIdHolder[0] != NO_TRACK_ID &&
            handoffSnapTargetIdHolder[0] != track.id
        ) {
            handoffSnapTargetIdHolder[0] = NO_TRACK_ID
        }
    }
    LaunchedEffect(track.id) {
        dragSettleJob?.cancel()
        dragSettleJob = null
        queuedSkipCallbacks.clear()
        dragOffsetPx.floatValue = 0f
        dragOffsetAnim.snapTo(0f)
        if (handoffSnapTargetIdHolder[0] == track.id) {
            handoffSnapTargetIdHolder[0] = NO_TRACK_ID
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
    // No paused shrink: a smaller idle artwork read as a sudden glitch when the player opened.
    val playBreathScale = animateFloatAsState(
        targetValue = 1.0f,
        animationSpec = if (isReducedMotion || !isVisible) {
            androidx.compose.animation.core.snap()
        } else {
            ObsidianMotion.ArtworkPlayScaleSpring
        },
        label = "artwork_play_breath_scale"
    )

    val prevPlaceholderTint = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.6f) }
    val nextPlaceholderTint = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.7f) }
    val feedbackBorder = remember(dynamicPrimaryColor) { BorderStroke(1.dp, dynamicPrimaryColor.copy(alpha = 0.65f)) }
    val imageLoader = remember(context) { coil.Coil.imageLoader(context) }

    fun settleDragBack(delta: Float, initialVelocity: Float) {
        dragSettleJob?.cancel()
        queuedSkipCallbacks.clear()
        handoffSnapTargetIdHolder[0] = NO_TRACK_ID
        if (reducedMotionState.value) {
            dragOffsetPx.floatValue = 0f
            dragSettleJob = scope.launch { dragOffsetAnim.snapTo(0f) }
            return
        }
        dragSettleJob = scope.launch {
            dragOffsetAnim.snapTo(delta)
            dragOffsetAnim.animateTo(
                targetValue = 0f,
                initialVelocity = initialVelocity,
                animationSpec = ObsidianMotion.CarouselBounceSpring
            ) {
                dragOffsetPx.floatValue = value
            }
        }
    }

    fun commitArtworkSwipe(
        towardNext: Boolean,
        velocityX: Float,
        invokeOwner: (() -> Unit)? = null
    ) {
        val startTrackId = currentTrackIdState.value
        val targetTrackId = if (towardNext) nextTrackIdState.value else previousTrackIdState.value
        if (targetTrackId == null) {
            settleDragBack(dragOffsetPx.floatValue, (velocityX * 0.35f).coerceIn(-1400f, 1400f))
            return
        }
        val page = pagePxState.floatValue.coerceAtLeast(1f)
        val targetOffset = if (towardNext) -page else page
        val startOffset = dragOffsetPx.floatValue
        val initialVelocity = (velocityX * 0.5f).coerceIn(-2400f, 2400f)
        val ownerAction: () -> Unit = invokeOwner
            ?: if (towardNext) ({ latestOnPlayNext() }) else ({ latestOnPlayPrevious(true) })
        if (dragSettleJob?.isActive == true && handoffSnapTargetIdHolder[0] == targetTrackId) {
            queuedSkipCallbacks.add(ownerAction)
            return
        }
        queuedSkipCallbacks.clear()
        dragSettleJob?.cancel()
        handoffSnapTargetIdHolder[0] = targetTrackId
        dragSettleJob = scope.launch {
            if (reducedMotionState.value) {
                dragOffsetAnim.snapTo(targetOffset)
                dragOffsetPx.floatValue = targetOffset
            } else {
                dragOffsetAnim.snapTo(startOffset)
                dragOffsetAnim.animateTo(
                    targetValue = targetOffset,
                    initialVelocity = initialVelocity,
                    animationSpec = ObsidianMotion.CarouselSnapSpring
                ) {
                    dragOffsetPx.floatValue = value
                }
            }
            ObsidianHapticService.onTrackTransition(isManual = true, view = view)
            ownerAction()
            while (queuedSkipCallbacks.isNotEmpty()) {
                queuedSkipCallbacks.removeAt(0).invoke()
            }
            delay(180L)
            if (currentTrackIdState.value == startTrackId) {
                // Owner ignored the swipe (no-op callback): spring the artwork back into place.
                handoffSnapTargetIdHolder[0] = NO_TRACK_ID
                if (reducedMotionState.value) {
                    dragOffsetAnim.snapTo(0f)
                    dragOffsetPx.floatValue = 0f
                } else {
                    dragOffsetAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = ObsidianMotion.CarouselBounceSpring
                    ) {
                        dragOffsetPx.floatValue = value
                    }
                }
            }
        }
    }

    DisposableEffect(skipController) {
        skipController?.handler = { towardNext, velocityX, invokeOwner ->
            val target = if (towardNext) nextTrackIdState.value else previousTrackIdState.value
            if (target == null) {
                false
            } else {
                commitArtworkSwipe(
                    towardNext = towardNext,
                    velocityX = velocityX,
                    invokeOwner = invokeOwner
                )
                true
            }
        }
        onDispose {
            skipController?.handler = null
        }
    }

    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .pointerInput(Unit) {
                val velocityTracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        velocityTracker.resetTracking()
                        dragSettleJob?.cancel()
                        dragSettleJob = null
                        queuedSkipCallbacks.clear()
                        handoffSnapTargetIdHolder[0] = NO_TRACK_ID
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        val page = pagePxState.floatValue.coerceAtLeast(1f)
                        val raw = dragOffsetPx.floatValue + dragAmount
                        val hasNeighbor = if (raw >= 0f) hasPrevState.value else hasNextState.value
                        dragOffsetPx.floatValue = when {
                            raw.absoluteValue <= page -> raw
                            hasNeighbor -> raw.coerceIn(-page, page)
                            else -> {
                                // No neighbor on this side: a short rubber-band at the page edge.
                                val sign = if (raw >= 0f) 1f else -1f
                                sign * (page + ((raw.absoluteValue - page) * 0.12f).coerceAtMost(page * 0.12f))
                            }
                        }
                    },
                    onDragEnd = {
                        val page = pagePxState.floatValue.coerceAtLeast(1f)
                        val delta = dragOffsetPx.floatValue
                        val velX = velocityTracker.calculateVelocity().x.coerceIn(-3600f, 3600f)
                        dragSettleJob?.cancel()
                        when {
                            hasNextState.value && (delta < -page * 0.25f || (velX < -650f && delta < -page * 0.04f)) ->
                                commitArtworkSwipe(towardNext = true, velocityX = velX)
                            hasPrevState.value && (delta > page * 0.25f || (velX > 650f && delta > page * 0.04f)) ->
                                commitArtworkSwipe(towardNext = false, velocityX = velX)
                            else -> settleDragBack(delta, (velX * 0.35f).coerceIn(-1400f, 1400f))
                        }
                    },
                    onDragCancel = {
                        settleDragBack(dragOffsetPx.floatValue, 0f)
                    }
                )
            }
    ) {
        // Compute deterministic responsive square size from available container bounds so artwork
        // never clips, never stretches awkwardly on tablets, and never shifts during image loads.
        val isCompactStage = maxHeight < 220.dp || maxWidth < 330.dp
        val isWideStage = maxWidth >= 500.dp
        // Apple Music-style hero: the artwork claims nearly the whole stage width.
        val widthRatio = if (isWideStage) 0.86f else 0.98f
        val heightRatio = if (isCompactStage) 0.96f else 0.98f
        val centerArtSize = minOf(maxWidth * widthRatio, maxHeight * heightRatio)
            .coerceIn(112.dp, 440.dp)
        // Low-RAM devices decode smaller covers and drop the heavy artwork shadow; the layout
        // is unchanged, only the GPU/bitmap cost scales to the device.
        val heroDecodeSizePx = when {
            allowRgb565 -> 384
            isWideStage -> 640
            else -> 512
        }
        val peekDecodeSizePx = when {
            allowRgb565 -> 192
            isWideStage -> 384
            else -> 320
        }
        val artShadowElevation = if (allowRgb565) 4.dp else 18.dp
        val centerArtSizePx = with(LocalDensity.current) { centerArtSize.toPx() }
        val neighborGapPx = with(LocalDensity.current) { 14.dp.toPx() }
        val pagePx = centerArtSizePx + neighborGapPx

        SideEffect {
            pagePxState.floatValue = pagePx
            hasPrevState.value = previousTrack != null
            hasNextState.value = nextTrack != null
            nextTrackIdState.value = nextTrack?.id
            previousTrackIdState.value = previousTrack?.id
        }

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

        val colorScheme = androidx.compose.material3.MaterialTheme.colorScheme
        var is3dParallaxZoomed by remember(track.id) { mutableStateOf(false) }
        val parallaxZoomScaleState = animateFloatAsState(
            targetValue = if (is3dParallaxZoomed && !isReducedMotion && isVisible) 1.03f else 1.0f,
            animationSpec = if (isReducedMotion || !isVisible) androidx.compose.animation.core.snap() else ObsidianMotion.PlayerScaleSpring,
            label = "artwork_zoom_scale"
        )
        val restBorderColor = remember(colorScheme.outlineVariant) { colorScheme.outlineVariant.copy(alpha = 0.55f) }
        val centerBorderColor = remember(restBorderColor, dynamicPrimaryColor, is3dParallaxZoomed) {
            if (is3dParallaxZoomed) dynamicPrimaryColor.copy(alpha = 0.50f) else restBorderColor
        }
        // Drag-revealed neighbor cards converge to the exact center-card look at progress 1 so the
        // handoff track swap can replace the peek with the center layer without a visible jump.
        if (previousTrack != null) {
            val prevPeekKey = remember(previousTrack.id, previousTrack.albumArtUrl, peekDecodeSizePx) {
                "peek_art_${previousTrack.id}_${previousTrack.albumArtUrl.hashCode()}_$peekDecodeSizePx"
            }
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        val d = dragOffsetPx.floatValue
                        val progress = (d / pagePx).coerceIn(0f, 1f)
                        alpha = progress
                        // Read in draw phase: reading these in composition recomposed the
                        // whole carousel body on every breath/zoom animation frame.
                        val neighborScale = lerp(0.82f, 1f, progress) *
                            playBreathScale.value * parallaxZoomScaleState.value
                        scaleX = neighborScale
                        scaleY = neighborScale
                        translationX = d - pagePx
                    }
                    .size(centerArtSize)
                    .shadow(elevation = artShadowElevation, shape = CenterArtShape)
                    .clip(CenterArtShape)
                    .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                    .border(1.dp, restBorderColor, CenterArtShape)
                    .semantics {
                        contentDescription = "Previous track: ${previousTrack.title}"
                    },
                contentAlignment = Alignment.Center
            ) {
                CarouselPeekArtworkLeaf(
                    track = previousTrack,
                    cacheKey = prevPeekKey,
                    decodeSizePx = peekDecodeSizePx,
                    allowRgb565 = allowRgb565,
                    playbackArtRevision = playbackArtRevision,
                    centerArtSize = centerArtSize,
                    contentDescription = null,
                    placeholderTint = prevPlaceholderTint
                )
            }
        }
        if (nextTrack != null) {
            val nextPeekKey = remember(nextTrack.id, nextTrack.albumArtUrl, peekDecodeSizePx) {
                "peek_art_${nextTrack.id}_${nextTrack.albumArtUrl.hashCode()}_$peekDecodeSizePx"
            }
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        val d = dragOffsetPx.floatValue
                        val progress = (-d / pagePx).coerceIn(0f, 1f)
                        alpha = progress
                        // Read in draw phase: reading these in composition recomposed the
                        // whole carousel body on every breath/zoom animation frame.
                        val neighborScale = lerp(0.82f, 1f, progress) *
                            playBreathScale.value * parallaxZoomScaleState.value
                        scaleX = neighborScale
                        scaleY = neighborScale
                        translationX = d + pagePx
                    }
                    .size(centerArtSize)
                    .shadow(elevation = artShadowElevation, shape = CenterArtShape)
                    .clip(CenterArtShape)
                    .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                    .border(1.dp, restBorderColor, CenterArtShape)
                    .semantics {
                        contentDescription = "Next track: ${nextTrack.title}"
                    },
                contentAlignment = Alignment.Center
            ) {
                CarouselPeekArtworkLeaf(
                    track = nextTrack,
                    cacheKey = nextPeekKey,
                    decodeSizePx = peekDecodeSizePx,
                    allowRgb565 = allowRgb565,
                    playbackArtRevision = playbackArtRevision,
                    centerArtSize = centerArtSize,
                    contentDescription = null,
                    placeholderTint = nextPlaceholderTint
                )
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
                    val dragProgress = (d.absoluteValue / pagePx).coerceIn(0f, 1f)
                    val dragScale = lerp(1f, 0.88f, dragProgress)
                    val breathScale = if (isHeroTransitioning) 1f else playBreathScale.value
                    val combinedScale = dragScale * breathScale * parallaxZoomScaleState.value
                    translationX = d
                    scaleX = combinedScale
                    scaleY = combinedScale
                    alpha = lerp(1f, 0.72f, dragProgress)
                }
                .size(centerArtSize)
                .sharedAlbumArt(track.id, CenterArtShape)
                .shadow(elevation = artShadowElevation, shape = CenterArtShape)
                .clip(CenterArtShape)
                .background(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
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
                    // The incoming cover is fully opaque on top from the first frame, while the
                    // outgoing one only fades underneath where it is covered. No frame can show
                    // the previous artwork, which is what read as a microflash.
                    if (isReducedMotion || targetState.id == handoffSnapTargetIdHolder[0]) {
                        fadeIn(androidx.compose.animation.core.snap()) togetherWith
                            fadeOut(androidx.compose.animation.core.snap())
                    } else {
                        fadeIn(androidx.compose.animation.core.snap()) togetherWith
                            fadeOut(
                                MotionSpec.tweenQuick(
                                    durationMillis = 120,
                                    easing = MotionSpec.EasingEmphasizedAccelerate
                                )
                            )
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
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        // Page transform: outgoing pages shrink/dim/settle as
                        // the swipe progresses (draw-phase pager read, smooth
                        // at any refresh rate, zero recomposition).
                        val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                        val absOffset = kotlin.math.abs(pageOffset).coerceIn(0f, 1f)
                        if (absOffset > 0.001f) {
                            val eased = absOffset * (2f - absOffset)
                            scaleX = 1f - 0.07f * eased
                            scaleY = 1f - 0.07f * eased
                            alpha = 1f - 0.35f * eased
                            translationY = eased * 8.dp.toPx()
                        }
                    }
            ) {
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .graphicsLayer {
                            shape = PagerArtShape
                            clip = true
                        }
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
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
    centerArtSize: androidx.compose.ui.unit.Dp,
    contentDescription: String?,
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
            model = remember(track.id, track.albumArtUrl, track.localFilePath, allowRgb565, cacheKey, decodeSizePx) {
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
            cornerRadius = 22.dp,
            iconSize = (centerArtSize * 0.24f).coerceIn(36.dp, 68.dp),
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
        currentHeroArtKey.takeIf { key -> memCache?.get(key) != null }
            ?: SharedArtworkCacheRegistry.getWarmPlaceholder(track.id)?.takeIf { key ->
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
        // Never seed a new track with the previous track's hero: that full-opacity
        // placeholder is the one-frame flash of the old cover. The new track's own
        // warm peek/mini art (or nothing) backs the crossfade instead.
        warmSharedPlaceholder
    }
    // Captured once per track identity so later availability revisions cannot rebuild the
    // in-flight Coil request and restart the image mid-transition.
    val stablePlaceholderKey = remember(track.id, currentArtSourceIdentity, heroDecodeSizePx) {
        resolvedPlaceholderKey
    }
    // Keep the crossfade whenever a warm placeholder (often the previous track's cover) backs
    // the new image: snapping it off is what made song changes flash the old artwork.
    val skipCrossfade = isReducedMotion || isSameDisplayedArt
    val hasCenterArt = remember(track.id, track.albumArtUrl, track.localFilePath, playbackArtRevision) {
        hasRealArtwork(track)
    }
    var centerArtLoaded by remember(track.id, currentArtSourceIdentity) {
        mutableStateOf(warmSharedPlaceholder != null)
    }
    var centerArtFailed by remember(track.id, currentArtSourceIdentity) {
        mutableStateOf(false)
    }
    // A failed first attempt may succeed once the preloader writes the cache file; retrying is
    // done by re-entering the AsyncImage branch, not by rebuilding a request that already loaded.
    LaunchedEffect(track.id, playbackArtRevision) {
        if (centerArtFailed) centerArtFailed = false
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
                stablePlaceholderKey
            ) {
                ImageRequest.Builder(context)
                    .data(track)
                    .size(heroDecodeSizePx)
                    .allowRgb565(allowRgb565)
                    .precision(coil.size.Precision.INEXACT)
                    .memoryCacheKey(currentHeroArtKey)
                    .placeholderMemoryCacheKey(stablePlaceholderKey)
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
