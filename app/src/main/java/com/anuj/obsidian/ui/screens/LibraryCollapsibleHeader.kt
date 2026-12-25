package com.anuj.obsidian.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure decision helper for the zero-shift Library collapsible controls overlay.
 *
 * When the overlay drawer is open and the user starts scrolling the library list, the drawer
 * auto-collapses smoothly without consuming scroll deltas or shifting the list downward.
 */
internal fun shouldAutoCollapseOverlayOnScroll(
    isExpanded: Boolean,
    deltaY: Float,
    thresholdPx: Float = 6f
): Boolean {
    if (!isExpanded || !deltaY.isFinite() || !thresholdPx.isFinite()) return false
    return abs(deltaY) >= thresholdPx.coerceAtLeast(1f)
}

/**
 * Zero-layout-shift collapsible controls overlay state for [LibraryScreen].
 *
 * Expanding or collapsing the controls panel renders as an anchored glass overlay over the top
 * of the library content so the track list, sticky controls, and scroll position NEVER shift down.
 */
@Stable
internal class LibraryControlsOverlayState(
    initialExpanded: Boolean = false
) {
    var isExpanded by mutableStateOf(initialExpanded)
        private set

    fun expand() {
        isExpanded = true
    }

    fun collapse() {
        isExpanded = false
    }

    fun toggle() {
        isExpanded = !isExpanded
    }

    /**
     * Observes library list scrolling and auto-dismisses the open overlay panel without consuming
     * a single pixel of scroll or shifting the list position.
     */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (shouldAutoCollapseOverlayOnScroll(isExpanded = isExpanded, deltaY = available.y)) {
                collapse()
            }
            return Offset.Zero
        }
    }
}

@Composable
internal fun rememberLibraryControlsOverlayState(
    initialExpanded: Boolean = false
): LibraryControlsOverlayState = remember {
    LibraryControlsOverlayState(initialExpanded = initialExpanded)
}

/**
 * Allows the user to swipe upward anywhere on the anchored controls drawer to collapse it cleanly.
 */
internal fun Modifier.swipeUpToCollapseOverlay(
    enabled: Boolean = true,
    thresholdPx: Float = 44f,
    onCollapse: () -> Unit
): Modifier = if (!enabled) {
    this
} else {
    pointerInput(thresholdPx, onCollapse) {
        var accumulatedUp = 0f
        detectVerticalDragGestures(
            onDragStart = { accumulatedUp = 0f },
            onDragEnd = { accumulatedUp = 0f },
            onDragCancel = { accumulatedUp = 0f },
            onVerticalDrag = { _, dragAmount ->
                if (dragAmount < 0f) {
                    accumulatedUp += -dragAmount
                    if (accumulatedUp >= thresholdPx) {
                        accumulatedUp = 0f
                        onCollapse()
                    }
                } else {
                    accumulatedUp = (accumulatedUp - dragAmount).coerceAtLeast(0f)
                }
            }
        )
    }
}

/**
 * Pure scroll math helpers retained for reusable scroll-linked header calculations.
 */
internal fun computeCollapsibleHeaderOffset(
    currentOffsetPx: Float,
    deltaY: Float,
    maxHeightPx: Float
): Pair<Float, Float> {
    if (!maxHeightPx.isFinite() || maxHeightPx <= 0f || !deltaY.isFinite() || deltaY == 0f) {
        val safeOffset = if (currentOffsetPx.isFinite() && maxHeightPx > 0f) {
            currentOffsetPx.coerceIn(-maxHeightPx, 0f)
        } else {
            0f
        }
        return safeOffset to 0f
    }
    val safeCurrent = if (currentOffsetPx.isFinite()) currentOffsetPx.coerceIn(-maxHeightPx, 0f) else 0f
    val newOffset = (safeCurrent + deltaY).coerceIn(-maxHeightPx, 0f)
    val consumed = newOffset - safeCurrent
    return newOffset to consumed
}

internal fun computeCollapsibleHeaderSnapTarget(
    currentOffsetPx: Float,
    maxHeightPx: Float,
    velocityY: Float
): Float {
    if (!maxHeightPx.isFinite() || maxHeightPx <= 0f) return 0f
    val safeOffset = if (currentOffsetPx.isFinite()) currentOffsetPx.coerceIn(-maxHeightPx, 0f) else 0f
    if (safeOffset >= -0.5f) return 0f
    if (safeOffset <= -maxHeightPx + 0.5f) return -maxHeightPx

    val safeVelocity = if (velocityY.isFinite()) velocityY else 0f
    return when {
        safeVelocity < -250f -> -maxHeightPx
        safeVelocity > 250f -> 0f
        abs(safeOffset) >= maxHeightPx * 0.5f -> -maxHeightPx
        else -> 0f
    }
}

internal fun computeCollapsibleHeaderProgress(
    offsetPx: Float,
    maxHeightPx: Float
): Float {
    if (!maxHeightPx.isFinite() || maxHeightPx <= 0f || !offsetPx.isFinite()) return 0f
    return (-offsetPx / maxHeightPx).coerceIn(0f, 1f)
}

@Stable
internal class LibraryCollapsibleHeaderState(
    private val scope: CoroutineScope
) {
    var headerHeightPx by mutableFloatStateOf(0f)
        private set

    var offsetPx by mutableFloatStateOf(0f)
        private set

    var isLockedExpanded by mutableStateOf(false)

    private var snapJob: Job? = null

    val collapseProgress: Float
        get() = computeCollapsibleHeaderProgress(offsetPx, headerHeightPx)

    val isCollapsed: Boolean
        get() = headerHeightPx > 0f && collapseProgress >= 0.5f

    fun updateHeaderHeight(newHeightPx: Float) {
        if (!newHeightPx.isFinite() || newHeightPx < 0f) return
        val wasCollapsed = headerHeightPx > 0f && abs(offsetPx + headerHeightPx) <= 2f
        if (abs(headerHeightPx - newHeightPx) > 0.5f) {
            headerHeightPx = newHeightPx
            offsetPx = if (newHeightPx <= 0f) {
                0f
            } else if (wasCollapsed) {
                -newHeightPx
            } else {
                offsetPx.coerceIn(-newHeightPx, 0f)
            }
        }
    }

    fun consumeDelta(deltaY: Float): Float {
        if (isLockedExpanded || headerHeightPx <= 0f || deltaY == 0f) return 0f
        snapJob?.cancel()
        val (nextOffset, consumed) = computeCollapsibleHeaderOffset(
            currentOffsetPx = offsetPx,
            deltaY = deltaY,
            maxHeightPx = headerHeightPx
        )
        if (consumed != 0f) {
            offsetPx = nextOffset
        }
        return consumed
    }

    fun animateToOffset(targetPx: Float) {
        val clampedTarget = if (headerHeightPx > 0f) targetPx.coerceIn(-headerHeightPx, 0f) else 0f
        snapJob?.cancel()
        if (abs(offsetPx - clampedTarget) <= 0.5f) {
            offsetPx = clampedTarget
            return
        }
        snapJob = scope.launch {
            animate(
                initialValue = offsetPx,
                targetValue = clampedTarget,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = 420f
                )
            ) { value, _ ->
                offsetPx = value.coerceIn(-headerHeightPx.coerceAtLeast(0f), 0f)
            }
        }
    }

    fun expandAnimated() = animateToOffset(0f)

    fun collapseAnimated() {
        if (headerHeightPx > 0f && !isLockedExpanded) {
            animateToOffset(-headerHeightPx)
        }
    }

    fun toggleAnimated() {
        if (isCollapsed) expandAnimated() else collapseAnimated()
    }

    fun settleAfterDrag(velocityY: Float) {
        if (isLockedExpanded || headerHeightPx <= 0f) return
        val target = computeCollapsibleHeaderSnapTarget(
            currentOffsetPx = offsetPx,
            maxHeightPx = headerHeightPx,
            velocityY = velocityY
        )
        if (abs(offsetPx - target) > 0.5f) {
            animateToOffset(target)
        }
    }

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (isLockedExpanded || headerHeightPx <= 0f) return Offset.Zero
            val dy = available.y
            if (dy == 0f) return Offset.Zero
            val consumedY = consumeDelta(dy)
            return if (consumedY != 0f) Offset(0f, consumedY) else Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            settleAfterDrag(velocityY = available.y + consumed.y * 0.25f)
            return Velocity.Zero
        }
    }
}

@Composable
internal fun rememberLibraryCollapsibleHeaderState(): LibraryCollapsibleHeaderState {
    val scope = rememberCoroutineScope()
    return remember(scope) { LibraryCollapsibleHeaderState(scope) }
}

@Composable
internal fun Modifier.collapsibleLibraryHeader(
    state: LibraryCollapsibleHeaderState,
    reducedMotion: Boolean = false
): Modifier {
    val draggableState = rememberDraggableState { delta ->
        state.consumeDelta(delta)
    }
    return this
        .clipToBounds()
        .draggable(
            state = draggableState,
            orientation = Orientation.Vertical,
            enabled = !state.isLockedExpanded,
            onDragStopped = { velocity ->
                state.settleAfterDrag(velocity)
            }
        )
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minHeight = 0))
            val fullHeight = placeable.height
            state.updateHeaderHeight(fullHeight.toFloat())

            // Always the animated offset: lock engages via expandAnimated()
            // in the screen, never a hard snap to 0 (that teleported the bar).
            val offset = state.offsetPx
            val visibleHeight = (fullHeight + offset.roundToInt()).coerceIn(0, fullHeight)
            val progress = computeCollapsibleHeaderProgress(offset, fullHeight.toFloat())
            val contentAlpha = if (reducedMotion) {
                if (visibleHeight > 0) 1f else 0f
            } else {
                (1f - progress * 0.55f).coerceIn(0f, 1f)
            }

            layout(placeable.width, visibleHeight) {
                if (visibleHeight > 0) {
                    if (contentAlpha >= 0.999f) {
                        placeable.place(x = 0, y = offset.roundToInt())
                    } else {
                        placeable.placeWithLayer(x = 0, y = offset.roundToInt()) {
                            alpha = contentAlpha
                        }
                    }
                }
            }
        }
}
