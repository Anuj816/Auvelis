@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.anuj.obsidian.ui.animation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sin

val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalNavAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }
val LocalInlineQueueSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalInlineQueueAnimScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

fun Modifier.drawLayoutBounds(enabled: Boolean = false): Modifier {
    if (!enabled) return this
    return this.drawWithContent {
        drawContent()
        drawRect(
            color = Color(0x6600E5FF),
            style = Stroke(width = 1.dp.toPx())
        )
    }
}

fun Modifier.hardwareAccelerated(): Modifier = this.graphicsLayer {
    compositingStrategy = CompositingStrategy.Auto
}

fun Modifier.hardwareOffscreenLayer(): Modifier = this.graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}

fun Modifier.hardwareModulateLayer(): Modifier = this.graphicsLayer {
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

/**
 * Bounded, thread-safe registry of hot Coil [coil.memory.MemoryCache.Key] entries per track ID.
 * Links MiniPlayer (160px) and FullPlayer (512/640px) artwork requests so both expand and collapse
 * transitions render the cached bitmap on Frame 0 with zero blank flash or redundant crossfade.
 */
object SharedArtworkCacheRegistry {
    private const val MAX_ENTRIES = 16
    private val lock = Any()
    private val heroKeys = object : LinkedHashMap<Long, coil.memory.MemoryCache.Key>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, coil.memory.MemoryCache.Key>?): Boolean =
            size > MAX_ENTRIES
    }
    private val miniKeys = object : LinkedHashMap<Long, coil.memory.MemoryCache.Key>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, coil.memory.MemoryCache.Key>?): Boolean =
            size > MAX_ENTRIES
    }

    fun recordMini(trackId: Long, key: coil.memory.MemoryCache.Key) {
        synchronized(lock) {
            miniKeys[trackId] = key
        }
    }

    fun recordHero(trackId: Long, key: coil.memory.MemoryCache.Key) {
        synchronized(lock) {
            heroKeys[trackId] = key
        }
    }

    /** Returns the highest-resolution already-decoded key for [trackId], if any. */
    fun getWarmPlaceholder(trackId: Long): coil.memory.MemoryCache.Key? = synchronized(lock) {
        heroKeys[trackId] ?: miniKeys[trackId]
    }
}

@Composable
fun Modifier.sharedAlbumArt(trackId: Long, shape: Shape): Modifier {
    val sharedScope = LocalSharedTransitionScope.current
    val animScope = LocalNavAnimatedVisibilityScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this.graphicsLayer {
            this.shape = shape
            clip = true
        }
    }
    return with(sharedScope) {
        this@sharedAlbumArt
            .sharedElement(
                state = rememberSharedContentState(key = "hero_art_$trackId"),
                animatedVisibilityScope = animScope,
                boundsTransform = { _, _ -> ObsidianMotion.Player.HeroRectSpring },
                placeHolderSize = SharedTransitionScope.PlaceHolderSize.contentSize,
                clipInOverlayDuringTransition = OverlayClip(shape),
                zIndexInOverlay = 3f
            )
            .graphicsLayer {
                this.shape = shape
                clip = true
            }
    }
}

@Composable
fun Modifier.sharedTrackTitle(
    trackId: Long,
    alignment: Alignment = Alignment.CenterStart
): Modifier {
    val sharedScope = LocalSharedTransitionScope.current
    val animScope = LocalNavAnimatedVisibilityScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this
    }
    return with(sharedScope) {
        this@sharedTrackTitle.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "hero_title_$trackId"),
            animatedVisibilityScope = animScope,
            enter = fadeIn(animationSpec = ObsidianMotion.Player.SharedTextFadeEnter),
            exit = fadeOut(animationSpec = ObsidianMotion.Player.SharedTextFadeExit),
            boundsTransform = { _, _ -> ObsidianMotion.Player.HeroTextRectSpring },
            resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(
                contentScale = ContentScale.Fit,
                alignment = alignment
            ),
            placeHolderSize = SharedTransitionScope.PlaceHolderSize.contentSize,
            zIndexInOverlay = 2.6f
        )
    }
}

@Composable
fun Modifier.sharedTrackArtist(
    trackId: Long,
    alignment: Alignment = Alignment.CenterStart
): Modifier {
    val sharedScope = LocalSharedTransitionScope.current
    val animScope = LocalNavAnimatedVisibilityScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this
    }
    return with(sharedScope) {
        this@sharedTrackArtist.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "hero_artist_$trackId"),
            animatedVisibilityScope = animScope,
            enter = fadeIn(animationSpec = ObsidianMotion.Player.SharedTextFadeEnter),
            exit = fadeOut(animationSpec = ObsidianMotion.Player.SharedTextFadeExit),
            boundsTransform = { _, _ -> ObsidianMotion.Player.HeroTextRectSpring },
            resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(
                contentScale = ContentScale.Fit,
                alignment = alignment
            ),
            placeHolderSize = SharedTransitionScope.PlaceHolderSize.contentSize,
            zIndexInOverlay = 2.4f
        )
    }
}

@Composable
fun Modifier.inlineQueueSharedArt(trackId: Long, shape: Shape): Modifier {
    val sharedScope = LocalInlineQueueSharedScope.current
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this.graphicsLayer {
            this.shape = shape
            clip = true
        }
    }
    return with(sharedScope) {
        this@inlineQueueSharedArt
            .sharedElement(
                state = rememberSharedContentState(key = "inline_queue_art_$trackId"),
                animatedVisibilityScope = animScope,
                boundsTransform = { _, _ -> ObsidianMotion.Player.InlineQueueHeroRectSpring },
                clipInOverlayDuringTransition = OverlayClip(shape),
                zIndexInOverlay = 4f
            )
            .graphicsLayer {
                this.shape = shape
                clip = true
            }
    }
}

@Composable
fun Modifier.inlineQueueSharedTitle(trackId: Long): Modifier {
    val sharedScope = LocalInlineQueueSharedScope.current
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this
    }
    return with(sharedScope) {
        this@inlineQueueSharedTitle.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "inline_queue_title_$trackId"),
            animatedVisibilityScope = animScope,
            boundsTransform = { _, _ -> ObsidianMotion.Player.InlineQueueHeroRectSpring },
            resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(
                contentScale = ContentScale.Inside,
                alignment = Alignment.CenterStart
            ),
            zIndexInOverlay = 4f
        )
    }
}

@Composable
fun Modifier.inlineQueueSharedArtist(trackId: Long): Modifier {
    val sharedScope = LocalInlineQueueSharedScope.current
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this
    }
    return with(sharedScope) {
        this@inlineQueueSharedArtist.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "inline_queue_artist_$trackId"),
            animatedVisibilityScope = animScope,
            boundsTransform = { _, _ -> ObsidianMotion.Player.InlineQueueHeroRectSpring },
            resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(
                contentScale = ContentScale.Inside,
                alignment = Alignment.CenterStart
            ),
            zIndexInOverlay = 4f
        )
    }
}

@Composable
fun Modifier.inlineQueueSharedFavorite(trackId: Long): Modifier {
    val sharedScope = LocalInlineQueueSharedScope.current
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (sharedScope == null || animScope == null || isReducedMotion) {
        return this
    }
    return with(sharedScope) {
        this@inlineQueueSharedFavorite.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "inline_queue_fav_$trackId"),
            animatedVisibilityScope = animScope,
            boundsTransform = { _, _ -> ObsidianMotion.Player.InlineQueueHeroRectSpring },
            zIndexInOverlay = 4f
        )
    }
}

@Composable
fun Modifier.inlineQueueContentSlide(): Modifier {
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (animScope == null || isReducedMotion) {
        return this
    }
    return with(animScope) {
        this@inlineQueueContentSlide.animateEnterExit(
            enter = fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
                slideInVertically(
                    animationSpec = MotionSpec.SpringHeroIntOffset,
                    initialOffsetY = { (it * 0.14f).toInt() }
                ),
            exit = fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
                slideOutVertically(
                    animationSpec = MotionSpec.SpringSmoothIntOffset,
                    targetOffsetY = { (it * 0.10f).toInt() }
                )
        )
    }
}

@Composable
fun Modifier.inlineQueueFadeScale(): Modifier {
    val animScope = LocalInlineQueueAnimScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (animScope == null || isReducedMotion) {
        return this
    }
    return with(animScope) {
        this@inlineQueueFadeScale.animateEnterExit(
            enter = fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
                scaleIn(initialScale = 0.92f, animationSpec = ObsidianMotion.Player.NonArtScaleSpring),
            exit = fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
                scaleOut(targetScale = 0.92f, animationSpec = ObsidianMotion.Player.NonArtScaleSpring)
        )
    }
}

@Composable
fun Modifier.nonArtContentTransition(slideOffsetFraction: Float = 0f): Modifier {
    val animScope = LocalNavAnimatedVisibilityScope.current
    val isReducedMotion = isObsidianReducedMotion()
    if (animScope == null || isReducedMotion) {
        return this
    }
    return with(animScope) {
        val baseEnter = fadeIn(animationSpec = ObsidianMotion.Player.NonArtFadeEnter) +
            scaleIn(
                initialScale = 0.965f,
                animationSpec = ObsidianMotion.Player.NonArtScaleSpring
            )
        val fullEnter = if (slideOffsetFraction != 0f) {
            baseEnter + slideInVertically(
                animationSpec = ObsidianMotion.Player.NonArtSlideOffsetSpring,
                initialOffsetY = { (it * slideOffsetFraction).toInt() }
            )
        } else {
            baseEnter
        }
        val baseExit = fadeOut(animationSpec = ObsidianMotion.Player.NonArtFadeExit)
        val fullExit = if (slideOffsetFraction != 0f) {
            baseExit + slideOutVertically(
                animationSpec = ObsidianMotion.Player.NonArtSlideOffsetSpring,
                targetOffsetY = { (it * slideOffsetFraction * 0.65f).toInt() }
            )
        } else {
            baseExit
        }
        this@nonArtContentTransition.animateEnterExit(
            enter = fullEnter,
            exit = fullExit
        )
    }
}

@Composable
fun Modifier.ambientPulseGlow(
    enabled: Boolean = true,
    color: Color = Color(0xFF00E5FF),
    maxAlpha: Float = 0.35f,
    minScale: Float = 1.0f,
    maxScale: Float = 1.08f
): Modifier {
    if (!enabled) return this
    val canPulseByBudget by remember {
        DevicePerformanceManager.budgetFlow
            .map { !it.isReducedMotion && it.tier != DevicePerformanceTier.POTATO }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion && it.tier != DevicePerformanceTier.POTATO
        }
    )
    val isCoveredByPlayer by DevicePerformanceManager.fullPlayerOpaqueFlow.collectAsStateWithLifecycle()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED) ||
        LocalReducedMotion.current ||
        !canPulseByBudget ||
        isCoveredByPlayer
    ) {
        return this
    }
    val transition = rememberInfiniteTransition(label = "ambient_pulse")
    val pulseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = MotionSpec.EqualizerLoopSpec,
        label = "ambient_pulse_fraction"
    )
    return this.graphicsLayer {
        if (DevicePerformanceManager.isListScrollingActive || DevicePerformanceManager.isSheetAnimatingActive) {
            return@graphicsLayer
        }
        val f = pulseState.value
        val s = minScale + (maxScale - minScale) * f
        scaleX = s
        scaleY = s
        alpha = (1f - maxAlpha * 0.25f) + (maxAlpha * 0.25f) * f
    }
}

@Composable
fun Modifier.pressSpring(
    scaleDown: Float = 0.94f,
    shape: Shape? = null
): Modifier {
    val isReduced = isObsidianReducedMotion()
    if (isReduced) {
        return if (shape != null) {
            this.graphicsLayer {
                this.shape = shape
                clip = true
            }
        } else {
            this
        }
    }
    val scaleState = remember { mutableFloatStateOf(1f) }
    return this
        .graphicsLayer {
            val s = scaleState.floatValue
            if (s != 1f) {
                scaleX = s
                scaleY = s
            }
            if (shape != null) {
                this.shape = shape
                clip = true
            }
        }
        .pointerInput(scaleDown) {
            coroutineScope {
                var activeJob: Job? = null
                awaitEachGesture {
                    awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    if (!DevicePerformanceManager.currentBudget.isReducedMotion) {
                        activeJob?.cancel()
                        activeJob = launch {
                            androidx.compose.animation.core.animate(
                                initialValue = scaleState.floatValue,
                                targetValue = scaleDown,
                                animationSpec = MotionSpec.SpringMicro
                            ) { value, _ ->
                                scaleState.floatValue = value
                            }
                        }
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        activeJob?.cancel()
                        activeJob = launch {
                            val current = scaleState.floatValue
                            if (current != 1f) {
                                androidx.compose.animation.core.animate(
                                    initialValue = current,
                                    targetValue = 1f,
                                    animationSpec = MotionSpec.SpringMicro
                                ) { value, _ ->
                                    scaleState.floatValue = value
                                }
                            }
                        }
                    }
                }
            }
        }
}

@Composable
fun Modifier.tactilePressBounce(
    scaleDown: Float = 0.94f,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null
): Modifier = this.pressScale(scaleDown = scaleDown, enabled = enabled, onClick = onClick)

@Composable
private fun rememberInteractionPressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
    scaleDown: Float,
    isReducedMotion: Boolean
): FloatState {
    val scaleState = remember { mutableFloatStateOf(1f) }
    LaunchedEffect(interactionSource, enabled, scaleDown, isReducedMotion) {
        if (!enabled || isReducedMotion) {
            if (scaleState.floatValue != 1f) scaleState.floatValue = 1f
            return@LaunchedEffect
        }
        var activeAnimJob: Job? = null
        try {
            interactionSource.interactions.collect { interaction ->
                if (DevicePerformanceManager.currentBudget.isReducedMotion) {
                    activeAnimJob?.cancel()
                    if (scaleState.floatValue != 1f) scaleState.floatValue = 1f
                    return@collect
                }
                when (interaction) {
                    is PressInteraction.Press -> {
                        activeAnimJob?.cancel()
                        activeAnimJob = launch {
                            androidx.compose.animation.core.animate(
                                initialValue = scaleState.floatValue,
                                targetValue = scaleDown,
                                animationSpec = MotionSpec.SpringMicro
                            ) { value, _ ->
                                scaleState.floatValue = value
                            }
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        activeAnimJob?.cancel()
                        activeAnimJob = launch {
                            val current = scaleState.floatValue
                            if (current != 1f) {
                                androidx.compose.animation.core.animate(
                                    initialValue = current,
                                    targetValue = 1f,
                                    animationSpec = MotionSpec.SpringMicro
                                ) { value, _ ->
                                    scaleState.floatValue = value
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            activeAnimJob?.cancel()
            if (scaleState.floatValue != 1f) {
                scaleState.floatValue = 1f
            }
        }
    }
    return scaleState
}

@Composable
fun Modifier.circularBounceClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.92f,
    hapticEnabled: Boolean = true,
    onClick: () -> Unit
): Modifier = this.bounceClickable(
    enabled = enabled,
    scaleDown = scaleDown,
    shape = CircleShape,
    hapticEnabled = hapticEnabled,
    onClick = onClick
)

@Composable
fun Modifier.circularBounceCombinedClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.92f,
    hapticEnabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = this.bounceCombinedClickable(
    enabled = enabled,
    scaleDown = scaleDown,
    shape = CircleShape,
    hapticEnabled = hapticEnabled,
    onLongClick = onLongClick,
    onClick = onClick
)

@Composable
fun Modifier.bounceClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.92f,
    shape: Shape? = null,
    hapticEnabled: Boolean = true,
    onClick: () -> Unit
): Modifier {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isReducedMotion = isObsidianReducedMotion()
    val base = if (isReducedMotion) {
        if (shape != null) {
            this.graphicsLayer {
                this.shape = shape
                clip = true
            }
        } else this
    } else {
        val scaleState = rememberInteractionPressScale(interactionSource, enabled, scaleDown, false)
        this.graphicsLayer {
            val s = scaleState.floatValue
            if (s != 1f) {
                scaleX = s
                scaleY = s
            }
            if (shape != null) {
                this.shape = shape
                clip = true
            }
        }
    }
    return base.clickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = true),
        enabled = enabled,
        onClick = {
            if (hapticEnabled) haptic.safePerform()
            onClick()
        }
    )
}

@Composable
fun Modifier.bounceCombinedClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.92f,
    shape: Shape? = null,
    hapticEnabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isReducedMotion = isObsidianReducedMotion()
    val base = if (isReducedMotion) {
        if (shape != null) {
            this.graphicsLayer {
                this.shape = shape
                clip = true
            }
        } else this
    } else {
        val scaleState = rememberInteractionPressScale(interactionSource, enabled, scaleDown, false)
        this.graphicsLayer {
            val s = scaleState.floatValue
            if (s != 1f) {
                scaleX = s
                scaleY = s
            }
            if (shape != null) {
                this.shape = shape
                clip = true
            }
        }
    }
    return base.combinedClickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = true),
        enabled = enabled,
        onLongClick = if (onLongClick != null) {
            {
                if (hapticEnabled) haptic.safePerform(HapticFeedbackType.LongPress)
                onLongClick()
            }
        } else {
            null
        },
        onClick = {
            if (hapticEnabled) haptic.safePerform()
            onClick()
        }
    )
}

@Composable
fun AnimatedPlayPauseIcon(
    isPlaying: Boolean,
    tint: Color = Color.White,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    if (isReducedMotion) {
        Icon(
            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = tint,
            modifier = modifier.size(size)
        )
        return
    }
    // Single-node GPU spring pop: eliminates AnimatedContent subcomposition + dual-icon layout on every tap
    val popScale = remember { Animatable(1f) }
    val lastPlaying = remember { booleanArrayOf(isPlaying) }
    LaunchedEffect(isPlaying) {
        if (lastPlaying[0] != isPlaying) {
            lastPlaying[0] = isPlaying
            popScale.snapTo(0.76f)
            popScale.animateTo(1f, animationSpec = MotionSpec.SpringPop)
        }
    }
    Icon(
        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
        contentDescription = if (isPlaying) "Pause" else "Play",
        tint = tint,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                val s = popScale.value
                if (s != 1f) {
                    scaleX = s
                    scaleY = s
                }
            }
    )
}

@Composable
fun AnimatedFavoriteIcon(
    isFavorite: Boolean,
    activeTint: Color,
    inactiveTint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val burstScale = remember { Animatable(1f) }
    val prevFavorite = remember { booleanArrayOf(isFavorite) }
    LaunchedEffect(isFavorite, isReducedMotion) {
        val justFavorited = isFavorite && !prevFavorite[0]
        prevFavorite[0] = isFavorite
        if (justFavorited && !isReducedMotion) {
            burstScale.animateTo(1.26f, animationSpec = MotionSpec.SpringMicro)
            burstScale.animateTo(1f, animationSpec = ObsidianMotion.Micro.FavoriteBurst)
        } else if (burstScale.value != 1f) {
            if (isReducedMotion) burstScale.snapTo(1f)
            else burstScale.animateTo(1f, animationSpec = MotionSpec.SpringSmooth)
        }
    }
    val resolvedTint = if (isReducedMotion) {
        if (isFavorite) activeTint else inactiveTint
    } else {
        animateColorAsState(
            targetValue = if (isFavorite) activeTint else inactiveTint,
            animationSpec = MotionSpec.SpringColor,
            label = "favorite_tint"
        ).value
    }
    Icon(
        imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
        contentDescription = if (isFavorite) "Favorited" else "Unfavorited",
        tint = resolvedTint,
        modifier = modifier
            .size(size)
            .then(
                if (isReducedMotion) Modifier
                else Modifier.graphicsLayer {
                    val s = burstScale.value
                    if (s != 1f) {
                        scaleX = s
                        scaleY = s
                    }
                }
            )
    )
}

@Composable
fun AnimatedFavoriteBurstIcon(
    isFavorite: Boolean,
    onToggle: () -> Unit,
    activeTint: Color = Color(0xFFFF3366),
    inactiveTint: Color = Color(0xFFA0A4B8),
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size + 12.dp)
            .circularBounceClickable {
                onToggle()
            }
    ) {
        AnimatedFavoriteIcon(
            isFavorite = isFavorite,
            activeTint = activeTint,
            inactiveTint = inactiveTint,
            size = size
        )
    }
}

@Composable
fun AnimatedVinylRecordPlatter(
    isPlaying: Boolean,
    coverUrl: String? = null,
    rpm: Float = 33.3f,
    glowColor: Color = Color(0xFF00E5FF),
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val isReducedMotion = isObsidianReducedMotion()
    val angleDeg = remember { mutableFloatStateOf(0f) }
    val latestRpm by rememberUpdatedState(if (rpm.isFinite()) rpm.coerceIn(1f, 90f) else 33.3f)
    val latestIsReduced by rememberUpdatedState(isReducedMotion)

    LaunchedEffect(lifecycleOwner, isPlaying, isReducedMotion) {
        if (!isPlaying || isReducedMotion) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastFrameNs = 0L
            while (isActive) {
                if (DevicePerformanceManager.isListScrollingActive || latestIsReduced) {
                    lastFrameNs = 0L
                    delay(100L)
                    continue
                }
                withFrameNanos { nowNs ->
                    if (lastFrameNs != 0L) {
                        val dtSec = ((nowNs - lastFrameNs).coerceIn(0L, 64_000_000L)) / 1_000_000_000f
                        val degPerSec = latestRpm * 6f
                        angleDeg.floatValue = (angleDeg.floatValue + degPerSec * dtSec) % 360f
                    }
                    lastFrameNs = nowNs
                }
            }
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer {
                if (!isReducedMotion) {
                    rotationZ = angleDeg.floatValue
                }
                this.shape = CircleShape
                clip = true
            }
            .background(Color(0xFF0D0F14))
            .border(1.5.dp, glowColor.copy(alpha = if (isPlaying) 0.65f else 0.25f), CircleShape)
    ) {
        if (!coverUrl.isNullOrBlank()) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val platterModel = remember(coverUrl, context) {
                coil.request.ImageRequest.Builder(context)
                    .data(coverUrl)
                    .memoryCacheKey("vinyl_art_$coverUrl")
                    .size(192)
                    .allowRgb565(true)
                    .precision(coil.size.Precision.INEXACT)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = platterModel,
                contentDescription = "Vinyl Platter",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize(0.55f)
                    .graphicsLayer {
                        this.shape = CircleShape
                        clip = true
                    }
            )
        } else {
            Icon(
                imageVector = Icons.Default.Album,
                contentDescription = "Vinyl Platter",
                tint = glowColor,
                modifier = Modifier.fillMaxSize(0.45f)
            )
        }
    }
}

@Composable
fun EqualizerSpectrumLiveBar(
    isPlaying: Boolean,
    primaryColor: Color = Color(0xFF00E5FF),
    secondaryColor: Color = Color(0xFF7C4DFF),
    barCount: Int = 4,
    modifier: Modifier = Modifier
) {
    val canAnimateByBudget by remember {
        DevicePerformanceManager.budgetFlow
            .map { !it.isReducedMotion && it.tier != DevicePerformanceTier.POTATO }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            !it.isReducedMotion && it.tier != DevicePerformanceTier.POTATO
        }
    )
    val isCoveredByPlayer by DevicePerformanceManager.fullPlayerOpaqueFlow.collectAsStateWithLifecycle()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val shouldAnimate = isPlaying &&
        lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
        !LocalReducedMotion.current &&
        canAnimateByBudget &&
        !isCoveredByPlayer

    val animatedPhase = if (shouldAnimate) {
        rememberInfiniteTransition(label = "eq_live_bar").animateFloat(
            initialValue = 0f,
            targetValue = (Math.PI * 2.0).toFloat(),
            animationSpec = MotionSpec.EqualizerLoopSpec,
            label = "eq_phase"
        )
    } else {
        null
    }
    val staticHeights = remember { floatArrayOf(0.55f, 0.90f, 0.70f, 0.45f) }

    val safeBarCount = barCount.coerceAtLeast(1)
    Spacer(
        modifier = modifier.drawWithCache {
            val totalWidth = size.width
            val barHeightMax = size.height
            val barSpacing = 2.5.dp.toPx()
            val totalSpacing = barSpacing * (safeBarCount - 1)
            val barWidth = ((totalWidth - totalSpacing) / safeBarCount).coerceAtLeast(1.5.dp.toPx())
            val barCorner = CornerRadius(barWidth / 2f, barWidth / 2f)
            val barBrush = Brush.verticalGradient(
                colors = listOf(primaryColor, secondaryColor),
                startY = 0f,
                endY = barHeightMax
            )

            onDrawBehind {
                val scrollPaused = DevicePerformanceManager.isListScrollingActive ||
                    DevicePerformanceManager.isSheetAnimatingActive
                val phase = if (scrollPaused) 0f else (animatedPhase?.value ?: 0f)
                for (i in 0 until safeBarCount) {
                    val activeFraction = if (!isPlaying) {
                        0.22f
                    } else if (animatedPhase == null || scrollPaused) {
                        staticHeights[i % staticHeights.size]
                    } else {
                        val base = staticHeights[i % staticHeights.size]
                        val wave = sin(phase + i * 1.35f) * 0.28f
                        (base + wave).coerceIn(0.22f, 0.98f)
                    }
                    val currentBarHeight = barHeightMax * activeFraction
                    val x = i * (barWidth + barSpacing)
                    val y = barHeightMax - currentBarHeight

                    drawRoundRect(
                        brush = barBrush,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, currentBarHeight),
                        cornerRadius = barCorner
                    )
                }
            }
        }
    )
}
