package com.anuj.obsidian.ui.components

import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import android.view.PixelCopy
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.contentDescription
import kotlin.math.pow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.spring
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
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

@Immutable
data class ObsidianNavItem(
    val tab: AppTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

/**
 * Mornye bottom bar port (MornyeBottomBar + MornyeTabBar +
 * MornyeSelectionPill): glass capsule that folds into compact side
 * circles, selection lens with held magnification, Search as the last
 * destination. See port notes at the Mornye constants below.
 */
// Ported from Mornye (lib/widgets/mornye_bottom_bar.dart,
// lib/widgets/mornye_chrome.dart MornyeTabBar/MornyeGlass,
// lib/widgets/mornye_selection_pill.dart, lib/widgets/mornye_glass_press.dart)
// and liquid_glass_widgets 1.30.0 ios27Light/ios27Dark/ios27Indicator
// presets. Android has no live backdrop-filter shader, so the glass
// backdrop is the PixelCopy capture pipeline below (frost + sharp slice
// with edge refraction strips); every Mornye parameter (sizes, springs,
// opacities, growth, landing distance) is kept as in source.

// MornyeMotion springs (SwiftUI-style duration+bounce ->
// stiffness (2pi/duration)^2, dampingRatio 1-bounce approx of Flutter's
// withDurationAndBounce): fast 250/0, carry 480/0.15, glassMorph 480/0.22,
// glassPress 300/0.25.
private val MornyeFastSpring = spring<Float>(dampingRatio = 1f, stiffness = 631f, visibilityThreshold = 0.0005f)
private val MornyeCarrySpring = spring<Float>(dampingRatio = 0.85f, stiffness = 171f, visibilityThreshold = 0.0005f)
private val MornyeGlassMorphSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 171f, visibilityThreshold = 0.0005f)
private val MornyeGlassPressSpring = spring<Float>(dampingRatio = 0.75f, stiffness = 438f, visibilityThreshold = 0.0005f)

private const val MornyeFoldedSizeDp = 52f
private const val MornyePillRadiusDp = 32f
private const val MornyeHeldWidthGrowth = 0.28f
private const val MornyeHeldHeightGrowth = 0.34f
private const val MornyeHeldLensDepth = 0.34f
private const val MornyeHeldLensIndex = 1.24f
private const val MornyeHeldLensFringe = 0.25f
private const val MornyeLandingDistanceSlots = 0.18f
private const val MornyeGlassClarityRest = 0.75f

private fun mornyeTabOpacity(fold: Float): Float = (1f - fold / 0.45f).coerceIn(0f, 1f)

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
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = isObsidianReducedMotion()
    val scope = rememberCoroutineScope()
    val glassIntensity = LocalGlassIntensity.current
    val glassOn = glassIntensity > 0f
    val perfTier = DevicePerformanceManager.currentBudget.tier
    val isDark = colorScheme.background.luminance() < 0.5f

    // Destinations: tabs + Search as the last destination (Mornye shell).
    val hasSearch = onOpenSearch != null
    val destinations = remember(items, hasSearch) {
        if (hasSearch) {
            items + ObsidianNavItem(
                tab = items.first().tab,
                label = "Search",
                selectedIcon = Icons.Filled.Search,
                unselectedIcon = Icons.Filled.Search,
                testTag = "nav_search_orb"
            )
        } else {
            items
        }
    }
    val destCount = destinations.size
    val searchIndex = destCount - 1
    val selectedDest = if (isSearchActive && hasSearch) {
        searchIndex
    } else {
        activeIndex.coerceIn(0, items.lastIndex)
    }
    val leadingIndex = if (selectedDest == searchIndex && hasSearch) 0 else selectedDest
    val lensEnabled = glassOn && glassIntensity > 0.2f && !isReducedMotion &&
        perfTier != DevicePerformanceTier.POTATO

    fun slotAlignment(index: Int): Float =
        if (destCount <= 1) 0f else -1f + 2f * index / (destCount - 1)
    fun slotAlignmentForSlotFloat(slotFloat: Float): Float =
        if (destCount <= 1) 0f else (-1f + 2f * slotFloat / (destCount - 1)).coerceIn(-1f, 1f)

    // ---- Fold (collapse) animation: follows the shared dock-collapse
    // progress so nav and mini-player stay in sync; velocity retained for
    // the Mornye capsule stretch.
    val foldAnim = remember { Animatable(if (isDockCollapsed) 1f else 0f) }
    var foldVelocity by remember { mutableFloatStateOf(0f) }
    val fallbackFold = animateFloatAsState(
        targetValue = if (isDockCollapsed) 1f else 0f,
        animationSpec = if (isReducedMotion) snap() else MornyeGlassMorphSpring,
        label = "mornye_fold_fallback"
    )
    LaunchedEffect(dockCollapseProgressProvider) {
        if (dockCollapseProgressProvider == null) return@LaunchedEffect
        var lastValue = foldAnim.value
        var lastMs = System.currentTimeMillis()
        snapshotFlow { dockCollapseProgressProvider.invoke() }.collect { v ->
            val now = System.currentTimeMillis()
            val dt = (now - lastMs).coerceAtLeast(1)
            foldVelocity = ((v - lastValue) * 1000f / dt).coerceIn(-4f, 4f)
            lastValue = v
            lastMs = now
            foldAnim.snapTo(v)
        }
    }
    LaunchedEffect(fallbackFold.value, dockCollapseProgressProvider) {
        if (dockCollapseProgressProvider != null) return@LaunchedEffect
        foldAnim.snapTo(fallbackFold.value)
    }
    // Threshold flips only: fold geometry reads foldAnim in layout/draw
    // phases, so composition recomposes solely when these cross.
    var halfFolded by remember { mutableStateOf(false) }
    var fullyFolded by remember { mutableStateOf(false) }
    LaunchedEffect(foldAnim) {
        snapshotFlow { foldAnim.value }.collect { v ->
            halfFolded = v >= 0.5f
            fullyFolded = v >= 0.995f
        }
    }

    // ---- Selection pill state (MornyeSelectionPill).
    val slideAnim = remember { Animatable(slotAlignment(selectedDest)) }
    val pressAnim = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var pressedIndex by remember { mutableStateOf<Int?>(null) }
    var landed by remember { mutableStateOf(true) }
    var slideTarget by remember { mutableStateOf<Float?>(null) }
    var releaseVelocity by remember { mutableStateOf<Float?>(null) }
    var followJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var previewJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pressJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var dragSnapJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val lensEnabledNow by rememberUpdatedState(lensEnabled)
    val latestSelectedDestState by rememberUpdatedState(selectedDest)
    val draggingNow by rememberUpdatedState(dragging)
    val searchActiveNow by rememberUpdatedState(isSearchActive && hasSearch)

    var liftTarget by remember { mutableStateOf(false) }
    fun syncLift() {
        val lifted = lensEnabledNow && (pressedIndex != null || draggingNow || !landed)
        if (lifted == liftTarget) return
        liftTarget = lifted
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = if (lifted) 1f else 0f,
                animationSpec = MornyeFastSpring,
                initialVelocity = pressAnim.velocity
            )
        }
    }

    fun followTo(target: Float, velocity: Float?) {
        followJob?.cancel()
        slideTarget = target
        landed = false
        syncLift()
        followJob = scope.launch {
            try {
                slideAnim.animateTo(
                    targetValue = target,
                    animationSpec = MornyeCarrySpring,
                    initialVelocity = velocity ?: slideAnim.velocity
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            }
            landed = true
            syncLift()
        }
    }

    // Landing check (Mornye _slideMoved): lift ends within 0.18 slots.
    LaunchedEffect(slideAnim) {
        snapshotFlow { slideAnim.value }.collect { value ->
            val target = slideTarget
            if (!landed && target != null && destCount > 1) {
                val slots = abs(value - target) * (destCount - 1) / 2f
                if (slots <= MornyeLandingDistanceSlots) {
                    landed = true
                    syncLift()
                }
            }
        }
    }

    // Follow committed selection unless a drag or pager scroll holds the pill.
    LaunchedEffect(selectedDest, destCount) {
        if (dragging) return@LaunchedEffect
        val velocity = releaseVelocity
        releaseVelocity = null
        if (isReducedMotion) {
            slideTarget = slotAlignment(selectedDest)
            landed = true
            slideAnim.snapTo(slotAlignment(selectedDest))
            syncLift()
            return@LaunchedEffect
        }
        followTo(slotAlignment(selectedDest), velocity)
    }

    // Pager follows: while the pager scrolls (swipe or tap flight) the pill
    // tracks the fractional page exactly, as before.
    LaunchedEffect(pagerState, destCount) {
        launch {
            snapshotFlow { pagerState.isScrollInProgress }.collect { scrolling ->
                if (!scrolling && !draggingNow && slideTarget == null && !landed) {
                    landed = true
                    syncLift()
                }
            }
        }
        snapshotFlow { pagerState.currentPage + pagerState.currentPageOffsetFraction }
            .collect { slotFloat ->
                if (pagerState.isScrollInProgress && !draggingNow && !searchActiveNow) {
                    followJob?.cancel()
                    followJob = null
                    slideTarget = null
                    if (landed) {
                        landed = false
                        syncLift()
                    }
                    slideAnim.snapTo(
                        slotAlignmentForSlotFloat(
                            slotFloat.coerceIn(0f, items.lastIndex.toFloat())
                        )
                    )
                }
            }
    }

    fun onDestinationChanged(index: Int) {
        val dest = destinations.getOrNull(index) ?: return
        if (index == searchIndex && hasSearch) {
            onOpenSearch?.invoke()
        } else {
            onSelectTab(dest.tab)
        }
        if (index != selectedDest) {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
        }
    }

    val velocityTracker = remember { VelocityTracker() }
    val latestOnDestinationChange by rememberUpdatedState<(Int) -> Unit> { idx -> onDestinationChanged(idx) }

    fun alignmentVelocityPx(velocityPxPerSec: Float, widthPx: Float): Float {
        val travel = widthPx * (1f - 1f / destCount.coerceAtLeast(1))
        if (travel <= 0f) return 0f
        val rtl = if (isRtl) -1f else 1f
        return velocityPxPerSec * 2f / travel * rtl
    }

    fun preview(pointerXPx: Float, widthPx: Float) {
        if (widthPx <= 0f || destCount == 0 || halfFolded) return
        val visual = floor(pointerXPx / widthPx * destCount).toInt().coerceIn(0, destCount - 1)
        val logical = if (isRtl) destCount - 1 - visual else visual
        val halfItem = widthPx / destCount / 2f
        val position = if (widthPx <= halfItem * 2f) {
            0f
        } else {
            ((pointerXPx.coerceIn(halfItem, widthPx - halfItem) - halfItem) /
                (widthPx - 2f * halfItem)) * 2f - 1f
        }
        val alignment = if (isRtl) -position else position
        dragIndex = logical
        dragging = true
        slideTarget = null
        val targetAlignment = alignment.coerceIn(-1f, 1f)
        if (abs(slideAnim.value - targetAlignment) > 0.0005f) {
            previewJob?.cancel()
            previewJob = scope.launch { slideAnim.snapTo(targetAlignment) }
        }
        syncLift()
    }

    // ---- Backdrop capture over the exact chrome rect (frost).
    val backdropWindow = (LocalContext.current as? Activity)?.window
    val frostState = remember { mutableStateOf<ImageBitmap?>(null) }
    var frostBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var frostCenterLuma by remember { mutableFloatStateOf(0.5f) }
    var pooledCaptureBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var captureHidden by remember { mutableStateOf(false) }
    var chromeWindowRect by remember { mutableStateOf<android.graphics.Rect?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            frostBitmap?.recycle(); frostBitmap = null; frostState.value = null
            pooledCaptureBitmap?.recycle(); pooledCaptureBitmap = null
        }
    }

    val backdropLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(glassOn, backdropWindow, pagerState.settledPage, isPlayerOpen) {
        if (!glassOn || backdropWindow == null || Build.VERSION.SDK_INT < 26 || isPlayerOpen) return@LaunchedEffect
        backdropLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            kotlinx.coroutines.delay(150)
            var captureCount = 0
            var lastCapturedPage = -1
            var wasScrolling = false
            var lastCaptureMs = 0L
            while (true) {
                val scrolling = pagerState.isScrollInProgress ||
                    DevicePerformanceManager.isListScrollingActive
                val scrollJustEnded = wasScrolling && !scrolling
                wasScrolling = scrolling
                val chromeRect = chromeWindowRect
                // Settle-only captures (super-optimized): first frame, scroll
                // end (pager or list), page change. No mid-scroll refresh —
                // the frost is tint-dominated, so a stale frame reads fine.
                val shouldCapture = captureCount < 1 || scrollJustEnded ||
                    pagerState.settledPage != lastCapturedPage
                if (shouldCapture && !isPlayerOpen && chromeRect != null &&
                    chromeRect.width() > 0 && chromeRect.height() > 0
                ) {
                    captureHidden = true
                    try {
                        withFrameNanos { }
                        withFrameNanos { }
                        val captured = withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine<Bitmap?> { cont ->
                                val existing = pooledCaptureBitmap
                                val dest = if (existing != null &&
                                    existing.width == chromeRect.width() &&
                                    existing.height == chromeRect.height() &&
                                    !existing.isRecycled
                                ) {
                                    existing
                                } else {
                                    existing?.recycle()
                                    Bitmap.createBitmap(chromeRect.width(), chromeRect.height(), Bitmap.Config.ARGB_8888)
                                        .also { pooledCaptureBitmap = it }
                                }
                                PixelCopy.request(
                                    backdropWindow, chromeRect, dest,
                                    { result ->
                                        if (result == PixelCopy.SUCCESS) {
                                            if (cont.isActive) cont.resume(dest)
                                        } else if (cont.isActive) {
                                            cont.resume(null)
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
                            val blurred = withContext(Dispatchers.Default) { downscaleAndBlurBackdrop(captured) }
                            if (blurred != null && blurred.width > 0 && blurred.height > 0) {
                                val px = blurred.getPixel(blurred.width / 2, blurred.height / 2)
                                frostCenterLuma = (0.2126f * android.graphics.Color.red(px) +
                                    0.7152f * android.graphics.Color.green(px) +
                                    0.0722f * android.graphics.Color.blue(px)) / 255f
                            }
                            val prevFrost = frostBitmap
                            frostBitmap = blurred
                            frostState.value = blurred?.asImageBitmap()
                            if (prevFrost != null && prevFrost !== blurred) {
                                scope.launch {
                                    kotlinx.coroutines.delay(96)
                                    runCatching { prevFrost.recycle() }
                                }
                            }
                        }
                    } finally {
                        captureHidden = false
                    }
                }
                kotlinx.coroutines.delay(if (scrolling) 100L else 1000L)
            }
        }
    }

    // MornyeGlass tint math at the user's clarity (Auvelis glassIntensity
    // maps to Mornye glassClarity; rest = 0.75).
    val clarity = glassIntensity.coerceIn(0f, 1f)
    val tinted = ((MornyeGlassClarityRest - clarity) / (MornyeGlassClarityRest - 0.2f)).coerceIn(0f, 1f)
    val thinned = ((clarity - MornyeGlassClarityRest) / (1f - MornyeGlassClarityRest)).coerceIn(0f, 1f)
    val navigationOpacity = if (isDark) 0.36f else 0.49f
    val glassTintColor = remember(colorScheme, isDark, tinted, thinned, navigationOpacity) {
        val material = if (isDark) Color(0x1FFFFFFF) else Color(0x87F8F8F8)
        val veil = 1f + (0.6f - 1f) * thinned
        val veiled = material.copy(alpha = material.alpha * veil)
        if (tinted <= 0f) {
            veiled
        } else {
            val tint = if (isDark) {
                // Color.alphaBlend(baseTint, black@0.35): base over black.
                val fgA = navigationOpacity * 0.82f
                val outA = fgA + 0.35f * (1f - fgA)
                val src = colorScheme.surfaceContainerHigh
                Color(
                    red = src.red * fgA / outA,
                    green = src.green * fgA / outA,
                    blue = src.blue * fgA / outA,
                    alpha = outA
                )
            } else {
                Color.White.copy(alpha = (navigationOpacity * 0.88f).coerceIn(0.5f, 1f))
            }
            androidx.compose.ui.graphics.lerp(veiled, tint, tinted)
        }
    }

    val milkyBrush = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.30f),
            1f to Color.White.copy(alpha = 0.16f)
        )
    }

    // ---- Chrome layout (Mornye shell: SafeArea min L20 R20 B8, centered).
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 0.dp)
            .padding(bottom = 8.dp)
    ) {
        val chromeWidthDp = maxWidth
        val labelHeightDp = 16f
        val fullIconBottom = 8f + maxOf(64f, 37f + labelHeightDp) / 2f + (labelHeightDp + 2f) / 2f
        fun fullIconStartDp(index: Int): Float {
            val tabInset = 6f
            return tabInset + (chromeWidthDp.value - tabInset * 2f) / destCount * (index + 0.5f)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    val r = coords.boundsInWindow()
                    chromeWindowRect = android.graphics.Rect(
                        r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()
                    )
                }
                .graphicsLayer { alpha = if (captureHidden) 0f else 1f }
                .height(80.dp)
        ) {
            // -- Tab capsule + pill stage (MornyeTabBar) --
            BoxWithConstraints(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(80.dp)
            ) {
                val slotWidthPx = with(density) { maxWidth.toPx() }

                // Capsule glass (MornyeGlass.navigation + _capsule morph).
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .layout { measurable, constraints ->
                            val amt = foldAnim.value.coerceIn(0f, 1f)
                            val w = (constraints.maxWidth * (1f - amt) + 52.dp.toPx() * amt)
                                .roundToInt().coerceAtLeast(1)
                            val capH = ((64f + (52f - 64f) * amt).dp.toPx()).roundToInt().coerceAtLeast(1)
                            val inset = ((8f * (1f - amt)).dp.toPx()).roundToInt()
                            val placeable = measurable.measure(
                                Constraints(minWidth = w, maxWidth = w, minHeight = capH, maxHeight = capH)
                            )
                            layout(w, capH + inset) { placeable.place(0, 0) }
                        }
                ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .shadow(
                            elevation = if (isDark) 2.dp else 7.dp,
                            shape = RoundedCornerShape(50),
                            ambientColor = Color.Black.copy(alpha = if (isDark) 0.14f else 0.08f),
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.14f else 0.08f)
                        )
                        .clip(RoundedCornerShape(50))
                        .graphicsLayer {
                            val p = if (lensEnabled) pressAnim.value.coerceIn(0f, 1f) else 0f
                            scaleX = 1f + 0.025f * p
                            scaleY = 1f + 0.06f * p
                        }
                        .drawWithCache {
                            val rimBrush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0f to Color(0x40FFFFFF),
                                    0.14f to Color(0x0DFFFFFF),
                                    0.5f to Color(0x0A000000),
                                    0.86f to Color(0x0DFFFFFF),
                                    1f to Color(0x26FFFFFF)
                                ),
                                startY = 0f,
                                endY = size.height
                            )
                            val corner = CornerRadius(size.height / 2f, size.height / 2f)
                            onDrawBehind {
                                // Flat fallback fill (MornyeGlass tint).
                                drawRect(color = if (glassOn) Color.Transparent else colorScheme.surfaceContainerHigh)
                                val frost = frostState.value
                                if (glassOn && frost == null) {
                                    drawRect(brush = milkyBrush)
                                }
                                if (glassOn && frost != null) {
                                    val chromeW = slotWidthPx.coerceAtLeast(1f)
                                    val amt = foldAnim.value.coerceIn(0f, 1f)
                                    drawMornyeGlassSlice(
                                        bitmap = frost,
                                        chromeWidthPx = chromeW,
                                        chromeHeightPx = with(density) { 80.dp.toPx() },
                                        leftPx = 0f,
                                        topPx = with(density) { (8f + 20f * amt).dp.toPx() }
                                    )
                                    drawRect(color = glassTintColor)
                                    if (isDark) {
                                        // bodyShade 0.55: darken bright backdrop by luma^2.
                                        val luma = frostCenterLuma
                                        drawRect(color = Color.Black.copy(alpha = (0.55f * luma * luma).coerceIn(0f, 0.55f)))
                                    }
                                }
                                // _MornyeGlassRim: contact edge + illuminated gradient.
                                drawRoundRect(
                                    color = Color.Black.copy(alpha = if (isDark) 0.5f else 0.16f),
                                    topLeft = Offset(0.25.dp.toPx(), 0.25.dp.toPx()),
                                    size = Size(size.width - 0.5.dp.toPx(), size.height - 0.5.dp.toPx()),
                                    cornerRadius = corner,
                                    style = Stroke(width = 0.5.dp.toPx())
                                )
                                if (glassOn) {
                                    drawRoundRect(
                                        brush = rimBrush,
                                        topLeft = Offset(0.8.dp.toPx(), 0.8.dp.toPx()),
                                        size = Size(size.width - 1.6.dp.toPx(), size.height - 1.6.dp.toPx()),
                                        cornerRadius = CornerRadius(
                                            (size.height / 2f - 0.8.dp.toPx()).coerceAtLeast(0f),
                                            (size.height / 2f - 0.8.dp.toPx()).coerceAtLeast(0f)
                                        ),
                                        style = Stroke(width = 0.6.dp.toPx())
                                    )
                                }
                            }
                        }
                        .testTag("nav_dock_container")
                )
                }

                // Pill stage: padding h6 v5 around 54dp items (MornyeTabBar).
                BoxWithConstraints(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 8.dp)
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 6.dp, vertical = 5.dp)
                        .pointerInput(destCount) {
                            awaitEachGesture {
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial
                                )
                                var totalDx = 0f
                                var totalDy = 0f
                                var originAlignment = slideAnim.value
                                var horizontalLocked = false
                                var interrupted = false
                                var activePointerId = down.id
                                val gestureVelocity = VelocityTracker()
                                gestureVelocity.addPosition(down.uptimeMillis, down.position)
                                val touchSlopPx = viewConfiguration.touchSlop
                                val horizontalSlopPx = (touchSlopPx * 0.75f).coerceAtLeast(6f)
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == activePointerId }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        activePointerId = change.id
                                        val pressedCount = event.changes.count { it.pressed }
                                        if (horizontalLocked && pressedCount > 1) {
                                            interrupted = true
                                            break
                                        }
                                        gestureVelocity.addPosition(change.uptimeMillis, change.position)
                                        if (!change.pressed) {
                                            if (horizontalLocked) change.consume()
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
                                            if (abs(totalDy) > touchSlopPx && abs(totalDy) >= abs(totalDx)) break
                                            if (abs(totalDx) > horizontalSlopPx && abs(totalDx) > abs(totalDy) * 1.25f) {
                                                horizontalLocked = true
                                                dragging = true
                                                originAlignment = slideAnim.value
                                                pressJob?.cancel()
                                                pressJob = scope.launch {
                                                    pressAnim.animateTo(1f, MornyeFastSpring)
                                                }
                                                change.consume()
                                            }
                                        } else {
                                            change.consume()
                                            val slotWidth = (size.width.toFloat() / destCount).coerceAtLeast(1f)
                                            val deltaSlots = (if (isRtl) -totalDx else totalDx) / slotWidth
                                            val originSlot = (originAlignment + 1f) / 2f * (destCount - 1)
                                            val targetSlot = computeNavRubberBandSlot(
                                                originSlot + deltaSlots,
                                                (destCount - 1).toFloat()
                                            )
                                            // snapTo is suspend and the gesture
                                            // scope is @RestrictsSuspension: run it
                                            // on the composition scope, cancelling
                                            // the previous queued snap.
                                            dragSnapJob?.cancel()
                                            dragSnapJob = scope.launch {
                                                slideAnim.snapTo(slotAlignmentForSlotFloat(targetSlot))
                                            }
                                        }
                                    }
                                } finally {
                                    if (horizontalLocked) {
                                        val slotWidth = (size.width.toFloat() / destCount).coerceAtLeast(1f)
                                        val rawVelX = gestureVelocity.calculateVelocity().x
                                        val velSlots = (if (isRtl) -rawVelX else rawVelX) / slotWidth
                                        // Exact finger-derived slot (do not read the
                                        // animation: the last snap launch may not have run).
                                        val originSlotForSettle = (originAlignment + 1f) / 2f * (destCount - 1)
                                        val deltaSlotsForSettle = (if (isRtl) -totalDx else totalDx) / slotWidth
                                        val currentSlot = computeNavRubberBandSlot(
                                            originSlotForSettle + deltaSlotsForSettle,
                                            (destCount - 1).toFloat()
                                        )
                                        val startIndex = latestSelectedDestState.coerceIn(0, destCount - 1)
                                        val targetIdx = if (interrupted) {
                                            currentSlot.roundToInt().coerceIn(0, destCount - 1)
                                        } else {
                                            resolveNavDragSettleIndex(
                                                currentSlot = currentSlot,
                                                velocityXSlotsPerSec = velSlots,
                                                itemCount = destCount,
                                                startIndex = startIndex
                                            )
                                        }
                                        dragging = false
                                        dragIndex = null
                                        dragSnapJob?.cancel()
                                        dragSnapJob = null
                                        pressJob?.cancel()
                                        pressJob = scope.launch {
                                            pressAnim.animateTo(0f, MornyeFastSpring)
                                            if (targetIdx == latestSelectedDestState) {
                                                slideAnim.animateTo(slotAlignment(targetIdx), MornyeCarrySpring)
                                            }
                                        }
                                        latestOnDestinationChange(targetIdx)
                                    }
                                }
                            }
                        }
                ) {
                    val pillWidthPx = with(density) { maxWidth.toPx() }
                    val pillHeightPx = with(density) { maxHeight.toPx() }
                    val slotWPx = if (destCount > 0) pillWidthPx / destCount else pillWidthPx
                    // Moving pill slot (fill + held lens), fixed slot size.
                    Box(
                        modifier = Modifier
                            .width(with(density) { slotWPx.toDp() })
                            .height(with(density) { pillHeightPx.toDp() })
                            .offset {
                                val alignment = slideAnim.value.coerceIn(-1f, 1f)
                                val shown = if (isRtl) -alignment else alignment
                                val frac = ((shown + 1f) / 2f).coerceIn(0f, 1f)
                                val x = frac * (pillWidthPx - slotWPx)
                                IntOffset(x.roundToInt(), 0)
                            }
                            .graphicsLayer {
                                val p = if (lensEnabled) pressAnim.value.coerceIn(0f, 1f) else 0f
                                scaleX = 1f + MornyeHeldWidthGrowth * p
                                scaleY = 1f + MornyeHeldHeightGrowth * p
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            }
                    ) {
                        // Resting fill (fades out as the held lens lifts).
                        val fillAlpha = if (lensEnabled) {
                            1f - pressAnim.value.coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                        val restingFill = if (isDark) Color.Black.copy(alpha = 0.42f) else colorScheme.onSurface.copy(alpha = 0.08f)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .shadow(1.dp, RoundedCornerShape(MornyePillRadiusDp.dp), clip = false)
                                .background(restingFill.copy(alpha = restingFill.alpha * fillAlpha), RoundedCornerShape(MornyePillRadiusDp.dp))
                                .border(0.5.dp, colorScheme.onSurface.copy(alpha = 0.05f * fillAlpha), RoundedCornerShape(MornyePillRadiusDp.dp))
                        )
                    }

                    // Quantized lens state: item mask colors recompose only
                    // on coarse steps instead of every animation frame.
                    val quantizedLens by remember(destCount) {
                        derivedStateOf {
                            val s = (slideAnim.value.coerceIn(-1f, 1f) * 32f).roundToInt() / 32f
                            val p = (pressAnim.value.coerceIn(0f, 1f) * 16f).roundToInt() / 16f
                            s to p
                        }
                    }

                    // Foreground items (fade with _TabOpacity during fold).
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = mornyeTabOpacity(foldAnim.value) }
                    ) {
                        destinations.forEachIndexed { index, dest ->
                            val isSelectedDest = index == selectedDest
                            // Mask coverage: lens rect vs item rect (draw-phase
                            // values read in composition during springs only).
                            val slideNow = quantizedLens.first
                            val pressNow = if (lensEnabled) quantizedLens.second else 0f
                            val shownAlign = if (isRtl) -slideNow else slideNow
                            val lensCenterFrac = (((shownAlign + 1f) / 2f).coerceIn(0f, 1f) *
                                (1f - 1f / destCount) + 0.5f / destCount).coerceIn(0f, 1f)
                            val lensHalfFrac = (0.5f / destCount) * (1f + MornyeHeldWidthGrowth * pressNow)
                            val itemStart = index.toFloat() / destCount
                            val itemEnd = (index + 1).toFloat() / destCount
                            val overlap = (minOf(itemEnd, lensCenterFrac + lensHalfFrac) -
                                maxOf(itemStart, lensCenterFrac - lensHalfFrac)).coerceIn(0f, 1f)
                            val coverage = (overlap * destCount).coerceIn(0f, 1f)
                            val itemColor = androidx.compose.ui.graphics.lerp(colorScheme.onSurface, colorScheme.primary, coverage)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .semantics(mergeDescendants = true) {
                                        selected = isSelectedDest
                                        contentDescription = dest.label
                                    }
                                    .clickable(
                                        role = Role.Tab,
                                        onClick = { onDestinationChanged(index) }
                                    )
                                    .testTag(dest.testTag),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = dest.selectedIcon,
                                        contentDescription = dest.label,
                                        tint = itemColor,
                                        modifier = Modifier.size(25.dp)
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = dest.label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.W600,
                                        color = itemColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Held interaction lens (over foreground, under finger).
                    if (lensEnabled) {
                        HeldLens(
                            pillWidthPx = pillWidthPx,
                            pillHeightPx = pillHeightPx,
                            slotWPx = slotWPx,
                            isRtl = isRtl,
                            slideProvider = { slideAnim.value },
                            pressProvider = { pressAnim.value },
                            isDark = isDark
                        )
                    }

                }
            }

            // -- Compact side circles (leading + search), Mornye moving icons --
            // Only composed once the fold crosses its threshold: an alpha-0
            // circle still participates in hit-testing and would overlay the
            // resting tab slots (dead/misplaced touches). Fold geometry inside
            // the circle still animates from the shared progress provider.
            if (fullyFolded) {
            CompactCircle(
                dest = destinations[leadingIndex],
                isSelected = leadingIndex == selectedDest,
                alignStart = true,
                glassOn = glassOn,
                glassTintColor = glassTintColor,
                frostState = frostState,
                frostLuma = frostCenterLuma,
                chromeWidthDp = chromeWidthDp.value,
                isDark = isDark,
                foldProvider = { foldAnim.value },
                velocityProvider = { foldVelocity },
                positionProvider = {
                    val amt = foldAnim.value.coerceIn(0f, 1f)
                    val x = (fullIconStartDp(leadingIndex) - MornyeFoldedSizeDp / 2f) * (1f - amt)
                    val bottom = fullIconBottom * (1f - amt) + 34f * amt - MornyeFoldedSizeDp / 2f
                    x to bottom
                },
                onClick = {
                    if (leadingIndex == 0) onSelectTab(items.first().tab)
                    else onSelectTab(destinations[leadingIndex].tab)
                }
            )
            if (hasSearch) {
                CompactCircle(
                    dest = destinations[searchIndex],
                    isSelected = selectedDest == searchIndex,
                    alignStart = false,
                    glassOn = glassOn,
                    glassTintColor = glassTintColor,
                    frostState = frostState,
                    frostLuma = frostCenterLuma,
                    chromeWidthDp = chromeWidthDp.value,
                    isDark = isDark,
                    foldProvider = { foldAnim.value },
                    velocityProvider = { foldVelocity },
                    positionProvider = {
                        val amt = foldAnim.value.coerceIn(0f, 1f)
                        val fromRight = (chromeWidthDp.value - fullIconStartDp(searchIndex) - MornyeFoldedSizeDp / 2f) * (1f - amt)
                        val bottom = fullIconBottom * (1f - amt) + 34f * amt - MornyeFoldedSizeDp / 2f
                        fromRight to bottom
                    },
                    onClick = { onOpenSearch?.invoke() }
                )
            }
            }
        }
    }
}

@Composable
private fun HeldLens(
    pillWidthPx: Float,
    pillHeightPx: Float,
    slotWPx: Float,
    isRtl: Boolean,
    slideProvider: () -> Float,
    pressProvider: () -> Float,
    isDark: Boolean
) {
    Box(
        modifier = Modifier
            .width(with(LocalDensity.current) { slotWPx.toDp() })
            .height(with(LocalDensity.current) { pillHeightPx.toDp() })
            .offset {
                val alignment = slideProvider().coerceIn(-1f, 1f)
                val shown = if (isRtl) -alignment else alignment
                val frac = ((shown + 1f) / 2f).coerceIn(0f, 1f)
                val x = frac * (pillWidthPx - slotWPx)
                IntOffset(x.roundToInt(), 0)
            }
            .graphicsLayer {
                val p = pressProvider().coerceIn(0f, 1f)
                scaleX = 1f + MornyeHeldWidthGrowth * p
                scaleY = 1f + MornyeHeldHeightGrowth * p
                transformOrigin = TransformOrigin(0.5f, 0.5f)
                alpha = if (p <= 0.001f) 0f else 1f
            }
            .clip(RoundedCornerShape(MornyePillRadiusDp.dp))
            .drawBehind {
                val p = pressProvider().coerceIn(0f, 1f)
                if (p <= 0.001f) return@drawBehind
                val corner = CornerRadius(size.height / 2f, size.height / 2f)
                // Chromatic fringe (held lens chromaticAberration 0.25).
                drawRoundRect(
                    color = Color.Cyan.copy(alpha = MornyeHeldLensFringe * 0.8f),
                    topLeft = Offset(1.dp.toPx(), 0f),
                    size = Size(size.width - 2.dp.toPx(), size.height),
                    cornerRadius = corner,
                    style = Stroke(width = 0.75.dp.toPx())
                )
                drawRoundRect(
                    color = Color.Magenta.copy(alpha = MornyeHeldLensFringe * 0.6f),
                    topLeft = Offset(-1.dp.toPx(), 0f),
                    size = Size(size.width - 2.dp.toPx(), size.height),
                    cornerRadius = corner,
                    style = Stroke(width = 0.75.dp.toPx())
                )
                // rimShade hairline + top specular (ios27Indicator rimLight 1).
                drawRoundRect(
                    color = Color.Black.copy(alpha = if (isDark) 0.25f else 0.12f),
                    topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                    size = Size(size.width - 1.dp.toPx(), size.height - 1.dp.toPx()),
                    cornerRadius = corner,
                    style = Stroke(width = 0.75.dp.toPx())
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.35f),
                    start = Offset(size.width * 0.22f, 1.dp.toPx()),
                    end = Offset(size.width * 0.78f, 1.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
    )
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.CompactCircle(
    dest: ObsidianNavItem,
    isSelected: Boolean,
    alignStart: Boolean,
    glassOn: Boolean,
    glassTintColor: Color,
    frostState: androidx.compose.runtime.State<ImageBitmap?>,
    frostLuma: Float,
    chromeWidthDp: Float,
    isDark: Boolean,
    foldProvider: () -> Float,
    velocityProvider: () -> Float,
    positionProvider: () -> Pair<Float, Float>,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val iconColor = if (isSelected) colorScheme.primary else colorScheme.onSurface
    Box(
        modifier = Modifier
            .align(if (alignStart) Alignment.BottomStart else Alignment.BottomEnd)
            .offset {
                val (xDp, bottomDp) = positionProvider()
                val x = xDp.dp.roundToPx()
                IntOffset(if (alignStart) x else -x, -bottomDp.dp.roundToPx())
            }
            .size(MornyeFoldedSizeDp.dp)
            .graphicsLayer {
                val fold = foldProvider()
                alpha = if (alignStart) {
                    if (fold >= 0.995f) 1f else 0f
                } else {
                    if (fold > 0.001f) 1f else 0f
                }
            }
    ) {
        // Glass surface with Mornye capsule stretch (side capsules only).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val fold = foldProvider()
                    val clamped = fold.coerceIn(0f, 1f)
                    val grown = clamped.toDouble().pow(0.6).toFloat() *
                        (1f + abs(fold - clamped) * 2f)
                    val stretch = (abs(velocityProvider()) * 0.045f).coerceIn(0f, 0.28f)
                    scaleX = grown * (1f + stretch)
                    scaleY = grown * (1f - stretch * 0.6f)
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
                .clip(CircleShape)
                .drawWithCache {
                    val rimBrush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to Color(0x40FFFFFF),
                            0.14f to Color(0x0DFFFFFF),
                            0.5f to Color(0x0A000000),
                            0.86f to Color(0x0DFFFFFF),
                            1f to Color(0x26FFFFFF)
                        ),
                        startY = 0f,
                        endY = size.height
                    )
                    onDrawBehind {
                        drawRect(color = if (glassOn) Color.Transparent else colorScheme.surfaceContainerHigh)
                        val frost = frostState.value
                        if (glassOn && frost != null) {
                            val (posX, posBottom) = positionProvider()
                            val chromeW = with(density) { chromeWidthDp.dp.toPx() }.coerceAtLeast(1f)
                            val chromeH = with(density) { 80.dp.toPx() }.coerceAtLeast(1f)
                            val leftDp = if (alignStart) posX else chromeWidthDp - posX - MornyeFoldedSizeDp
                            val topDp = 80f - posBottom - MornyeFoldedSizeDp
                            drawMornyeGlassSlice(
                                bitmap = frost,
                                chromeWidthPx = chromeW,
                                chromeHeightPx = chromeH,
                                leftPx = with(density) { leftDp.dp.toPx() },
                                topPx = with(density) { topDp.dp.toPx() }
                            )
                            drawRect(color = glassTintColor)
                            if (isDark) {
                                val luma = frostLuma
                                drawRect(color = Color.Black.copy(alpha = (0.55f * luma * luma).coerceIn(0f, 0.55f)))
                            }
                        }
                        drawCircle(
                            color = Color.Black.copy(alpha = if (isDark) 0.5f else 0.16f),
                            radius = size.minDimension / 2f - 0.25.dp.toPx(),
                            style = Stroke(width = 0.5.dp.toPx())
                        )
                        if (glassOn) {
                            drawCircle(
                                brush = rimBrush,
                                radius = size.minDimension / 2f - 0.8.dp.toPx(),
                                style = Stroke(width = 0.6.dp.toPx())
                            )
                        }
                    }
                }
        )
        // Icon button with MornyeGlassPress deformation + pointer light.
        MornyePressBox(
            radiusDp = MornyeFoldedSizeDp / 2f,
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics(mergeDescendants = true) {
                        selected = isSelected
                        contentDescription = dest.label
                    }
                    .clickable(
                        enabled = if (alignStart) foldProvider() >= 0.995f else foldProvider() >= 0.5f,
                        role = Role.Tab,
                        onClick = onClick
                    )
                    .testTag(dest.testTag + "_compact"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = dest.selectedIcon,
                    contentDescription = dest.label,
                    tint = iconColor,
                    modifier = Modifier.size(25.dp)
                )
            }
        }
    }
}

/** MornyeGlassPress port: swell + drag lean + pointer light, paint only. */
@Composable
private fun MornyePressBox(
    radiusDp: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    val pressAnim = remember { Animatable(0f) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var pointerPos by remember { mutableStateOf<Offset?>(null) }
    var active by remember { mutableStateOf(false) }
    var pressJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val density = LocalDensity.current

    fun settle() {
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = if (active) 1f else 0f,
                animationSpec = MornyeGlassPressSpring,
                initialVelocity = pressAnim.velocity
            )
        }
    }

    Box(
        modifier = modifier
            .pointerInput(radiusDp) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        active = true
                        pointerPos = down.position
                        dragOffset = Offset.Zero
                        settle()
                        var done = false
                        while (!done) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: continue
                            pointerPos = change.position
                            dragOffset = change.position - down.position
                            if (!change.pressed) {
                                done = true
                            }
                        }
                        active = false
                        settle()
                    }
                }
            }
            .graphicsLayer {
                val press = pressAnim.value
                if (press != 0f && size.width > 0f && size.height > 0f) {
                    val shortest = minOf(size.width, size.height)
                    val swell = (shortest * 0.10f).coerceIn(2.dp.toPx(), 5.dp.toPx()) * press
                    val bias = maxOf(press, 0f)
                    val leanX = (dragOffset.x / 40.dp.toPx()).coerceIn(-1f, 1f)
                    val leanY = (dragOffset.y / 40.dp.toPx()).coerceIn(-1f, 1f)
                    scaleX = 1f + swell / size.width + (abs(leanX) * 0.05f - abs(leanY) * 0.025f) * bias
                    scaleY = 1f + swell / size.height + (abs(leanY) * 0.05f - abs(leanX) * 0.025f) * bias
                    translationX = leanX * 3.dp.toPx() * bias
                    translationY = leanY * 3.dp.toPx() * bias
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
            }
            .drawBehind {
                val strength = pressAnim.value.coerceIn(0f, 1f)
                if (strength > 0f) {
                    val focus = pointerPos ?: center
                    val reach = maxOf(size.width, size.height).coerceIn(40.dp.toPx(), 180.dp.toPx())
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.20f * strength),
                                Color.White.copy(alpha = 0f)
                            ),
                            center = focus,
                            radius = reach
                        ),
                        radius = reach,
                        center = focus
                    )
                }
            }
    ) {
        content()
    }
}

/** Frost slice with paraxial edge refraction strips (capsule) or dome
 *  magnification strips (held lens centerBoost). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMornyeGlassSlice(
    bitmap: ImageBitmap,
    chromeWidthPx: Float,
    chromeHeightPx: Float,
    leftPx: Float,
    topPx: Float
) {
    val bmpW = bitmap.width.toFloat().coerceAtLeast(1f)
    val bmpH = bitmap.height.toFloat().coerceAtLeast(1f)
    val srcLeft = (leftPx / chromeWidthPx.coerceAtLeast(1f) * bmpW).roundToInt()
        .coerceIn(0, bitmap.width - 1)
    val srcTop = (topPx / chromeHeightPx.coerceAtLeast(1f) * bmpH).roundToInt()
    val srcW = (size.width / chromeWidthPx.coerceAtLeast(1f) * bmpW).roundToInt()
        .coerceIn(1, bitmap.width - srcLeft)
    val sliceH = (size.height / chromeHeightPx.coerceAtLeast(1f) * bmpH).roundToInt()
        .coerceIn(1, bitmap.height - srcTop.coerceIn(0, bitmap.height - 1))
    val safeTop = srcTop.coerceIn(0, bitmap.height - sliceH.coerceAtMost(bitmap.height))
    drawImage(
        image = bitmap,
        srcOffset = IntOffset(srcLeft, safeTop),
        srcSize = IntSize(srcW, sliceH),
        dstOffset = IntOffset(0, 0),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
    )
}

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
