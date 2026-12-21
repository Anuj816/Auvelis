package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.launch
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

private val FastScrollTouchWidth = 48.dp
private val FastScrollThumbHeight = 46.dp

@Immutable
data class FastScrollSection(
    val label: String,
    val targetIndex: Int
)

@Immutable
internal data class FastScrollTarget(
    val lazyIndex: Int,
    val bubbleLabel: String,
    val sectionIndex: Int
)

/**
 * Normalizes the leading character of an item label into an uppercase ASCII letter ('A'..'Z')
 * or "#" for digits, punctuation, and non-ASCII symbols.
 */
internal fun normalizeFastScrollLabel(raw: String): String {
    val trimmed = raw.trimStart()
    val first = trimmed.firstOrNull() ?: return "#"
    val upper = first.uppercaseChar()
    if (upper in 'A'..'Z') return upper.toString()
    val decomposed = Normalizer.normalize(upper.toString(), Normalizer.Form.NFD)
    val base = decomposed.firstOrNull { !Character.isISOControl(it) }?.uppercaseChar()
    return if (base != null && base in 'A'..'Z') base.toString() else "#"
}

/**
 * Builds ordered unique section jumps (A-Z / #) preserving the list's active sort direction.
 */
internal fun buildAlphabeticalSections(
    itemCount: Int,
    labelAt: (Int) -> String,
    headerOffset: Int = 0
): List<FastScrollSection> {
    if (itemCount <= 0) return emptyList()
    return buildIndexedAlphabeticalSections(
        itemCount = itemCount,
        labelAt = labelAt,
        lazyIndexAt = { dataIndex -> headerOffset + dataIndex }
    )
}

/**
 * Builds ordered unique section jumps using a custom data-index -> Lazy index mapper,
 * supporting lists with interleaved headers or multiple groups.
 */
internal fun buildIndexedAlphabeticalSections(
    itemCount: Int,
    labelAt: (Int) -> String,
    lazyIndexAt: (Int) -> Int
): List<FastScrollSection> {
    if (itemCount <= 0) return emptyList()
    val seen = HashMap<String, FastScrollSection>(32)
    val ordered = ArrayList<FastScrollSection>(28)
    for (i in 0 until itemCount) {
        val letter = normalizeFastScrollLabel(labelAt(i))
        if (!seen.containsKey(letter)) {
            val entry = FastScrollSection(
                label = letter,
                targetIndex = lazyIndexAt(i).coerceAtLeast(0)
            )
            seen[letter] = entry
            ordered.add(entry)
        }
    }
    return ordered
}

/**
 * Resolves a normalized drag fraction [0f..1f] to a target Lazy index and section/position bubble.
 * Uses alphabetical section bands when [sections] has >= 2 distinct labels and smooth interpolation
 * inside large sections; falls back cleanly to proportional position mapping otherwise.
 */
internal fun resolveFastScrollTarget(
    fraction: Float,
    totalDataCount: Int,
    headerOffset: Int = 0,
    maxLazyIndex: Int = (headerOffset + totalDataCount - 1).coerceAtLeast(0),
    sections: List<FastScrollSection> = emptyList(),
    proportionalLabelAt: ((Int) -> String)? = null
): FastScrollTarget {
    if (totalDataCount <= 0) {
        return FastScrollTarget(lazyIndex = 0, bubbleLabel = "", sectionIndex = 0)
    }
    val safeFraction = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val clampedHeader = headerOffset.coerceAtLeast(0)
    val safeMaxLazy = maxLazyIndex.coerceAtLeast(clampedHeader)

    if (sections.size >= 2) {
        val bandFloat = safeFraction * sections.size.toFloat()
        val bandIdx = floor(bandFloat).toInt().coerceIn(0, sections.lastIndex)
        val bandLocalFraction = if (safeFraction >= 1f) {
            1f
        } else {
            (bandFloat - bandIdx.toFloat()).coerceIn(0f, 1f)
        }
        val currentSection = sections[bandIdx]
        val secStart = currentSection.targetIndex.coerceIn(0, safeMaxLazy)
        val secEnd = if (bandIdx < sections.lastIndex) {
            (sections[bandIdx + 1].targetIndex - 1).coerceIn(secStart, safeMaxLazy)
        } else {
            safeMaxLazy
        }
        val span = (secEnd - secStart).coerceAtLeast(0)
        val targetLazy = (secStart + (span * bandLocalFraction).roundToInt()).coerceIn(0, safeMaxLazy)
        return FastScrollTarget(
            lazyIndex = targetLazy,
            bubbleLabel = currentSection.label,
            sectionIndex = bandIdx
        )
    }

    val maxDataIndex = (totalDataCount - 1).coerceAtLeast(0)
    val dataIdx = (safeFraction * maxDataIndex).roundToInt().coerceIn(0, maxDataIndex)
    val targetLazy = (clampedHeader + dataIdx).coerceIn(0, safeMaxLazy)
    val label = proportionalLabelAt?.invoke(dataIdx)?.trim()?.takeIf { it.isNotEmpty() }
        ?: "#${dataIdx + 1}"
    return FastScrollTarget(
        lazyIndex = targetLazy,
        bubbleLabel = label,
        sectionIndex = dataIdx
    )
}

/**
 * Computes normalized thumb fraction [0f..1f] from Lazy layout metrics during normal list scrolling.
 */
internal fun computeListThumbFraction(
    totalItemsCount: Int,
    visibleItemsCount: Int,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    firstVisibleItemSizePx: Int,
    canScrollForward: Boolean,
    canScrollBackward: Boolean
): Float {
    if (totalItemsCount <= 0 || (!canScrollForward && !canScrollBackward)) return 0f
    if (!canScrollBackward) return 0f
    if (!canScrollForward) return 1f
    val itemFraction = if (firstVisibleItemSizePx > 0) {
        (firstVisibleItemScrollOffset.toFloat() / firstVisibleItemSizePx.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val exactFirst = (firstVisibleItemIndex.toFloat() + itemFraction).coerceAtLeast(0f)
    val estimatedMaxFirst = (totalItemsCount - visibleItemsCount.coerceAtLeast(1)).coerceAtLeast(1).toFloat()
    return (exactFirst / estimatedMaxFirst).coerceIn(0f, 1f)
}

@Stable
internal interface FastScrollAdapter {
    val totalItemsCount: Int
    val visibleItemsCount: Int
    val firstVisibleItemIndex: Int
    val firstVisibleItemScrollOffset: Int
    val firstVisibleItemMainAxisSizePx: Int
    val canScrollForward: Boolean
    val canScrollBackward: Boolean
    val isScrollInProgress: Boolean
    suspend fun scrollToIndex(index: Int)
}

@Composable
private fun rememberLazyListFastScrollAdapter(listState: LazyListState): FastScrollAdapter {
    return remember(listState) {
        object : FastScrollAdapter {
            override val totalItemsCount: Int
                get() = listState.layoutInfo.totalItemsCount
            override val visibleItemsCount: Int
                get() = listState.layoutInfo.visibleItemsInfo.size
            override val firstVisibleItemIndex: Int
                get() = listState.firstVisibleItemIndex
            override val firstVisibleItemScrollOffset: Int
                get() = listState.firstVisibleItemScrollOffset
            override val firstVisibleItemMainAxisSizePx: Int
                get() = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            override val canScrollForward: Boolean
                get() = listState.canScrollForward
            override val canScrollBackward: Boolean
                get() = listState.canScrollBackward
            override val isScrollInProgress: Boolean
                get() = listState.isScrollInProgress

            override suspend fun scrollToIndex(index: Int) {
                listState.scrollToItem(index)
            }
        }
    }
}

@Composable
private fun rememberLazyGridFastScrollAdapter(gridState: LazyGridState): FastScrollAdapter {
    return remember(gridState) {
        object : FastScrollAdapter {
            override val totalItemsCount: Int
                get() = gridState.layoutInfo.totalItemsCount
            override val visibleItemsCount: Int
                get() = gridState.layoutInfo.visibleItemsInfo.size
            override val firstVisibleItemIndex: Int
                get() = gridState.firstVisibleItemIndex
            override val firstVisibleItemScrollOffset: Int
                get() = gridState.firstVisibleItemScrollOffset
            override val firstVisibleItemMainAxisSizePx: Int
                get() = gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
            override val canScrollForward: Boolean
                get() = gridState.canScrollForward
            override val canScrollBackward: Boolean
                get() = gridState.canScrollBackward
            override val isScrollInProgress: Boolean
                get() = gridState.isScrollInProgress

            override suspend fun scrollToIndex(index: Int) {
                gridState.scrollToItem(index)
            }
        }
    }
}

/**
 * Interactive one-finger Material 3 vertical fast scroller for LazyColumn / LazyRow lists.
 */
@Composable
fun ObsidianVerticalFastScroller(
    listState: LazyListState,
    itemCount: Int,
    modifier: Modifier = Modifier,
    headerOffset: Int = 0,
    maxDataLazyIndex: Int = (headerOffset + itemCount - 1).coerceAtLeast(0),
    sections: List<FastScrollSection> = emptyList(),
    proportionalLabelAt: ((Int) -> String)? = null,
    minItemsToShow: Int = 8,
    topClearance: Dp = 8.dp,
    bottomClearance: Dp = 148.dp
) {
    val adapter = rememberLazyListFastScrollAdapter(listState)
    ObsidianFastScrollerCore(
        adapter = adapter,
        itemCount = itemCount,
        headerOffset = headerOffset,
        maxDataLazyIndex = maxDataLazyIndex,
        sections = sections,
        proportionalLabelAt = proportionalLabelAt,
        minItemsToShow = minItemsToShow,
        topClearance = topClearance,
        bottomClearance = bottomClearance,
        modifier = modifier
    )
}

/**
 * Interactive one-finger Material 3 vertical fast scroller for LazyVerticalGrid lists.
 */
@Composable
fun ObsidianGridFastScroller(
    gridState: LazyGridState,
    itemCount: Int,
    modifier: Modifier = Modifier,
    headerOffset: Int = 0,
    maxDataLazyIndex: Int = (headerOffset + itemCount - 1).coerceAtLeast(0),
    sections: List<FastScrollSection> = emptyList(),
    proportionalLabelAt: ((Int) -> String)? = null,
    minItemsToShow: Int = 8,
    topClearance: Dp = 8.dp,
    bottomClearance: Dp = 148.dp
) {
    val adapter = rememberLazyGridFastScrollAdapter(gridState)
    ObsidianFastScrollerCore(
        adapter = adapter,
        itemCount = itemCount,
        headerOffset = headerOffset,
        maxDataLazyIndex = maxDataLazyIndex,
        sections = sections,
        proportionalLabelAt = proportionalLabelAt,
        minItemsToShow = minItemsToShow,
        topClearance = topClearance,
        bottomClearance = bottomClearance,
        modifier = modifier
    )
}

@Composable
private fun ObsidianFastScrollerCore(
    adapter: FastScrollAdapter,
    itemCount: Int,
    headerOffset: Int,
    maxDataLazyIndex: Int,
    sections: List<FastScrollSection>,
    proportionalLabelAt: ((Int) -> String)?,
    minItemsToShow: Int,
    topClearance: Dp,
    bottomClearance: Dp,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val colorScheme = MaterialTheme.colorScheme

    val isScrollable by remember(adapter, itemCount, minItemsToShow) {
        derivedStateOf {
            itemCount >= minItemsToShow && (adapter.canScrollForward || adapter.canScrollBackward)
        }
    }

    if (!isScrollable) return

    var isDragging by remember { mutableStateOf(false) }
    val dragFractionState = remember { mutableFloatStateOf(0f) }
    val pendingScrollIndex = remember { mutableIntStateOf(-1) }
    var activeBubbleLabel by remember { mutableStateOf("") }
    val fastScrollScope = androidx.compose.runtime.rememberCoroutineScope()
    val scrollJobHolder = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }

    val latestItemCount by rememberUpdatedState(itemCount)
    val latestHeaderOffset by rememberUpdatedState(headerOffset)
    val latestMaxDataLazyIndex by rememberUpdatedState(maxDataLazyIndex)
    val latestSections by rememberUpdatedState(sections)
    val latestProportionalLabelAt by rememberUpdatedState(proportionalLabelAt)

    // Conflated scroll collector avoids coroutine allocation & fighting per pointer move,
    // while ensuring quick flicks right before finger release never lose their final target index.
    LaunchedEffect(adapter) {
        snapshotFlow { pendingScrollIndex.intValue }
            .collect { targetIdx ->
                if (targetIdx >= 0) {
                    executeFastScrollToTarget(adapter, targetIdx)
                }
            }
    }

    LaunchedEffect(isDragging, activeBubbleLabel) {
        if (isDragging && activeBubbleLabel.isNotEmpty()) {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
        }
    }

    val listThumbFraction by remember(adapter) {
        derivedStateOf {
            computeListThumbFraction(
                totalItemsCount = adapter.totalItemsCount,
                visibleItemsCount = adapter.visibleItemsCount,
                firstVisibleItemIndex = adapter.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = adapter.firstVisibleItemScrollOffset,
                firstVisibleItemSizePx = adapter.firstVisibleItemMainAxisSizePx,
                canScrollForward = adapter.canScrollForward,
                canScrollBackward = adapter.canScrollBackward
            )
        }
    }

    val isActivelyScrolling = adapter.isScrollInProgress
    val thumbWidthScale by animateFloatAsState(
        targetValue = if (isDragging) 1.5f else 1f,
        animationSpec = if (isReducedMotion) snap() else spring(stiffness = 700f, dampingRatio = 0.85f),
        label = "fast_scroll_thumb_width"
    )
    val trackAlpha by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = if (isReducedMotion) snap() else ObsidianMotion.PlayerFadeEnterSpring,
        label = "fast_scroll_track_alpha"
    )
    val thumbAlpha by animateFloatAsState(
        targetValue = when {
            isDragging -> 1f
            isActivelyScrolling -> 0.92f
            else -> 0.56f
        },
        animationSpec = if (isReducedMotion) snap() else ObsidianMotion.PlayerFadeEnterSpring,
        label = "fast_scroll_thumb_alpha"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topClearance, bottom = bottomClearance)
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val thumbHeightPx = with(density) { FastScrollThumbHeight.toPx() }.coerceAtMost(trackHeightPx * 0.4f)
        val usableTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)

        val updateDragPosition: (Float) -> Unit = remember(usableTravelPx, thumbHeightPx, adapter) {
            { localY ->
                val rawFrac = ((localY - thumbHeightPx * 0.5f) / usableTravelPx).coerceIn(0f, 1f)
                dragFractionState.floatValue = rawFrac
                val resolved = resolveFastScrollTarget(
                    fraction = rawFrac,
                    totalDataCount = latestItemCount,
                    headerOffset = latestHeaderOffset,
                    maxLazyIndex = latestMaxDataLazyIndex,
                    sections = latestSections,
                    proportionalLabelAt = latestProportionalLabelAt
                )
                pendingScrollIndex.intValue = resolved.lazyIndex
                activeBubbleLabel = resolved.bubbleLabel
                scrollJobHolder[0]?.cancel()
                scrollJobHolder[0] = fastScrollScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    executeFastScrollToTarget(adapter, resolved.lazyIndex)
                }
            }
        }

        // Floating Material 3 Section / Position Indicator Bubble while dragging
        AnimatedVisibility(
            visible = isDragging && activeBubbleLabel.isNotEmpty(),
            enter = if (isReducedMotion) {
                ObsidianMotion.Sheets.ReducedFadeIn
            } else {
                fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                    scaleIn(initialScale = 0.80f, animationSpec = MotionSpec.SpringPop)
            },
            exit = if (isReducedMotion) {
                ObsidianMotion.Sheets.ReducedFadeOut
            } else {
                fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                    scaleOut(targetScale = 0.84f, animationSpec = MotionSpec.SpringMicro)
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 52.dp)
                .graphicsLayer {
                    val f = dragFractionState.floatValue.coerceIn(0f, 1f)
                    val bubbleSizePx = size.height.coerceAtLeast(1f)
                    val thumbCenterY = f * usableTravelPx + thumbHeightPx * 0.5f
                    translationY = (thumbCenterY - bubbleSizePx * 0.5f)
                        .coerceIn(0f, (trackHeightPx - bubbleSizePx).coerceAtLeast(0f))
                }
        ) {
            val isSingleChar = activeBubbleLabel.length <= 2
            Surface(
                shape = if (isSingleChar) CircleShape else ObsidianShapes.Dp18,
                color = colorScheme.primaryContainer,
                contentColor = colorScheme.onPrimaryContainer,
                tonalElevation = 0.dp,
                shadowElevation = if (com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.enableShadowElevation) 4.dp else 0.dp,
                border = BorderStroke(0.75.dp, colorScheme.primary.copy(alpha = 0.30f)),
                modifier = Modifier
                    .then(
                        if (isSingleChar) {
                            Modifier.size(54.dp)
                        } else {
                            Modifier
                                .defaultMinSize(minWidth = 56.dp, minHeight = 46.dp)
                                .widthIn(max = 128.dp)
                        }
                    )
                    .testTag("fast_scroller_bubble")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = if (isSingleChar) Modifier else Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = activeBubbleLabel,
                        color = colorScheme.onPrimaryContainer,
                        fontSize = if (isSingleChar) 22.sp else 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Right-edge >= 48dp accessible fast-scroll touch zone
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(FastScrollTouchWidth)
                .fillMaxHeight()
                .semantics {
                    contentDescription = "Fast scroll navigation track"
                }
                .testTag("fast_scroller_track")
                .pointerInput(usableTravelPx, thumbHeightPx) {
                    val slop = viewConfiguration.touchSlop
                    val verticalSlop = (slop * 0.45f).coerceAtLeast(4f)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pendingScrollIndex.intValue = -1
                        var totalDx = 0f
                        var totalDy = 0f
                        var verticalLocked = false
                        var activePointerId = down.id

                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == activePointerId }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                activePointerId = change.id

                                if (!change.pressed) {
                                    if (verticalLocked) {
                                        change.consume()
                                    }
                                    break
                                }

                                if (change.isConsumed && !verticalLocked) {
                                    break
                                }

                                val delta = change.positionChange()
                                totalDx += delta.x
                                totalDy += delta.y

                                if (!verticalLocked) {
                                    val absX = abs(totalDx)
                                    val absY = abs(totalDy)
                                    if (absX > slop && absX > absY * 1.25f) {
                                        // Let horizontal swipe gestures (card swipe / global tab pager) pass cleanly
                                        break
                                    }
                                    if (absY >= verticalSlop && absY >= absX) {
                                        verticalLocked = true
                                        isDragging = true
                                        change.consume()
                                        updateDragPosition(change.position.y)
                                    }
                                } else {
                                    change.consume()
                                    updateDragPosition(change.position.y)
                                }
                            }
                        } finally {
                            isDragging = false
                            activeBubbleLabel = ""
                            pendingScrollIndex.intValue = -1
                        }
                    }
                }
        ) {
            // Subtle slim track rail visible while dragging
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 6.dp)
                    .width(4.dp)
                    .fillMaxHeight()
                    .graphicsLayer { alpha = trackAlpha }
                    .background(colorScheme.outlineVariant.copy(alpha = 0.35f), CircleShape)
            )

            // Slim Material 3 draggable thumb pill
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 5.dp)
                    .graphicsLayer {
                        val f = if (isDragging) dragFractionState.floatValue else listThumbFraction
                        translationY = f.coerceIn(0f, 1f) * usableTravelPx
                        alpha = thumbAlpha
                        scaleX = thumbWidthScale
                        transformOrigin = TransformOrigin(1f, 0.5f)
                    }
                    .width(4.dp)
                    .height(FastScrollThumbHeight)
                    .background(
                        if (isDragging) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        CircleShape
                    )
                    .testTag("fast_scroller_thumb")
            )
        }
    }
}

internal suspend fun executeFastScrollToTarget(
    adapter: FastScrollAdapter,
    targetIdx: Int
) {
    val count = adapter.totalItemsCount
    if (count <= 0) return
    val clampedIdx = targetIdx.coerceIn(0, count - 1)
    try {
        adapter.scrollToIndex(clampedIdx)
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (_: IllegalStateException) {
        // List may be detaching or mid-layout transition
    } catch (_: IndexOutOfBoundsException) {
        // Dataset shrunk concurrently between snapshot read and layout scroll
    }
}
