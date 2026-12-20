package com.anuj.obsidian.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.ObsidianMotion
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Draw-phase-only chrome fade state holder. Animating controls alpha into [alphaState]
 * prevents auto-fade timers and touch wakeups from recomposing FullPlayerSheet or its decks.
 */
@Stable
internal class FullPlayerChromeFadeState {
    val alphaState = mutableFloatStateOf(1f)
    val interactionSignals = MutableSharedFlow<Unit>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit(Unit) }
    val lastTouchEmitMs = longArrayOf(0L)
    @Volatile
    var isFaded: Boolean = false

    fun notifyInteraction() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTouchEmitMs[0] >= 250L || isFaded) {
            lastTouchEmitMs[0] = now
            isFaded = false
            interactionSignals.tryEmit(Unit)
        }
    }
}

@Composable
internal fun FullPlayerChromeFadeEffect(
    chromeFadeState: FullPlayerChromeFadeState,
    fadeEnabled: Boolean,
    fadeOpacity: Float,
    isPlaying: Boolean,
    anyOverlaySheetOpen: Boolean,
    isReducedMotion: Boolean,
    showMoreToolsState: State<Boolean>
) {
    val alphaAnim = remember { Animatable(1f) }
    val latestFadeOpacity by rememberUpdatedState(fadeOpacity.coerceIn(0.08f, 0.90f))

    LaunchedEffect(fadeEnabled, isPlaying, anyOverlaySheetOpen, isReducedMotion) {
        snapshotFlow { showMoreToolsState.value }
            .collectLatest { toolsOpen ->
                if (fadeEnabled && isPlaying && !anyOverlaySheetOpen && !toolsOpen && !isReducedMotion) {
                    chromeFadeState.interactionSignals.tryEmit(Unit)
                    chromeFadeState.interactionSignals.collectLatest {
                        chromeFadeState.isFaded = false
                        if (alphaAnim.value < 0.999f) {
                            alphaAnim.animateTo(
                                targetValue = 1f,
                                animationSpec = ObsidianMotion.Player.ControlsFadeTween
                            ) {
                                chromeFadeState.alphaState.floatValue = value
                            }
                        } else {
                            chromeFadeState.alphaState.floatValue = 1f
                        }
                        delay(3600L)
                        chromeFadeState.isFaded = true
                        alphaAnim.animateTo(
                            targetValue = latestFadeOpacity,
                            animationSpec = ObsidianMotion.Player.ControlsFadeTween
                        ) {
                            chromeFadeState.alphaState.floatValue = value
                        }
                    }
                } else {
                    chromeFadeState.isFaded = false
                    if (alphaAnim.value < 0.999f) {
                        alphaAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = ObsidianMotion.Player.ControlsFadeTween
                        ) {
                            chromeFadeState.alphaState.floatValue = value
                        }
                    } else {
                        chromeFadeState.alphaState.floatValue = 1f
                    }
                }
            }
    }
}

@Composable
internal fun FullPlayerBackHandlerEffect(
    anyModalSheetOpen: Boolean,
    showInlineQueue: Boolean,
    showInlineLyrics: Boolean,
    showMoreToolsState: State<Boolean>,
    onCloseModals: () -> Unit,
    onCloseInlineQueue: () -> Unit,
    onCloseInlineLyrics: () -> Unit,
    onCloseMoreTools: () -> Unit
) {
    val hasInternalBackTarget = anyModalSheetOpen || showInlineQueue || showInlineLyrics || showMoreToolsState.value
    if (hasInternalBackTarget) {
        BackHandler {
            when {
                anyModalSheetOpen -> onCloseModals()
                showInlineQueue -> onCloseInlineQueue()
                showInlineLyrics -> onCloseInlineLyrics()
                showMoreToolsState.value -> onCloseMoreTools()
            }
        }
    }
}

@Immutable
internal data class FullPlayerLayoutMetrics(
    val isLandscape: Boolean,
    val isUltraCompactHeight: Boolean,
    val isCompactHeight: Boolean,
    val isNarrowWidth: Boolean,
    val isTabletWidth: Boolean,
    val isShortLandscape: Boolean,
    val needsVerticalScrollFallback: Boolean,
    val titleFontSize: TextUnit,
    val subtitleFontSize: TextUnit,
    val playBtnSize: Dp,
    val playIconSize: Dp,
    val sideBtnSize: Dp,
    val sideIconSize: Dp,
    val waveformHeight: Dp,
    val showInlineLyricTicker: Boolean,
    val horizontalPadding: Dp,
    val contentMaxWidth: Dp
)

internal fun computeFullPlayerLayoutMetrics(
    availableWidth: Dp,
    availableHeight: Dp
): FullPlayerLayoutMetrics {
    val isLandscape = availableWidth > availableHeight
    val isShortLandscape = isLandscape && availableHeight < 420.dp
    val isUltraCompactHeight = !isLandscape && availableHeight < 580.dp
    val isCompactHeight = !isLandscape && availableHeight < 680.dp
    val isNarrowWidth = availableWidth < 360.dp
    val isTabletWidth = availableWidth >= 600.dp
    val needsVerticalScrollFallback = !isLandscape && availableHeight < 410.dp

    return if (isLandscape) {
        FullPlayerLayoutMetrics(
            isLandscape = true,
            isUltraCompactHeight = false,
            isCompactHeight = isShortLandscape,
            isNarrowWidth = false,
            isTabletWidth = isTabletWidth,
            isShortLandscape = isShortLandscape,
            needsVerticalScrollFallback = false,
            titleFontSize = if (isShortLandscape) 17.sp else 20.sp,
            subtitleFontSize = if (isShortLandscape) 11.5.sp else 12.5.sp,
            playBtnSize = if (isShortLandscape) 74.dp else 88.dp,
            playIconSize = if (isShortLandscape) 34.dp else 40.dp,
            sideBtnSize = if (isShortLandscape) 52.dp else 62.dp,
            sideIconSize = if (isShortLandscape) 26.dp else 30.dp,
            waveformHeight = if (isShortLandscape) 48.dp else 52.dp,
            showInlineLyricTicker = availableHeight >= 350.dp,
            horizontalPadding = if (isTabletWidth) 20.dp else 12.dp,
            contentMaxWidth = 1040.dp
        )
    } else {
        FullPlayerLayoutMetrics(
            isLandscape = false,
            isUltraCompactHeight = isUltraCompactHeight,
            isCompactHeight = isCompactHeight,
            isNarrowWidth = isNarrowWidth,
            isTabletWidth = isTabletWidth,
            isShortLandscape = false,
            needsVerticalScrollFallback = needsVerticalScrollFallback,
            titleFontSize = when {
                isUltraCompactHeight -> 18.sp
                isCompactHeight -> 20.sp
                else -> 23.sp
            },
            subtitleFontSize = if (isUltraCompactHeight) 12.5.sp else 13.5.sp,
            playBtnSize = when {
                isUltraCompactHeight -> 62.dp
                isCompactHeight -> 68.dp
                else -> 76.dp
            },
            playIconSize = when {
                isUltraCompactHeight -> 28.dp
                isCompactHeight -> 32.dp
                else -> 36.dp
            },
            sideBtnSize = if (isCompactHeight) 48.dp else 54.dp,
            sideIconSize = if (isCompactHeight) 24.dp else 26.dp,
            waveformHeight = 48.dp,
            showInlineLyricTicker = !isUltraCompactHeight,
            horizontalPadding = when {
                isTabletWidth -> 20.dp
                isNarrowWidth -> 8.dp
                else -> 12.dp
            },
            contentMaxWidth = 600.dp
        )
    }
}
