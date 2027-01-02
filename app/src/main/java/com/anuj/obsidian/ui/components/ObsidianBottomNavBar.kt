package com.anuj.obsidian.ui.components

import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import android.view.PixelCopy
import androidx.compose.animation.core.tween
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.DisposableEffect
import android.os.Looper
import android.os.Handler
import android.os.Build
import android.graphics.Bitmap
import android.app.Activity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.LocalGlassIntensity
import com.anuj.obsidian.ui.theme.glassAlphaFor
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

@Immutable
internal data class NavDockEdgeZoom(
    val pivotFractionX: Float,
    val scaleX: Float,
    val scaleY: Float,
    val shiftFraction: Float,
    val leftEdgeIntensity: Float,
    val rightEdgeIntensity: Float
)

internal fun computeNavRubberBandSlot(rawSlot: Float, maxSlot: Float): Float {
    if (!rawSlot.isFinite() || !maxSlot.isFinite()) return 0f
    val clampedMax = maxSlot.coerceAtLeast(0f)
    if (clampedMax <= 0f) return 0f
    return when {
        rawSlot < 0f -> (rawSlot * 0.22f).coerceAtLeast(-0.32f)
        rawSlot > clampedMax -> clampedMax + ((rawSlot - clampedMax) * 0.22f).coerceAtMost(0.32f)
        else -> rawSlot
    }
}

internal fun computeNavTabProximity(lensPos: Float, tabIndex: Int): Float {
    if (!lensPos.isFinite()) return 0f
    val linear = (1f - abs(lensPos - tabIndex.toFloat())).coerceIn(0f, 1f)
    return linear * linear * (3f - 2f * linear)
}

internal fun computeNavLensScale(
    pos: Float,
    velocitySlotsPerSec: Float,
    maxSlot: Float,
    inflateScale: Float
): Pair<Float, Float> {
    if (!pos.isFinite() || !velocitySlotsPerSec.isFinite() || !inflateScale.isFinite()) {
        return 1f to 1f
    }
    val clampedMax = maxSlot.coerceAtLeast(0f)
    val fractional = (pos - floor(pos)).coerceIn(0f, 1f)
    val arcStretch = sin(fractional * PI.toFloat())
    val velStretch = (abs(velocitySlotsPerSec) / 13f).coerceIn(0f, 1f)
    val edgeStretch = when {
        pos < 0f -> (-pos * 0.50f).coerceIn(0f, 0.16f)
        pos > clampedMax -> ((pos - clampedMax) * 0.50f).coerceIn(0f, 0.16f)
        else -> 0f
    }
    val combinedStretch = (arcStretch * 0.08f + velStretch * 0.11f + edgeStretch).coerceIn(0f, 0.20f)
    val sx = ((1f + combinedStretch) * inflateScale).coerceIn(0.85f, 1.32f)
    val sy = ((1f - combinedStretch * 0.20f) * inflateScale).coerceIn(0.85f, 1.24f)
    return sx to sy
}

internal fun computeNavDockEdgeZoom(
    lensPos: Float,
    maxSlot: Float,
    externalEdgeOverscroll: Float = 0f
): NavDockEdgeZoom {
    val safePos = if (lensPos.isFinite()) lensPos else 0f
    val safeMax = if (maxSlot.isFinite()) maxSlot.coerceAtLeast(0f) else 0f
    val safeExt = if (externalEdgeOverscroll.isFinite()) externalEdgeOverscroll.coerceIn(-1f, 1f) else 0f

    val lensEdgeSigned = when {
        safePos < 0f -> (safePos / 0.32f).coerceIn(-1f, 0f)
        safePos > safeMax -> ((safePos - safeMax) / 0.32f).coerceIn(0f, 1f)
        else -> 0f
    }
    val combinedSigned = (lensEdgeSigned + safeExt * 0.72f).coerceIn(-1f, 1f)
    val absEdge = abs(combinedSigned)
    if (absEdge < 0.002f) {
        return NavDockEdgeZoom(
            pivotFractionX = 0.5f,
            scaleX = 1f,
            scaleY = 1f,
            shiftFraction = 0f,
            leftEdgeIntensity = 0f,
            rightEdgeIntensity = 0f
        )
    }
    val eased = absEdge * (2f - absEdge)
    return NavDockEdgeZoom(
        pivotFractionX = if (combinedSigned < 0f) 1f else 0f,
        scaleX = 1f + eased * 0.048f,
        scaleY = 1f + eased * 0.028f,
        shiftFraction = combinedSigned * eased,
        leftEdgeIntensity = if (combinedSigned < 0f) eased else 0f,
        rightEdgeIntensity = if (combinedSigned > 0f) eased else 0f
    )
}

/**
 * Maps a horizontal pointer coordinate within the navigation pill track to a clamped
 * continuous slot in [0f, itemCount - 1].
 */
internal fun computeNavDragSlotFromPointerX(
    pointerXPx: Float,
    trackWidthPx: Float,
    itemCount: Int,
    isRtl: Boolean = false
): Float {
    if (!pointerXPx.isFinite() || !trackWidthPx.isFinite() || trackWidthPx <= 0f || itemCount <= 1) {
        return 0f
    }
    val orientedX = if (isRtl) (trackWidthPx - pointerXPx) else pointerXPx
    val slotWidthPx = trackWidthPx / itemCount.toFloat()
    val rawSlot = (orientedX / slotWidthPx) - 0.5f
    return rawSlot.coerceIn(0f, (itemCount - 1).toFloat())
}

/**
 * Settles a bottom navigation horizontal drag gesture onto the nearest valid destination index,
 * factoring in fling velocity for responsive quick left/right swipes and clamping to [0, itemCount - 1].
 */
internal fun resolveNavDragSettleIndex(
    currentSlot: Float,
    velocityXSlotsPerSec: Float,
    itemCount: Int,
    startIndex: Int
): Int {
    if (itemCount <= 1) return 0
    val maxIdx = itemCount - 1
    val safeSlot = if (currentSlot.isFinite()) currentSlot.coerceIn(0f, maxIdx.toFloat()) else 0f
    val safeVel = if (velocityXSlotsPerSec.isFinite()) velocityXSlotsPerSec else 0f
    val safeStart = startIndex.coerceIn(0, maxIdx)

    if (abs(safeVel) >= 2.2f) {
        val projected = (safeSlot + (safeVel * 0.14f).coerceIn(-0.92f, 0.92f))
            .roundToInt()
            .coerceIn(0, maxIdx)
        if (projected == safeStart && abs(safeSlot - safeStart.toFloat()) < 0.5f) {
            return if (safeVel > 0f) (safeStart + 1).coerceAtMost(maxIdx) else (safeStart - 1).coerceAtLeast(0)
        }
        return projected
    }
    return safeSlot.roundToInt().coerceIn(0, maxIdx)
}

/** True ellipse for the selection lens (Mornye-style oval, not a stadium). */
private val NavLensOvalShape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) })
}

@Immutable
data class ObsidianNavItem(
    val tab: AppTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

/**
 * Clean Material 3 Floating Navigation Bar with tonal pill active indicator,
 * one-finger horizontal drag & quick-swipe destination selection, and dedicated Search button.
 */
@Composable
fun ObsidianSlidingBottomNavBar(
    items: List<ObsidianNavItem>,
    pagerState: PagerState,
    activeIndex: Int,
    appColors: AppThemePalette,
    onSelectTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
    pagerTabCount: Int = items.size,
    pagerEdgeOverscrollProvider: () -> Float = { 0f },
    isSearchActive: Boolean = false,
    onOpenSearch: (() -> Unit)? = null,
    dockCollapseProgressProvider: (() -> Float)? = null,
    isDockCollapsed: Boolean = false,
    isPlayerOpen: Boolean = false
) {
    if (items.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = isObsidianReducedMotion()
    val scope = rememberCoroutineScope()
    val clampedActive = activeIndex.coerceIn(0, items.lastIndex)
    val fallbackDockCollapseState = animateFloatAsState(
        targetValue = if (isDockCollapsed) 1f else 0f,
        animationSpec = when {
            isReducedMotion -> snap()
            // Critical damping: no overshoot past the dock row or negative alpha.
            isDockCollapsed -> ObsidianMotion.Navigation.DockCollapseSpring
            else -> ObsidianMotion.Navigation.DockRevealSpring
        },
        label = "nav_dock_collapse"
    )

    var isDraggingBar by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val dragSlotState = remember { mutableFloatStateOf(clampedActive.toFloat()) }
    var isPagerUserDragging by remember { mutableStateOf(false) }
    val indicatorSlotAnim = remember { Animatable(clampedActive.toFloat()) }
    // Liquid settle: dock pops 3% on tab change, springs back to rest.
    val dockPopAnim = remember { Animatable(1f) }
    LaunchedEffect(clampedActive) {
        if (!isReducedMotion) {
            dockPopAnim.snapTo(1.03f)
            dockPopAnim.animateTo(1f, animationSpec = ObsidianMotion.Navigation.DockRevealSpring)
        }
    }

    val latestItems by rememberUpdatedState(items)
    val latestClampedActive by rememberUpdatedState(clampedActive)
    val latestOnSelectTab by rememberUpdatedState(onSelectTab)
    val latestOnOpenSearch by rememberUpdatedState(onOpenSearch)

    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                isPagerUserDragging = true
            }
        }
    }

    LaunchedEffect(pagerState.isScrollInProgress, isPagerUserDragging, items.size) {
        if (!pagerState.isScrollInProgress && isPagerUserDragging) {
            val settled = pagerState.currentPage.coerceIn(0, (items.size - 1).coerceAtLeast(0)).toFloat()
            indicatorSlotAnim.snapTo(settled)
            isPagerUserDragging = false
        }
    }

    LaunchedEffect(clampedActive, isDraggingBar, isReducedMotion, isSearchActive, onOpenSearch) {
        if (!isDraggingBar) {
            val target = if (isSearchActive && onOpenSearch != null) items.size.toFloat() else clampedActive.toFloat()
            if (abs(indicatorSlotAnim.value - target) > 0.001f) {
                if (isReducedMotion) {
                    indicatorSlotAnim.snapTo(target)
                } else {
                    indicatorSlotAnim.animateTo(
                        targetValue = target,
                        animationSpec = ObsidianMotion.Navigation.LensSpring
                    )
                }
            }
        }
    }

    val hoveredDragIndex by remember(items.size) {
        derivedStateOf {
            if (isDraggingBar) {
                dragSlotState.floatValue.roundToInt().coerceIn(0, (items.size - 1).coerceAtLeast(0))
            } else {
                -1
            }
        }
    }

    LaunchedEffect(hoveredDragIndex, isDraggingBar) {
        if (isDraggingBar && hoveredDragIndex >= 0) {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
        }
    }

    // iOS ultra-thin material: a low-alpha neutral tint (white in dark, black in
    // light) so scrolling page content glows through the frost — no theme/accent
    // tint anywhere. Opaque palette surface only when liquid glass is off.
    // Brushes are remembered (drawBehind runs per frame; allocating gradients
    // there would churn on every scroll/animation frame).
    val glassIntensity = LocalGlassIntensity.current
    val glassOn = glassIntensity > 0f
    val dockColor = remember(colorScheme.surfaceContainerHigh, colorScheme.onSurface, glassIntensity) {
        if (glassOn) colorScheme.onSurface.copy(alpha = glassAlphaFor(0.06f, glassIntensity))
        else colorScheme.surfaceContainerHigh
    }
    // Selection lens gradient: bright catch at the top, refracting glow at the base.
    val pillLensBrush = remember(colorScheme.onSurface, glassIntensity) {
        Brush.verticalGradient(
            0f to colorScheme.onSurface.copy(alpha = glassAlphaFor(0.12f, glassIntensity)),
            0.5f to colorScheme.onSurface.copy(alpha = glassAlphaFor(0.06f, glassIntensity)),
            1f to colorScheme.onSurface.copy(alpha = glassAlphaFor(0.09f, glassIntensity))
        )
    }
    val activePillBg = remember(colorScheme.surfaceContainerHigh, colorScheme.onSurface, glassIntensity) {
        if (glassOn) colorScheme.onSurface.copy(alpha = glassAlphaFor(0.40f, glassIntensity))
        else lerp(colorScheme.surfaceContainerHigh, colorScheme.onSurface, 0.12f)
    }
    val dockSheen = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.34f),
            0.45f to Color.White.copy(alpha = 0.10f),
            1f to Color.Black.copy(alpha = 0.07f)
        )
    }
    // Milky bright frost like the reference bar: lightens whatever sits
    // behind the capsule (also the pre-capture fallback fill).
    val milkyBrush = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.30f),
            1f to Color.White.copy(alpha = 0.16f)
        )
    }
    val pillSheen = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.22f),
            0.55f to Color.Transparent
        )
    }
    val searchGlassFill = remember(colorScheme.surfaceContainerHigh, colorScheme.onSurface, glassIntensity) {
        if (glassOn) colorScheme.onSurface.copy(alpha = glassAlphaFor(0.10f, glassIntensity))
        else colorScheme.surfaceContainerHigh
    }
    val searchActiveFill = remember(colorScheme.surfaceContainerHigh, colorScheme.onSurface, glassIntensity) {
        if (glassOn) colorScheme.onSurface.copy(alpha = glassAlphaFor(0.18f, glassIntensity))
        else lerp(colorScheme.surfaceContainerHigh, colorScheme.onSurface, 0.12f)
    }

    // Backdrop capture: PixelCopy of the EXACT rect beneath the bar so
    // the lens refracts what's actually behind it (the old shifted strip
    // above the dock put miniplayer/list text inside the lens). The bar
    // hides for ~2 frames per capture; captures fire on settle (first
    // capture, scroll end, page change) plus throttled mid-transition
    // refreshes while the pager scrolls, so the frost tracks tab swipes
    // without strobing on a fast loop.
    val backdropWindow = (LocalContext.current as? Activity)?.window
    val backdropImageState = remember { mutableStateOf<ImageBitmap?>(null) }
    // Sharp (unblurred) capture for lens/orb magnification: the reference
    // lens shows crisp magnified content, not frost-blurred pixels.
    val sharpBackdropImageState = remember { mutableStateOf<ImageBitmap?>(null) }
    val combinedBackdropState = remember {
        derivedStateOf { sharpBackdropImageState.value ?: backdropImageState.value }
    }
    var backdropDockFraction by remember { mutableFloatStateOf(1f) }
    var backdropBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pooledCaptureBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var sharpBackdropBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var captureHidden by remember { mutableStateOf(false) }
    var dockWindowRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    val backdropAlpha = remember { Animatable(0f) }

    DisposableEffect(Unit) {
        onDispose {
            backdropBitmap?.recycle()
            backdropBitmap = null
            backdropImageState.value = null
            pooledCaptureBitmap?.recycle()
            pooledCaptureBitmap = null
            sharpBackdropBitmap?.recycle()
            sharpBackdropBitmap = null
            sharpBackdropImageState.value = null
        }
    }

    var backdropFadePlayed by remember { mutableStateOf(false) }
    LaunchedEffect(backdropImageState.value) {
        if (backdropImageState.value != null) {
            if (isReducedMotion || backdropFadePlayed) {
                backdropAlpha.snapTo(1f)
            } else {
                backdropAlpha.snapTo(0f)
                backdropAlpha.animateTo(1f, animationSpec = tween(durationMillis = 240))
                backdropFadePlayed = true
            }
        }
    }

    val backdropLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(glassOn, backdropWindow, pagerState.settledPage, isPlayerOpen) {
        if (!glassOn || backdropWindow == null || Build.VERSION.SDK_INT < 26 || isPlayerOpen) return@LaunchedEffect
        // STARTED-gated: no PixelCopy churn while the app is backgrounded.
        backdropLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        kotlinx.coroutines.delay(150)
        var captureCount = 0
        var lastCapturedPage = -1
        var wasScrolling = false
        var lastCaptureMs = 0L
        while (true) {
            // Any movement counts: pager swipes AND in-page list scrolls.
            // (Previously only pager scrolls triggered captures, so the
            // frost froze while content scrolled behind the bar.)
            val scrolling = pagerState.isScrollInProgress ||
                DevicePerformanceManager.isListScrollingActive
            val scrollJustEnded = wasScrolling && !scrolling
            wasScrolling = scrolling
            val dockRect = dockWindowRect
            // Settle-triggered captures plus a throttled mid-scroll refresh
            // so the frost tracks content moving behind the bar instead of
            // freezing. POTATO captures on settle only (no mid-scroll loop);
            // LOW uses a longer mid-scroll cadence and a smaller slice.
            val perfTier = DevicePerformanceManager.currentBudget.tier
            val isPotatoTier = perfTier == DevicePerformanceTier.POTATO
            val midScrollIntervalMs = when (perfTier) {
                DevicePerformanceTier.POTATO -> Long.MAX_VALUE
                DevicePerformanceTier.LOW -> 350L
                else -> 220L
            }
            val nowMs = System.currentTimeMillis()
            val shouldCapture = captureCount < 1 || scrollJustEnded ||
                pagerState.settledPage != lastCapturedPage ||
                (scrolling && nowMs - lastCaptureMs >= midScrollIntervalMs)
            if (shouldCapture && !isPlayerOpen && dockRect != null && dockRect.width() > 0 && dockRect.height() > 0) {
                val collapseNow = dockCollapseProgressProvider?.invoke() ?: fallbackDockCollapseState.value
                if (!collapseNow.isFinite() || collapseNow <= 0.5f) {
                    val unionRight = dockRect.right
                    val captureRect = android.graphics.Rect(dockRect.left, dockRect.top, unionRight, dockRect.bottom)
                    captureHidden = true
                    try {
                        // Let ~2 dock-less frames present so PixelCopy reads
                        // the page beneath the bar, then restore at once.
                        withFrameNanos { }
                        withFrameNanos { }
                        val captured = withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine<Bitmap?> { cont ->
                                // Pooled destination: PixelCopy needs a full-res bitmap
                                // (~900KB); re-allocating per capture churned GC.
                                val existing = pooledCaptureBitmap
                                val dest = if (existing != null &&
                                    existing.width == captureRect.width() &&
                                    existing.height == captureRect.height() &&
                                    !existing.isRecycled
                                ) {
                                    existing
                                } else {
                                    existing?.recycle()
                                    Bitmap.createBitmap(captureRect.width(), captureRect.height(), Bitmap.Config.ARGB_8888)
                                        .also { pooledCaptureBitmap = it }
                                }
                                PixelCopy.request(
                                    backdropWindow, captureRect, dest,
                                    { result ->
                                        if (result == PixelCopy.SUCCESS) {
                                            if (cont.isActive) cont.resume(dest)
                                        } else {
                                            if (cont.isActive) cont.resume(null)
                                        }
                                    },
                                    Handler(Looper.getMainLooper())
                                )
                            }
                        }
                        if (captured != null) {
                            captureCount++
                            lastCaptureMs = System.currentTimeMillis()
                            lastCapturedPage = pagerState.settledPage
                            backdropDockFraction = dockRect.width().toFloat() / captureRect.width().coerceAtLeast(1)
                            val blurred = withContext(Dispatchers.Default) { downscaleAndBlurBackdrop(captured) }
                            val sharp = withContext(Dispatchers.Default) {
                                downscaleSharpBackdrop(
                                    captured,
                                    targetW = if (perfTier == DevicePerformanceTier.POTATO ||
                                        perfTier == DevicePerformanceTier.LOW
                                    ) 288 else 512
                                )
                            }
                            // captured is the pooled bitmap — retained for reuse.
                            val previous = backdropBitmap
                            backdropBitmap = blurred
                            backdropImageState.value = blurred?.asImageBitmap()
                            val prevSharp = sharpBackdropBitmap
                            sharpBackdropBitmap = sharp
                            sharpBackdropImageState.value = sharp?.asImageBitmap()
                            if (prevSharp != null && prevSharp !== sharp) {
                                scope.launch {
                                    kotlinx.coroutines.delay(96)
                                    runCatching { prevSharp.recycle() }
                                }
                            }
                            if (previous != null && previous !== blurred) {
                                scope.launch {
                                    kotlinx.coroutines.delay(96)
                                    runCatching { previous.recycle() }
                                }
                            }
                        }
                    } finally {
                        captureHidden = false
                    }
                }
            }
            kotlinx.coroutines.delay(if (scrolling) 100L else 300L)
        }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Primary Material 3 Navigation Pill Container with one-finger horizontal drag support
        Surface(
            shape = CircleShape,
            color = dockColor,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = Modifier
                .weight(1f)
                .height(64.dp)
                .graphicsLayer {
                    val raw = dockCollapseProgressProvider?.invoke() ?: fallbackDockCollapseState.value
                    val progress = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
                    translationY = progress * (size.height + 12.dp.toPx())
                    alpha = (1f - progress) * if (captureHidden) 0f else 1f
                    // Dock edge zoom: the capsule leans/scales as the lens
                    // rubber-bands past either end (pager edge overscroll feeds in too).
                    val lensPos = if (isDraggingBar) dragSlotState.floatValue else indicatorSlotAnim.value
                    val zoom = computeNavDockEdgeZoom(
                        lensPos = lensPos,
                        maxSlot = (items.size - 1).toFloat().coerceAtLeast(0f),
                        externalEdgeOverscroll = pagerEdgeOverscrollProvider()
                    )
                    if (zoom.scaleX != 1f || zoom.scaleY != 1f || zoom.shiftFraction != 0f) {
                        transformOrigin = TransformOrigin(zoom.pivotFractionX, 0.5f)
                        scaleX = zoom.scaleX
                        scaleY = zoom.scaleY
                        translationX = zoom.shiftFraction * size.width * 0.03f
                    }
                    scaleX *= dockPopAnim.value
                    scaleY *= dockPopAnim.value
                }
                .testTag("nav_dock_container")
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    dockWindowRect = android.graphics.Rect(
                        b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()
                    )
                }
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        // Rim + base-shade brushes cached per size — the dock
                        // redraws during collapse/fade animations; rebuilding
                        // gradients per draw would churn allocations.
                        val rimBrush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.85f),
                                Color.White.copy(alpha = 0.40f),
                                Color.White.copy(alpha = 0.18f)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        )
                        val shadeBrush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.10f)),
                            startY = size.height * 0.55f,
                            endY = size.height
                        )
                        val corner = CornerRadius(size.height / 2f, size.height / 2f)
                        val specularColor = Color.White.copy(alpha = 0.30f)
                        val leftGlowBrush = Brush.horizontalGradient(
                            colors = listOf(Color.White.copy(alpha = 0.35f), Color.Transparent),
                            startX = 0f,
                            endX = size.width * 0.18f
                        )
                        val rightGlowBrush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.35f)),
                            startX = size.width * 0.82f,
                            endX = size.width
                        )
                        onDrawBehind {
                            val backdrop = backdropImageState.value
                            if (glassOn && backdrop != null) {
                                val dockSliceW = (backdrop.width * backdropDockFraction).roundToInt().coerceIn(1, backdrop.width)
                                drawImage(
                                    image = backdrop,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(dockSliceW, backdrop.height),
                                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                                    alpha = backdropAlpha.value
                                )
                            }
                            // Glass sheen + specular top edge: the 1px light catch
                            // along the rim is what makes frosted material read as glass.
                            if (glassOn && backdrop == null) {
                                drawRect(brush = milkyBrush)
                            }
                            drawRect(brush = dockSheen)
                            drawRoundRect(brush = shadeBrush, cornerRadius = corner)
                            drawLine(
                                color = specularColor,
                                start = Offset(0f, 0.75.dp.toPx()),
                                end = Offset(size.width, 0.75.dp.toPx()),
                                strokeWidth = 1.dp.toPx()
                            )
                            // Rim light around the whole capsule (brightest top-left).
                            drawRoundRect(
                                brush = rimBrush,
                                cornerRadius = corner,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            // Inner rim line: glass thickness at the edge.
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.12f),
                                topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                                size = Size(size.width - 3.dp.toPx(), size.height - 3.dp.toPx()),
                                cornerRadius = CornerRadius((size.height - 3.dp.toPx()) / 2f, (size.height - 3.dp.toPx()) / 2f),
                                style = Stroke(width = 0.75.dp.toPx())
                            )
                            // Edge glow intensifies as the lens presses each end.
                            val edgeZoom = computeNavDockEdgeZoom(
                                lensPos = if (isDraggingBar) dragSlotState.floatValue else indicatorSlotAnim.value,
                                maxSlot = (items.size - 1).toFloat().coerceAtLeast(0f),
                                externalEdgeOverscroll = pagerEdgeOverscrollProvider()
                            )
                            if (edgeZoom.leftEdgeIntensity > 0.001f) {
                                drawRect(brush = leftGlowBrush, alpha = edgeZoom.leftEdgeIntensity)
                            }
                            if (edgeZoom.rightEdgeIntensity > 0.001f) {
                                drawRect(brush = rightGlowBrush, alpha = edgeZoom.rightEdgeIntensity)
                            }
                        }
                    }
                    .padding(horizontal = 5.dp, vertical = 5.dp)
            ) {
                val slotCount = items.size.coerceAtLeast(1) + if (onOpenSearch != null) 1 else 0
                val slotWidthDp = maxWidth / slotCount
                val trackWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val slotWidthPx = with(density) { slotWidthDp.toPx() }.coerceAtLeast(1f)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(slotCount, trackWidthPx, slotWidthPx, isRtl) {
                            if (slotCount <= 1) return@pointerInput
                            val touchSlop = viewConfiguration.touchSlop
                            val horizontalSlop = (touchSlop * 0.75f).coerceAtLeast(6f)

                            awaitEachGesture {
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial
                                )
                                val startX = down.position.x
                                var totalDx = 0f
                                var totalDy = 0f
                                var dragOriginSlot = 0f
                                var horizontalLocked = false
                                var interrupted = false
                                var activePointerId = down.id
                                val startSlotIndex = latestClampedActive
                                val velocityTracker = VelocityTracker()
                                velocityTracker.addPosition(down.uptimeMillis, down.position)

                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == activePointerId }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        activePointerId = change.id

                                        // Cancel gracefully if a second pointer disrupts single-finger drag
                                        val pressedCount = event.changes.count { it.pressed }
                                        if (horizontalLocked && pressedCount > 1) {
                                            interrupted = true
                                            break
                                        }

                                        velocityTracker.addPosition(change.uptimeMillis, change.position)

                                        if (!change.pressed) {
                                            if (horizontalLocked) {
                                                change.consume()
                                            }
                                            break
                                        }

                                        if (change.isConsumed && !horizontalLocked) {
                                            interrupted = true
                                            break
                                        }

                                        val delta = change.positionChange()
                                        totalDx += delta.x
                                        totalDy += delta.y

                                        if (!horizontalLocked) {
                                            val absX = abs(totalDx)
                                            val absY = abs(totalDy)
                                            if (absY > touchSlop && absY >= absX) {
                                                // Vertical gesture (e.g. scrolling/sheet drag) wins cleanly
                                                break
                                            }
                                            if (absX > horizontalSlop && absX > absY * 1.25f) {
                                                settleJob?.cancel()
                                                horizontalLocked = true
                                                isDraggingBar = true
                                                // Delta-based dragging: the lens continues from its
                                                // current animated position and follows finger
                                                // movement 1:1 — grabbing anywhere never teleports
                                                // it (the old absolute mapping jumped on every grab).
                                                dragOriginSlot = indicatorSlotAnim.value.coerceIn(
                                                    0f, (slotCount - 1).toFloat().coerceAtLeast(0f)
                                                )
                                                dragSlotState.floatValue = dragOriginSlot
                                                change.consume()
                                            }
                                        } else {
                                            change.consume()
                                            // Pixel-delta dragging: totalDx is cumulative px
                                            // since touch-down (unclamped), so the lens follows
                                            // across the whole bar instead of stalling where
                                            // the clamped slot mapping saturates.
                                            val deltaSlots = (if (isRtl) -totalDx else totalDx) / slotWidthPx.coerceAtLeast(1f)
                                            dragSlotState.floatValue = computeNavRubberBandSlot(
                                                dragOriginSlot + deltaSlots,
                                                (slotCount - 1).toFloat().coerceAtLeast(0f)
                                            )
                                        }
                                    }
                                } finally {
                                    if (horizontalLocked) {
                                        val currentSlot = dragSlotState.floatValue
                                        val rawVelX = velocityTracker.calculateVelocity().x
                                        val orientedVelX = if (isRtl) -rawVelX else rawVelX
                                        val safeSlotWidth = slotWidthPx.coerceAtLeast(1f)
                                        val velSlotsPerSec = if (interrupted) 0f else (orientedVelX / safeSlotWidth)
                                        val targetIdx = resolveNavDragSettleIndex(
                                            currentSlot = currentSlot,
                                            velocityXSlotsPerSec = velSlotsPerSec,
                                            itemCount = slotCount,
                                            startIndex = startSlotIndex
                                        )
                                        isDraggingBar = false
                                        settleJob?.cancel()
                                        settleJob = scope.launch {
                                            indicatorSlotAnim.snapTo(currentSlot)
                                            val targetItem = latestItems.getOrNull(targetIdx)
                                            if (targetItem != null) {
                                                latestOnSelectTab(targetItem.tab)
                                            } else if (targetIdx == latestItems.size) {
                                                latestOnOpenSearch?.invoke()
                                            }
                                            if (targetIdx == latestClampedActive) {
                                                indicatorSlotAnim.animateTo(
                                                    targetValue = targetIdx.toFloat(),
                                                    animationSpec = if (isReducedMotion) snap() else ObsidianMotion.Navigation.LensSpring
                                                )
                                            }
                                        }
                                    } else {
                                        isDraggingBar = false
                                    }
                                }
                            }
                        }
                ) {
                    // Smooth Material 3 active tonal indicator pill (GPU-only translationX)
                    if (true) { // lens always present: tabs + integrated search segment
                        Box(
                            modifier = Modifier
                                .width(slotWidthDp)
                                .fillMaxHeight()
                                .graphicsLayer {
                                    val maxSlot = (slotCount - 1).toFloat().coerceAtLeast(0f)
                                    val slot = when {
                                        isDraggingBar -> dragSlotState.floatValue
                                        // Follow the pager during BOTH user swipes and
                                        // programmatic tab-tap scrolls so the lens and
                                        // page arrive together (no spring desync).
                                        ((isPagerUserDragging || pagerState.targetPage == latestClampedActive) &&
                                            pagerState.isScrollInProgress) ->
                                            (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, maxSlot)
                                        else -> indicatorSlotAnim.value.coerceIn(0f, maxSlot)
                                    }
                                    translationX = slot.coerceIn(0f, maxSlot) * slotWidthPx
                                    // Lens pop-out: the selection capsule slightly
                                    // overflows its slot and stretches mid-drag.
                                    val lens = computeNavLensScale(slot.coerceIn(0f, maxSlot), 0f, maxSlot, 1f)
                                    // Liquid width morph (reference behavior): the lens
                                    // stretches wide toward its target mid-flight —
                                    // distance-driven, settling round on arrival —
                                    // plus a velocity contribution.
                                    // Morph target mirrors the slot source: during a
                                    // pager flight it is the pager's targetPage (stable
                                    // for the whole flight), so distance decays smoothly
                                    // to zero — keying off clampedActive popped the
                                    // width in one frame when it flipped at settle.
                                    // During pager scrolls the pill stays normal slot
                                    // size (target == current slot): the wide morph
                                    // read as "too long" while swiping pages. Stretch
                                    // now applies only to bar drags and tap flights
                                    // driven by the indicator anim.
                                    val morphTarget = when {
                                        isDraggingBar -> clampedActive.toFloat()
                                        ((isPagerUserDragging || pagerState.targetPage == latestClampedActive) &&
                                            pagerState.isScrollInProgress) -> slot
                                        else -> clampedActive.toFloat()
                                    }
                                    val morphDist = kotlin.math.abs(morphTarget - slot)
                                    val velStretch = (kotlin.math.abs(indicatorSlotAnim.velocity) * 0.012f).coerceIn(0f, 0.18f)
                                    val widthMorph = 1f + (morphDist * 0.38f).coerceIn(0f, 0.45f) + velStretch * 0.5f
                                    scaleX = lens.first * 1.42f * widthMorph
                                    // Lens floats inset (slot height ~84% of capsule):
                                    // it no longer overflows into the rim; a wide
                                    // morph squashes height slightly, like the
                                    // reference bubble mid-travel.
                                    scaleY = lens.second * 0.92f * (1f - (widthMorph - 1f) * 0.07f) * (1f - velStretch * 0.3f)
                                    shape = NavLensOvalShape
                                    clip = true
                                }
                                .then(if (glassOn) Modifier.background(pillLensBrush) else Modifier.background(activePillBg))
                                .drawWithCache {
                                    // Rim gradient cached per size — the lens redraws
                                    // every drag/animation frame; rebuilding the
                                    // brush each draw would churn allocations.
                                    val rimBrush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.White.copy(alpha = 0.82f),
                                            Color.White.copy(alpha = 0.38f),
                                            Color.White.copy(alpha = 0.20f)
                                        ),
                                        start = Offset(0f, 0f),
                                        end = Offset(size.width, size.height)
                                    )
                                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                                    val ovalPath = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
                                    val ovalInsetPath = Path().apply {
                                        addOval(Rect(1.dp.toPx(), 1.dp.toPx(), size.width - 1.dp.toPx(), size.height - 1.dp.toPx()))
                                    }
                                    val ovalInset2Path = Path().apply {
                                        addOval(Rect(2.dp.toPx(), 2.dp.toPx(), size.width - 2.dp.toPx(), size.height - 2.dp.toPx()))
                                    }
                                    // Barrel profile weights for the magnification slices:
                                    // center strips magnify more (lens bulge), edges less.
                                    val stripCount = 12
                                    val stripWeights = FloatArray(stripCount) { strip ->
                                        val cy = (strip + 0.5f) / stripCount
                                        val d = 2f * cy - 1f
                                        1f / (0.82f + 0.30f * (1f - d * d))
                                    }
                                    val stripWeightSum = stripWeights.sum()
                                    val shadeBrush = Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.10f)),
                                        startY = size.height * 0.55f,
                                        endY = size.height
                                    )
                                    val lensBottomShadeBrush = Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.22f)),
                                        startY = size.height * 0.6f,
                                        endY = size.height
                                    )
                                    val highlightBrush = Brush.radialGradient(
                                        colors = listOf(Color.White.copy(alpha = 0.20f), Color.Transparent),
                                        radius = 46.dp.toPx()
                                    )
                                    onDrawBehind {
                                        val backdrop = sharpBackdropImageState.value ?: backdropImageState.value
                                        if (glassOn && backdrop != null) {
                                            // Lens refraction: draw this slot's slice of the
                                            // backdrop magnified ~1.15x, clipped by the lens.
                                            val slotNow = when {
                                                isDraggingBar -> dragSlotState.floatValue
                                                ((isPagerUserDragging || pagerState.targetPage == latestClampedActive) &&
                                                    pagerState.isScrollInProgress) ->
                                                    pagerState.currentPage + pagerState.currentPageOffsetFraction
                                                else -> indicatorSlotAnim.value
                                            }
                                            val slotsF = slotCount.toFloat()
                                            val dockSliceW = (backdrop.width * backdropDockFraction).roundToInt().coerceIn(1, backdrop.width)
                                            val srcW = (dockSliceW / slotsF).roundToInt().coerceAtLeast(1)
                                            val srcX = ((slotNow.coerceIn(0f, slotsF) / slotsF) * dockSliceW).roundToInt().coerceIn(0, (dockSliceW - srcW).coerceAtLeast(0))
                                            // Barrel-distorted magnification: 12 horizontal
                                            // strips, center magnified most (lens bulge).
                                            val dstTotalH = size.height * 1.48f
                                            var srcYFloat = 0f
                                            var dstYFloat = -(dstTotalH - size.height) / 2f
                                            for (strip in 0 until stripCount) {
                                                val cy = (strip + 0.5f) / stripCount
                                                val d = 2f * cy - 1f
                                                val profile = 0.82f + 0.30f * (1f - d * d)
                                                val stripDstW = size.width * 1.55f * profile / 1.12f
                                                val stripDstH = dstTotalH / stripCount
                                                val stripSrcH = backdrop.height.toFloat() * (stripWeights[strip] / stripWeightSum)
                                                drawImage(
                                                    image = backdrop,
                                                    srcOffset = IntOffset(srcX, srcYFloat.roundToInt()),
                                                    srcSize = IntSize(srcW, stripSrcH.roundToInt().coerceAtLeast(1)),
                                                    dstOffset = IntOffset(
                                                        (-(stripDstW - size.width) / 2f).roundToInt(),
                                                        dstYFloat.roundToInt()
                                                    ),
                                                    dstSize = IntSize(
                                                        stripDstW.roundToInt(),
                                                        (stripDstH + 1f).roundToInt()
                                                    ),
                                                    alpha = backdropAlpha.value
                                                )
                                                srcYFloat += stripSrcH
                                                dstYFloat += stripDstH
                                            }
                                        }
                                        drawRect(brush = pillSheen)
                                        // Fixed light source in dock space: the highlight
                                        // stays put while the lens slides through it.
                                        val heroSlotNow = when {
                                            isDraggingBar -> dragSlotState.floatValue
                                            ((isPagerUserDragging || pagerState.targetPage == latestClampedActive) &&
                                                pagerState.isScrollInProgress) ->
                                                pagerState.currentPage + pagerState.currentPageOffsetFraction
                                            else -> indicatorSlotAnim.value
                                        }
                                        val lightX = size.width * (items.size.coerceAtLeast(1) * 0.32f - heroSlotNow)
                                        drawCircle(
                                            brush = highlightBrush,
                                            radius = 46.dp.toPx(),
                                            center = Offset(lightX, 0f)
                                        )
                                        drawPath(path = ovalPath, brush = shadeBrush)
                                        // Inner top highlight: the lens's upper edge
                                        // catches light from inside the glass.
                                        drawLine(
                                            color = Color.White.copy(alpha = 0.32f),
                                            start = Offset(size.width * 0.22f, 1.25.dp.toPx()),
                                            end = Offset(size.width * 0.78f, 1.25.dp.toPx()),
                                            strokeWidth = 1.dp.toPx(),
                                            cap = StrokeCap.Round
                                        )
                                        drawPath(
                                            path = ovalPath,
                                            brush = rimBrush,
                                            style = Stroke(width = 1.25.dp.toPx())
                                        )
                                        // Dark bottom rim: the lens's lower edge drops
                                        // a shadow line onto the capsule (reference).
                                        drawPath(
                                            path = ovalPath,
                                            brush = lensBottomShadeBrush,
                                            style = Stroke(width = 1.dp.toPx())
                                        )
                                        // Chromatic fringe: offset cyan/magenta edge
                                        // strokes fake lens dispersion at the rim.
                                        drawPath(
                                            path = ovalInsetPath,
                                            color = Color.Cyan.copy(alpha = 0.10f),
                                            style = Stroke(width = 0.75.dp.toPx())
                                        )
                                        drawPath(
                                            path = ovalInset2Path,
                                            color = Color.Magenta.copy(alpha = 0.08f),
                                            style = Stroke(width = 0.75.dp.toPx())
                                        )
                                    }
                                }
                                .testTag("nav_active_indicator")
                        )
                    }

                    val visualSelectedIndex = if (isDraggingBar && hoveredDragIndex >= 0) {
                        hoveredDragIndex
                    } else {
                        clampedActive
                    }

                    // Liquid glass has no ink ripple — taps read through
                    // the lens pop/pill motion instead.
                    val tabRipple = remember { ripple(bounded = true, color = Color.Transparent) }

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items.forEachIndexed { index, item ->
                            val isSelected = (!isSearchActive || isDraggingBar) && index == visualSelectedIndex
                            ObsidianNavTabItem(
                                item = item,
                                isSelected = isSelected,
                                selectedColor = appColors.primary,
                                unselectedColor = if (glassOn) Color.White.copy(alpha = 0.95f) else colorScheme.onSurface.copy(alpha = 0.88f),
                                isReducedMotion = isReducedMotion,
                                indication = tabRipple,
                                onSelectTab = onSelectTab,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )
                        }
                        // Search as the final dock segment (Mornye layout):
                        // the lens travels onto it while search is active.
                        if (onOpenSearch != null) {
                            ObsidianNavTabItem(
                                item = ObsidianNavItem(
                                    tab = items.first().tab,
                                    label = "Search",
                                    selectedIcon = Icons.Filled.Search,
                                    unselectedIcon = Icons.Filled.Search,
                                    testTag = "nav_search_orb"
                                ),
                                isSelected = isSearchActive,
                                selectedColor = appColors.primary,
                                unselectedColor = if (glassOn) Color.White.copy(alpha = 0.95f) else colorScheme.onSurface.copy(alpha = 0.88f),
                                isReducedMotion = isReducedMotion,
                                indication = tabRipple,
                                onSelectTab = { onOpenSearch.invoke() },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )
                        }
                    }
                }
            }
        }
        if (false) {
            ObsidianNavSearchOrb(
                isSearchActive = isSearchActive,
                activeBgColor = searchActiveFill,
                inactiveBgColor = searchGlassFill,
                activeTintColor = if (glassOn) Color(0xFF3FE3F5) else colorScheme.onSurface,
                inactiveTintColor = if (glassOn) Color.White.copy(alpha = 0.95f) else colorScheme.onSurface,
                activeBorder = BorderStroke(0.dp, Color.Transparent),
                inactiveBorder = BorderStroke(0.dp, Color.Transparent),
                isReducedMotion = isReducedMotion,
                onOpenSearch = onOpenSearch,
                backdropImageState = combinedBackdropState,
                backdropAlphaAnim = backdropAlpha,
                backdropSrcOffsetFraction = dockWindowRect?.let { r ->
                    val gapPx = with(density) { 10.dp.toPx() }
                    val orbWPx = with(density) { 64.dp.toPx() }
                    (r.width() + gapPx) / (r.width() + gapPx + orbWPx).coerceAtLeast(1f)
                } ?: 0f,
                backdropSrcWidthFraction = dockWindowRect?.let { r ->
                    val gapPx = with(density) { 10.dp.toPx() }
                    val orbWPx = with(density) { 64.dp.toPx() }
                    orbWPx / (r.width() + gapPx + orbWPx).coerceAtLeast(1f)
                } ?: 0f,
                hiddenForCapture = captureHidden
            )
        }
    }
}

@Composable
private fun ObsidianNavTabItem(
    item: ObsidianNavItem,
    isSelected: Boolean,
    selectedColor: Color,
    unselectedColor: Color,
    isReducedMotion: Boolean,
    indication: androidx.compose.foundation.Indication,
    onSelectTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val contentTintState = animateColorAsState(
        targetValue = if (isSelected) selectedColor else unselectedColor,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "m3_nav_tint_${item.testTag}"
    )
    val iconScaleState = animateFloatAsState(
        targetValue = if (isSelected) 1.07f else 1f,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringMicro,
        label = "m3_nav_scale_${item.testTag}"
    )
    val interactionSource = remember { MutableInteractionSource() }
    val handleClick = remember(haptic, onSelectTab, item.tab) {
        {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
            onSelectTab(item.tab)
        }
    }

    Column(
        modifier = modifier
            .graphicsLayer {
                shape = ObsidianShapes.Dp22
                clip = true
            }
            .semantics(mergeDescendants = true) {
                selected = isSelected
            }
            .clickable(
                interactionSource = interactionSource,
                indication = indication,
                role = Role.Tab,
                onClick = handleClick
            )
            .testTag(item.testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        ObsidianNavTabContentLeaf(
            item = item,
            isSelected = isSelected,
            contentTintState = contentTintState,
            iconScaleState = iconScaleState
        )
    }
}

@Composable
private fun ObsidianNavTabContentLeaf(
    item: ObsidianNavItem,
    isSelected: Boolean,
    contentTintState: State<Color>,
    iconScaleState: State<Float>
) {
    val contentTint = contentTintState.value
    Icon(
        imageVector = if (isSelected) item.selectedIcon else item.unselectedIcon,
        contentDescription = item.label,
        tint = contentTint,
        modifier = Modifier
            .size(25.dp)
            .graphicsLayer {
                val s = iconScaleState.value
                scaleX = s
                scaleY = s
            }
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
        text = item.label,
        color = contentTint,
        fontFamily = ObsidianTheme.bodyFont,
        fontSize = 11.sp,
        letterSpacing = 0.1.sp,
        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun ObsidianNavSearchOrb(
    isSearchActive: Boolean,
    activeBgColor: Color,
    inactiveBgColor: Color,
    activeTintColor: Color,
    inactiveTintColor: Color,
    activeBorder: BorderStroke,
    inactiveBorder: BorderStroke,
    isReducedMotion: Boolean,
    onOpenSearch: () -> Unit,
    backdropImageState: androidx.compose.runtime.State<ImageBitmap?>? = null,
    backdropAlphaAnim: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null,
    backdropSrcOffsetFraction: Float = 0f,
    backdropSrcWidthFraction: Float = 0f,
    hiddenForCapture: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val searchBg by animateColorAsState(
        targetValue = if (isSearchActive) activeBgColor else inactiveBgColor,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "m3_search_btn_bg"
    )
    val orbInteraction = remember { MutableInteractionSource() }
    val orbPressed by orbInteraction.collectIsPressedAsState()
    val orbScale by animateFloatAsState(
        targetValue = if (orbPressed) 0.92f else if (isSearchActive) 1.08f else 1f,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringMicro,
        label = "m3_search_btn_scale"
    )
    val searchTintState = animateColorAsState(
        targetValue = if (isSearchActive) activeTintColor else inactiveTintColor,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "m3_search_btn_tint"
    )
    val handleClick = remember(haptic, onOpenSearch) {
        {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
            onOpenSearch()
        }
    }

    Surface(
        onClick = handleClick,
        interactionSource = orbInteraction,
        shape = CircleShape,
        color = searchBg,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = if (isSearchActive) activeBorder else inactiveBorder,
        modifier = Modifier
            .size(64.dp)
            .graphicsLayer {
                scaleX = orbScale
                scaleY = orbScale
                alpha = if (hiddenForCapture) 0f else 1f
            }
            .testTag("nav_search_orb")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val bmp = backdropImageState?.value
                    val anim = backdropAlphaAnim
                    if (bmp != null && anim != null && backdropSrcWidthFraction > 0f) {
                        val srcX = (bmp.width * backdropSrcOffsetFraction).roundToInt().coerceIn(0, bmp.width)
                        val srcW = (bmp.width * backdropSrcWidthFraction).roundToInt().coerceIn(1, bmp.width - srcX)
                        val magnifiedW = size.width * 1.45f
                        val magnifiedH = size.height * 1.45f
                        drawImage(
                            image = bmp,
                            srcOffset = IntOffset(srcX, 0),
                            srcSize = IntSize(srcW, bmp.height),
                            dstOffset = IntOffset(
                                (-(magnifiedW - size.width) / 2f).roundToInt(),
                                (-(magnifiedH - size.height) / 2f).roundToInt()
                            ),
                            dstSize = IntSize(magnifiedW.roundToInt(), magnifiedH.roundToInt()),
                            alpha = anim.value
                        )
                    }
                    drawCircle(color = Color.White.copy(alpha = 0.16f))
                    // Rim light (matches dock): gradient circle stroke.
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.75f),
                                Color.White.copy(alpha = 0.35f),
                                Color.White.copy(alpha = 0.16f)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = if (isSearchActive) "Close search" else "Search music",
                tint = searchTintState.value,
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

/** Downscales a capture to frost width and box-blurs it (cheap at ~140px wide). */
private fun downscaleAndBlurBackdrop(source: Bitmap): Bitmap? {
    val targetW = 192
    val safeW = source.width.coerceAtLeast(1)
    val scale = targetW.toFloat() / safeW
    val targetH = (source.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
    val blurred = boxBlurBackdrop(scaled, radius = 2)
    if (blurred !== scaled) scaled.recycle()
    return blurred
}

/** Unblurred downscale of a capture, for lens/orb magnification slices. */
private fun downscaleSharpBackdrop(source: Bitmap, targetW: Int = 512): Bitmap? {
    val safeW = source.width.coerceAtLeast(1)
    val scale = (targetW.toFloat() / safeW).coerceAtMost(1f)
    val scaledW = (safeW * scale).toInt().coerceAtLeast(1)
    val scaledH = (source.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
    // createScaledBitmap returns the source itself when dims already match:
    // never hand back the pooled capture (it is overwritten next round).
    return if (scaled === source) source.copy(Bitmap.Config.ARGB_8888, false) else scaled
}

private fun boxBlurBackdrop(src: Bitmap, radius: Int): Bitmap {
    val w = src.width
    val h = src.height
    if (w <= 1 || h <= 1) return src
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val tmp = IntArray(w * h)
    fun pass(input: IntArray, output: IntArray, horizontal: Boolean) {
        for (y in 0 until h) {
            for (x in 0 until w) {
                var a = 0
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                for (k in -radius..radius) {
                    val cx = if (horizontal) (x + k).coerceIn(0, w - 1) else x
                    val cy = if (horizontal) y else (y + k).coerceIn(0, h - 1)
                    val p = input[cy * w + cx]
                    a += (p ushr 24) and 0xFF
                    r += (p ushr 16) and 0xFF
                    g += (p ushr 8) and 0xFF
                    b += p and 0xFF
                    count++
                }
                output[y * w + x] = ((a / count) shl 24) or
                    ((r / count) shl 16) or
                    ((g / count) shl 8) or
                    (b / count)
            }
        }
    }
    pass(pixels, tmp, horizontal = true)
    pass(tmp, pixels, horizontal = false)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}
