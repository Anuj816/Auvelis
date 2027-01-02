package com.anuj.obsidian

import android.app.Activity
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.MutableFloatState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.LocalNavAnimatedVisibilityScope
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val MINI_PLAYER_DOCK_COLLAPSE_RESERVE_DP = 76f

internal fun miniPlayerDockCollapseTarget(isDockCollapsed: Boolean, isExpandedLayout: Boolean): Float =
    if (isDockCollapsed && !isExpandedLayout) 1f else 0f

internal fun miniPlayerDockCollapseTranslationPx(progress: Float, bottomNavOffsetPx: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val offset = if (bottomNavOffsetPx.isFinite()) bottomNavOffsetPx.coerceAtLeast(0f) else 0f
    return p * offset
}

internal fun miniPlayerDockCollapseReserveDp(progress: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return p * MINI_PLAYER_DOCK_COLLAPSE_RESERVE_DP
}

/**
 * Vertical travel (px) the mini-player can be dragged before it fully hands off to the
 * full player. Shared by the drag handler and the scaffold recede layer so the shrink
 * follows the finger continuously.
 */
internal fun miniPlayerExpandTravelPx(maxPx: Float): Float {
    val safeMax = if (maxPx.isFinite()) maxPx.coerceAtLeast(1f) else 1f
    return (safeMax * 0.24f).coerceAtLeast(220f)
}

/** Pull distance where the full sheet starts rising under the finger, before release. */
internal fun miniPlayerConversionTriggerPx(maxPx: Float): Float =
    miniPlayerExpandTravelPx(maxPx) * 0.18f

internal fun miniPlayerExpandProgress(offsetPx: Float, maxPx: Float): Float =
    if (!offsetPx.isFinite() || offsetPx >= 0f) 0f else ((-offsetPx) / miniPlayerExpandTravelPx(maxPx)).coerceIn(0f, 1f)

internal fun shouldOpenFullPlayerFromMiniDrag(offsetPx: Float, velocityY: Float, maxPx: Float): Boolean {
    val openThresholdPx = miniPlayerExpandTravelPx(maxPx) * 0.22f
    return offsetPx <= -openThresholdPx || velocityY <= -350f
}

/**
 * Dedicated Scoped [SharedTransitionLayout] for MiniPlayer <-> FullPlayer continuity.
 * Kept completely separate from Scaffold/HorizontalPager/LazyColumns so scrolling lists
 * incur zero LookaheadScope overhead while preserving 60/120Hz hero morph animations.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun BoxScope.ObsidianSharedPlayerOverlayHost(
    viewModel: ObsidianViewModel,
    context: Context,
    coroutineScope: CoroutineScope,
    density: Density,
    playerTransition: Transition<Boolean>,
    hasCurrentTrack: Boolean,
    isGlobalSearchVisible: Boolean,
    isExpandedLayout: Boolean,
    bottomNavHeightPx: Int,
    unifiedReducedMotion: Boolean,
    maxPx: Float,
    dragCornerShapes: Array<RoundedCornerShape>,
    miniDragOffsetState: MutableFloatState,
    fullSheetDragOffsetState: MutableFloatState,
    miniDragAnimatable: Animatable<Float, AnimationVector1D>,
    fullSheetDragAnimatable: Animatable<Float, AnimationVector1D>,
    predictiveBackProgress: Animatable<Float, AnimationVector1D>,
    miniSnapJobProvider: () -> Job?,
    onUpdateMiniSnapJob: (Job?) -> Unit,
    fullSheetSnapJobProvider: () -> Job?,
    onUpdateFullSheetSnapJob: (Job?) -> Unit,
    dockCollapseProgressProvider: (() -> Float)? = null,
    isDockCollapsed: Boolean = false
) {
    // Set once during a pull when the sheet has started its rise; cleared on drag end.
    val miniConversionStarted = remember { booleanArrayOf(false) }
    SharedTransitionLayout(
        modifier = Modifier.fillMaxSize()
    ) {
        val isReducedPlayerMotion = unifiedReducedMotion
        val isReducedDockMotion = isObsidianReducedMotion()
        // Mornye chrome geometry (fixed, not measured): navBarsPadding is
        // applied on the Box below, so the offset is measured from above
        // the system inset. 91dp resting = 8dp bottom pad + 80dp slot + 3dp
        // miniplayer internal bottom padding. Fold travel (72dp) lands the
        // card bottom exactly on the folded circles' baseline (16dp).
        val bottomNavOffsetDp = if (isExpandedLayout) 12.dp else 91.dp
        val bottomNavOffsetPx = with(density) { 72.dp.toPx() }
        // Fallback only when no shared host progress is supplied (e.g. direct previews);
        // production passes one hoisted animation so the nav bar and mini-player stay in sync.
        val fallbackDockCollapseState = animateFloatAsState(
            targetValue = miniPlayerDockCollapseTarget(isDockCollapsed, isExpandedLayout),
            animationSpec = when {
                isReducedDockMotion -> snap()
                isDockCollapsed -> ObsidianMotion.Navigation.DockCollapseSpring
                else -> ObsidianMotion.Navigation.DockRevealSpring
            },
            label = "mini_player_dock_collapse"
        )

        // 1. Floating MiniPlayer Layer (aligned seamlessly above Bottom Navigation Bar)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = bottomNavOffsetDp),
            contentAlignment = Alignment.BottomCenter
        ) {
            playerTransition.AnimatedVisibility(
                visible = { isFull -> !isFull && hasCurrentTrack && !isGlobalSearchVisible },
                enter = if (isReducedPlayerMotion) {
                    fadeIn(animationSpec = MotionSpec.TweenQuick)
                } else {
                    ObsidianMotion.Player.MiniBarEnter
                },
                exit = if (isReducedPlayerMotion) {
                    fadeOut(animationSpec = MotionSpec.TweenQuick)
                } else {
                    ObsidianMotion.Player.MiniBarExit
                }
            ) {
                CompositionLocalProvider(
                    LocalSharedTransitionScope provides this@SharedTransitionLayout,
                    LocalNavAnimatedVisibilityScope provides this
                ) {
                    ObsidianMiniPlayerSlot(
                        viewModel = viewModel,
                        compact = isDockCollapsed,
                        dockCollapseProgressProvider = dockCollapseProgressProvider
                            ?: { fallbackDockCollapseState.value },
                        bottomNavOffsetPxProvider = { bottomNavOffsetPx },
                        miniDragOffsetProvider = { miniDragOffsetState.floatValue },
                        expandProgressProvider = {
                            miniPlayerExpandProgress(miniDragOffsetState.floatValue, maxPx)
                        },
                        onVerticalDrag = { deltaY ->
                            miniSnapJobProvider()?.cancel()
                            onUpdateMiniSnapJob(null)
                            val curY = miniDragOffsetState.floatValue
                            // 1:1 finger follow upward; only the small downward overshoot past
                            // the dock resists, so the bar never lags behind the thumb.
                            val unclampedY = curY + deltaY
                            val nextY = if (unclampedY > 0f) unclampedY * 0.35f else unclampedY
                            miniDragOffsetState.floatValue = nextY
                                .coerceIn(-miniPlayerExpandTravelPx(maxPx), 28f)
                            // Start the conversion while the finger is still moving: the sheet
                            // rises under the bar instead of popping in only after release.
                            // A release back below the commit threshold reverses it below.
                            if (!miniConversionStarted[0] &&
                                miniDragOffsetState.floatValue <= -miniPlayerConversionTriggerPx(maxPx)
                            ) {
                                miniConversionStarted[0] = true
                                viewModel.showFullPlayer(true)
                            }
                        },
                        onVerticalDragEnd = { velocityY ->
                            val curY = miniDragOffsetState.floatValue
                            val shouldOpen = shouldOpenFullPlayerFromMiniDrag(curY, velocityY, maxPx)
                            val conversionStarted = miniConversionStarted[0]
                            miniConversionStarted[0] = false
                            miniSnapJobProvider()?.cancel()
                            onUpdateMiniSnapJob(null)
                            if (shouldOpen) {
                                // Hold lifted placement coordinate so SharedTransitionLayout launches artwork/title
                                // directly from the user's release height without snapping downward first.
                                if (!conversionStarted) viewModel.showFullPlayer(true)
                            } else {
                                if (conversionStarted) viewModel.showFullPlayer(false)
                                val job = coroutineScope.launch {
                                    miniDragAnimatable.snapTo(curY)
                                    miniDragAnimatable.animateTo(
                                        targetValue = 0f,
                                        initialVelocity = (velocityY * 0.35f).coerceIn(-1800f, 1800f),
                                        animationSpec = MotionSpec.SheetDismissSpring
                                    ) {
                                        miniDragOffsetState.floatValue = value
                                    }
                                }
                                onUpdateMiniSnapJob(job)
                            }
                        },
                        onClosePlayer = {
                            viewModel.stopPlayback()
                            (context as? Activity)?.finishAndRemoveTask()
                        }
                    )
                }
            }
        }

        // 2. Full Screen Player Sheet with Shared Art/Title/Artist Hero Morph & Velocity-Aware Dismiss
        playerTransition.AnimatedVisibility(
            visible = { isFull -> isFull && hasCurrentTrack },
            enter = if (isReducedPlayerMotion) {
                fadeIn(animationSpec = MotionSpec.TweenQuick)
            } else {
                ObsidianMotion.Player.FullSheetEnter
            },
            exit = if (isReducedPlayerMotion) {
                fadeOut(animationSpec = MotionSpec.TweenQuick)
            } else {
                ObsidianMotion.Player.FullSheetExit
            }
        ) {
            CompositionLocalProvider(
                LocalSharedTransitionScope provides this@SharedTransitionLayout,
                LocalNavAnimatedVisibilityScope provides this
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = predictiveBackProgress.value.coerceIn(0f, 1f)
                            if (p > 0.001f) {
                                val s = 1f - 0.08f * p
                                scaleX = s
                                scaleY = s
                                translationY = p * 56.dp.toPx()
                                val shapeIdx = ((p * 28f) / 2f).toInt().coerceIn(0, dragCornerShapes.lastIndex)
                                shape = dragCornerShapes[shapeIdx]
                                clip = true
                            }
                        }
                ) {
                    ObsidianFullPlayerOverlaySlot(
                        viewModel = viewModel,
                        maxPx = maxPx,
                        dragCornerShapes = dragCornerShapes,
                        fullSheetDragOffsetProvider = { fullSheetDragOffsetState.floatValue },
                        onVerticalDrag = { deltaY ->
                            fullSheetSnapJobProvider()?.cancel()
                            onUpdateFullSheetSnapJob(null)
                            val curY = fullSheetDragOffsetState.floatValue
                            val damping = if (curY + deltaY < 0f) 0.18f else 0.92f
                            fullSheetDragOffsetState.floatValue = (curY + deltaY * damping).coerceIn(-48f, maxPx)
                        },
                        onVerticalDragEnd = { velocityY ->
                            val curY = fullSheetDragOffsetState.floatValue
                            val dismissThreshold = (maxPx * 0.18f).coerceAtMost(210f)
                            val shouldDismiss = curY > dismissThreshold || velocityY > 450f
                            fullSheetSnapJobProvider()?.cancel()
                            if (shouldDismiss) {
                                viewModel.showFullPlayer(false)
                                // Decay the held drag offset to zero across the
                                // exit slide (matched 420/0.98 spring) so the two
                                // transforms sum continuously — previously the
                                // held offset stacked on the exit slide and the
                                // sheet teleported at handoff.
                                val job = coroutineScope.launch {
                                    fullSheetDragAnimatable.snapTo(curY)
                                    fullSheetDragAnimatable.animateTo(
                                        targetValue = 0f,
                                        initialVelocity = (velocityY * 0.45f).coerceIn(-2400f, 2400f),
                                        animationSpec = androidx.compose.animation.core.spring(
                                            dampingRatio = 0.98f,
                                            stiffness = 420f
                                        )
                                    ) {
                                        fullSheetDragOffsetState.floatValue = value
                                    }
                                }
                                onUpdateFullSheetSnapJob(job)
                            } else {
                                val job = coroutineScope.launch {
                                    fullSheetDragAnimatable.snapTo(curY)
                                    fullSheetDragAnimatable.animateTo(
                                        targetValue = 0f,
                                        initialVelocity = (velocityY * 0.45f).coerceIn(-2400f, 2400f),
                                        animationSpec = MotionSpec.SheetDismissSpring
                                    ) {
                                        fullSheetDragOffsetState.floatValue = value
                                    }
                                }
                                onUpdateFullSheetSnapJob(job)
                            }
                        },
                        onClosePlayer = {
                            viewModel.stopPlayback()
                            (context as? Activity)?.finishAndRemoveTask()
                        }
                    )
                }
            }
        }
    }
}
