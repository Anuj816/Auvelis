package com.anuj.obsidian.ui.animation

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Single app-wide reduced-motion signal.
 * True whenever the user disables system animations (ANIMATOR_DURATION_SCALE == 0f)
 * or DevicePerformanceManager selects a reduced-motion performance budget.
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun rememberObsidianReducedMotion(): Boolean {
    val context = LocalContext.current
    val budgetReducedMotion by remember {
        DevicePerformanceManager.budgetFlow
            .map { it.isReducedMotion }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = DevicePerformanceManager.currentBudget.isReducedMotion)
    var systemAnimationsOff by remember(context) {
        mutableStateOf(
            runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) == 0f
            }.getOrDefault(false)
        )
    }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                systemAnimationsOff = runCatching {
                    Settings.Global.getFloat(
                        resolver,
                        Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f
                    ) == 0f
                }.getOrDefault(false)
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer
            )
        }
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }
    return systemAnimationsOff || budgetReducedMotion
}

/**
 * Unified reduced-motion reader honoring both Accessibility [LocalReducedMotion] and
 * [DevicePerformanceManager] thermal/hardware budgets.
 */
@Composable
fun isObsidianReducedMotion(): Boolean =
    LocalReducedMotion.current || DevicePerformanceManager.currentBudget.isReducedMotion

/**
 * Unified Obsidian Motion System.
 *
 * Organized into 7 intent-driven categories tuned for 60Hz & 120Hz panels:
 * - [Micro]: Button presses, icon pops, favorite bursts, liquid switches, color shifts
 * - [Component]: Cards, play morph, chips, tabs, expandable panels
 * - [Navigation]: Bottom nav lens physics, edge-zoom pages, header transitions
 * - [Player]: Mini↔Full hero morphs, ambient backdrop, artwork breathing, controls fade
 * - [Continuous]: Lifecycle-gated spinners, live EQ bars, shimmer, vinyl platter
 * - [Gesture]: Zero-delay drag release springs, carousel snaps, sheet dismiss
 * - [Sheets]: Bottom sheets, modal dialogs, overlays, inline lyrics motion tokens
 */
object ObsidianMotion {

    object Micro {
        val PressScale: SpringSpec<Float> = spring(
            dampingRatio = 0.82f,
            stiffness = 620f,
            visibilityThreshold = 0.0004f
        )
        val IconPop: SpringSpec<Float> = spring(
            dampingRatio = 0.68f,
            stiffness = 540f,
            visibilityThreshold = 0.0004f
        )
        val FavoriteBurst: SpringSpec<Float> = spring(
            dampingRatio = 0.54f,
            stiffness = 460f,
            visibilityThreshold = 0.0005f
        )
        val SwitchLiquid: SpringSpec<Float> = spring(
            dampingRatio = 0.78f,
            stiffness = 440f,
            visibilityThreshold = 0.0002f
        )
        val SwitchReduced: SpringSpec<Float> = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 760f,
            visibilityThreshold = 0.001f
        )
        val SwitchPress: SpringSpec<Float> = spring(
            dampingRatio = 0.74f,
            stiffness = 600f,
            visibilityThreshold = 0.0002f
        )
        val ColorShift: SpringSpec<Color> = spring(
            dampingRatio = 0.92f,
            stiffness = 420f
        )
        val ChevronRotate: SpringSpec<Float> = spring(
            dampingRatio = 0.85f,
            stiffness = 420f,
            visibilityThreshold = 0.25f
        )
        val QuickFadeTween: TweenSpec<Float> = tween(durationMillis = 120, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
    }

    object Component {
        val PlayButtonMorph: SpringSpec<Dp> = spring(
            dampingRatio = 0.74f,
            stiffness = 460f,
            visibilityThreshold = 0.2.dp
        )
        val Smooth: SpringSpec<Float> = spring(
            dampingRatio = 0.88f,
            stiffness = 480f,
            visibilityThreshold = 0.0004f
        )
        val SmoothDp: SpringSpec<Dp> = spring(
            dampingRatio = 0.88f,
            stiffness = 480f,
            visibilityThreshold = 0.2.dp
        )
        val Bouncy: SpringSpec<Float> = spring(
            dampingRatio = 0.74f,
            stiffness = 490f,
            visibilityThreshold = 0.0004f
        )
        val TabTransition: AnimationSpec<Float> = spring(
            dampingRatio = 0.92f,
            stiffness = 560f,
            visibilityThreshold = 0.0005f
        )
        val ExpandVerticalSpring: SpringSpec<IntSize> = spring(
            dampingRatio = 0.88f,
            stiffness = 460f,
            visibilityThreshold = IntSize(1, 1)
        )
        val ShrinkVerticalSpring: SpringSpec<IntSize> = spring(
            dampingRatio = 1.0f,
            stiffness = 520f,
            visibilityThreshold = IntSize(1, 1)
        )
        val BadgeEnter: EnterTransition = fadeIn(tween(160, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)))
        val BadgeExit: ExitTransition = fadeOut(tween(120, easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)))
    }

    object Navigation {
        val LensSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.74f,
            stiffness = 430f,
            visibilityThreshold = 0.0005f
        )
        val LensReducedSpring: SpringSpec<Float> = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 640f,
            visibilityThreshold = 0.002f
        )
        // Critical damping: dock collapse/reveal share one progress value between the nav
        // bar and mini-player, so neither may overshoot outside 0..1.
        val DockCollapseSpring: SpringSpec<Float> = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 620f,
            visibilityThreshold = 0.0005f
        )
        val DockRevealSpring: SpringSpec<Float> = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 420f,
            visibilityThreshold = 0.0005f
        )
        val LensInflateSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.68f,
            stiffness = 460f,
            visibilityThreshold = 0.0005f
        )
        val TabPressSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.64f,
            stiffness = 660f,
            visibilityThreshold = 0.0005f
        )
        val ScrollSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.84f,
            stiffness = 360f,
            visibilityThreshold = 0.5f
        )
        val EdgeZoomSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.66f,
            stiffness = 460f,
            visibilityThreshold = 0.0005f
        )
        val OrbPopSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.62f,
            stiffness = 560f,
            visibilityThreshold = 0.0005f
        )
        val PageSwitchSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.90f,
            stiffness = 300f,
            visibilityThreshold = 0.0005f
        )
        val LensBloomTween: TweenSpec<Float> = tween(
            durationMillis = 155,
            easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
        )
        val LensAlphaTween: TweenSpec<Float> = tween(
            durationMillis = 150,
            easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        )
        val OrbTintTween: TweenSpec<Color> = tween(
            durationMillis = 140,
            easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
        )
        val TabTintTween: TweenSpec<Color> = tween(
            durationMillis = 120,
            easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
        )
        val HeaderTitleEnter: EnterTransition =
            fadeIn(tween(170, easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f))) +
                scaleIn(
                    initialScale = 0.94f,
                    transformOrigin = TransformOrigin(0f, 0.5f),
                    animationSpec = PageSwitchSpring
                )
        val HeaderTitleExit: ExitTransition =
            fadeOut(tween(100, easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f))) +
                scaleOut(
                    targetScale = 0.96f,
                    transformOrigin = TransformOrigin(0f, 0.5f),
                    animationSpec = tween(100)
                )
    }

    object Player {
        val FractionSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.90f,
            stiffness = 300f,
            visibilityThreshold = 0.0005f
        )
        val ScaleSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.88f,
            stiffness = 320f,
            visibilityThreshold = 0.0005f
        )
        val ArtworkPlayScaleSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.76f,
            stiffness = 360f,
            visibilityThreshold = 0.0005f
        )
        val HeroSwitchSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.86f,
            stiffness = 340f,
            visibilityThreshold = 0.0005f
        )
        val FadeEnterSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.94f,
            stiffness = 520f,
            visibilityThreshold = 0.002f
        )
        val FadeExitSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.96f,
            stiffness = 620f,
            visibilityThreshold = 0.002f
        )
        // Snappier flight than the original 390 stiffness: the mini-player <-> full-player
        // artwork morph read as slow ("slowly goes inside / slowly comes in center").
        val HeroRectSpring: SpringSpec<Rect> = spring(
            dampingRatio = 0.86f,
            stiffness = 470f,
            visibilityThreshold = Rect(0.5f, 0.5f, 0.5f, 0.5f)
        )
        val HeroTextRectSpring: SpringSpec<Rect> = spring(
            dampingRatio = 0.88f,
            stiffness = 500f,
            visibilityThreshold = Rect(0.5f, 0.5f, 0.5f, 0.5f)
        )
        val InlineQueueHeroRectSpring: SpringSpec<Rect> = spring(
            dampingRatio = 0.84f,
            stiffness = 430f,
            visibilityThreshold = Rect(0.5f, 0.5f, 0.5f, 0.5f)
        )
        val NonArtScaleSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.88f,
            stiffness = 400f,
            visibilityThreshold = 0.0005f
        )
        val NonArtSlideOffsetSpring: SpringSpec<IntOffset> = spring(
            dampingRatio = 0.88f,
            stiffness = 430f,
            visibilityThreshold = IntOffset(1, 1)
        )
        val SharedTextFadeEnter: TweenSpec<Float> = tween(
            durationMillis = 150,
            easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
        )
        val SharedTextFadeExit: TweenSpec<Float> = tween(
            durationMillis = 95,
            easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
        )
        val NonArtFadeEnter: TweenSpec<Float> = tween(
            durationMillis = 185,
            delayMillis = 35,
            easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
        )
        val NonArtFadeExit: TweenSpec<Float> = tween(
            durationMillis = 95,
            easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
        )
        // MiniPlayer yields upward as the full sheet opens; on collapse it rises back into the dock
        // while the sheet settles down, so both layers share one vertical gesture language.
        // The mini bar grows upward into the rising sheet (and settles back into the dock on
        // collapse), so the two layers read as one surface turning into the full player.
        // Fewer competing transforms: fade plus a dock-anchored scale only, so the bar never
        // fights the sheet's slide and cannot jump between two animated positions.
        val MiniBarEnter: EnterTransition = fadeIn(
            animationSpec = spring(
                dampingRatio = 0.90f,
                stiffness = 340f,
                visibilityThreshold = 0.001f
            )
        ) +
            scaleIn(
                // Grows out of the dock edge as the sheet folds back down into it.
                // Specs mirror the sheet exit (420/0.98 slide, 420/0.95 scale to
                // 0.97) so the handoff is one continuous transform, no skip.
                initialScale = 0.97f,
                animationSpec = spring(
                    dampingRatio = 0.95f,
                    stiffness = 420f,
                    visibilityThreshold = 0.001f
                ),
                transformOrigin = TransformOrigin(0.5f, 1f)
            )
        val MiniBarExit: ExitTransition = fadeOut(
            animationSpec = spring(
                dampingRatio = 0.90f,
                stiffness = 340f,
                visibilityThreshold = 0.001f
            )
        )
        // The full sheet rides up from the mini-player dock to the top in one spring, like the
        // reference recording: no crossfade, the handle leads and the home stays visible above.
        // Snappier stiffness keeps the travel under ~0.6s so fewer full-sheet frames are drawn.
        val FullSheetEnter: EnterTransition = slideInVertically(
            animationSpec = spring(
                dampingRatio = 0.90f,
                stiffness = 340f,
                visibilityThreshold = IntOffset(1, 1)
            ),
            initialOffsetY = { fullHeight -> (fullHeight * 0.90f).toInt() }
        ) + scaleIn(
            // Mirror of the exit scaleOut so open/close are exact reverses.
            initialScale = 0.97f,
            animationSpec = spring(dampingRatio = 0.95f, stiffness = 420f),
            transformOrigin = TransformOrigin(0.5f, 1f)
        )
        val FullSheetExit: ExitTransition = slideOutVertically(
            animationSpec = spring(
                dampingRatio = 0.98f,
                stiffness = 420f,
                visibilityThreshold = IntOffset(1, 1)
            ),
            targetOffsetY = { fullHeight -> fullHeight }
        ) + scaleOut(
            // Shrinks toward the dock while sliding away, so a back/dismiss tap reads as
            // the sheet folding back into the mini player.
            targetScale = 0.97f,
            animationSpec = spring(dampingRatio = 0.95f, stiffness = 420f),
            transformOrigin = TransformOrigin(0.5f, 1f)
        )
        val AmbientBackdropTween: TweenSpec<Float> = tween(
            durationMillis = 190,
            easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        )
        val ControlsFadeTween: TweenSpec<Float> = tween(
            durationMillis = 360,
            easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        )
        // Superfast adaptation: palette lands in ~220ms so a song change
        // recolors the player almost immediately (still a glide, not a cut).
        val ColorExtractTween: TweenSpec<Color> = tween(
            durationMillis = 220,
            easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        )
    }

    object Continuous {
        val EqualizerLoopSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
            animation = tween(durationMillis = 720, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        )
        val ShimmerLoopSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)),
            repeatMode = RepeatMode.Restart
        )
        val SpinnerRotationSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
        val SpinnerSweepSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        )
        val SlowSpinSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    }

    object Gesture {
        val SettlingSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.82f,
            stiffness = 520f,
            visibilityThreshold = 0.5f
        )
        val CarouselSnapSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.82f,
            stiffness = 480f,
            visibilityThreshold = 0.5f
        )
        val CarouselBounceSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.70f,
            stiffness = 500f,
            visibilityThreshold = 0.5f
        )
        val SheetDismissSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.86f,
            stiffness = 440f,
            visibilityThreshold = 0.5f
        )
    }

    object Sheets {
        val ReducedFadeIn: EnterTransition = fadeIn(tween(110))
        val ReducedFadeOut: ExitTransition = fadeOut(tween(90))
        val OnboardingCardSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.84f,
            stiffness = 460f,
            visibilityThreshold = 0.0008f
        )
        val PopupTooltipEnter: EnterTransition =
            fadeIn(animationSpec = Player.FadeEnterSpring) +
                scaleIn(
                    initialScale = 0.92f,
                    animationSpec = Component.Bouncy
                ) +
                slideInVertically(
                    animationSpec = spring(
                        dampingRatio = 0.84f,
                        stiffness = 480f,
                        visibilityThreshold = IntOffset(1, 1)
                    ),
                    initialOffsetY = { fullHeight -> (fullHeight * 0.22f).toInt() }
                )
        val PopupTooltipExit: ExitTransition =
            fadeOut(animationSpec = Player.FadeExitSpring) +
                scaleOut(
                    targetScale = 0.94f,
                    animationSpec = Component.Smooth
                ) +
                slideOutVertically(
                    animationSpec = spring(
                        dampingRatio = 0.90f,
                        stiffness = 520f,
                        visibilityThreshold = IntOffset(1, 1)
                    ),
                    targetOffsetY = { fullHeight -> (fullHeight * 0.16f).toInt() }
                )
    }

    object Lyrics {
        val GlideEasing: Easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
        val RowSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.86f,
            stiffness = 220f,
            visibilityThreshold = 0.0005f
        )
        val FocusSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.88f,
            stiffness = 260f,
            visibilityThreshold = 0.0005f
        )
        val ScrollSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.92f,
            stiffness = 170f,
            visibilityThreshold = 0.5f
        )
        val SettleSpring: SpringSpec<Float> = spring(
            dampingRatio = 0.94f,
            stiffness = 260f,
            visibilityThreshold = 0.5f
        )
    }

    // Backwards-compatible aliases pointing directly into categorized motion tokens
    val PlayerFractionSpring: SpringSpec<Float> = Player.FractionSpring
    val PlayerScaleSpring: SpringSpec<Float> = Player.ScaleSpring
    val ArtworkPlayScaleSpring: SpringSpec<Float> = Player.ArtworkPlayScaleSpring
    val HeroSwitchSpring: SpringSpec<Float> = Player.HeroSwitchSpring
    val PlayerFadeEnterSpring: SpringSpec<Float> = Player.FadeEnterSpring
    val PlayerFadeExitSpring: SpringSpec<Float> = Player.FadeExitSpring

    val GestureSettlingSpring: SpringSpec<Float> = Gesture.SettlingSpring
    val CarouselSnapSpring: SpringSpec<Float> = Gesture.CarouselSnapSpring
    val CarouselBounceSpring: SpringSpec<Float> = Gesture.CarouselBounceSpring

    val SwitchLiquidSpring: SpringSpec<Float> = Micro.SwitchLiquid
    val SwitchReducedSpring: SpringSpec<Float> = Micro.SwitchReduced
    val SwitchPressSpring: SpringSpec<Float> = Micro.SwitchPress

    val LiquidNavLensSpring: SpringSpec<Float> = Navigation.LensSpring
    val LiquidEdgeZoomSpring: SpringSpec<Float> = Navigation.EdgeZoomSpring
    val LiquidOrbPopSpring: SpringSpec<Float> = Navigation.OrbPopSpring
    val LiquidPageSwitchSpring: SpringSpec<Float> = Navigation.PageSwitchSpring
}

object MotionSpec {
    const val DurationQuick: Int = 120
    const val DurationStandard: Int = 185
    const val DurationExpressive: Int = 240

    val EasingStandard: Easing = FastOutSlowInEasing
    val EasingEmphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EasingTabFluid: Easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
    val EasingEmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EasingEmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    const val TrackCrossfadeDurationMs: Int = 240

    val TabTransitionSpec: AnimationSpec<Float> = ObsidianMotion.Component.TabTransition

    val SpringSmooth: SpringSpec<Float> = ObsidianMotion.Component.Smooth
    val SpringSmoothDp: SpringSpec<Dp> = ObsidianMotion.Component.SmoothDp
    val SpringMicro: SpringSpec<Float> = ObsidianMotion.Micro.PressScale
    val SheetDismissSpring: SpringSpec<Float> = ObsidianMotion.Gesture.SheetDismissSpring
    val SpringBouncy: SpringSpec<Float> = ObsidianMotion.Component.Bouncy
    val SpringPop: SpringSpec<Float> = ObsidianMotion.Micro.IconPop
    val SpringProgress: SpringSpec<Float> = spring(
        dampingRatio = 0.90f,
        stiffness = 360f,
        visibilityThreshold = 0.0008f
    )
    val SpringColor: SpringSpec<Color> = ObsidianMotion.Micro.ColorShift

    val SpringHeroIntOffset: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.86f,
        stiffness = 480f,
        visibilityThreshold = IntOffset(1, 1)
    )
    val SpringSmoothIntOffset: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.86f,
        stiffness = 520f,
        visibilityThreshold = IntOffset(1, 1)
    )
    val SpringExpressiveIntOffset: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.82f,
        stiffness = 480f,
        visibilityThreshold = IntOffset(1, 1)
    )
    val SpringHeroIntSize: SpringSpec<IntSize> = spring(
        dampingRatio = 0.86f,
        stiffness = 460f,
        visibilityThreshold = IntSize(1, 1)
    )
    val SpringExpandIntSize: SpringSpec<IntSize> = spring(
        dampingRatio = 0.86f,
        stiffness = 500f,
        visibilityThreshold = IntSize(1, 1)
    )

    val TweenQuick: TweenSpec<Float> = ObsidianMotion.Micro.QuickFadeTween
    val TweenStandard: TweenSpec<Float> = tween(durationMillis = DurationStandard, easing = EasingEmphasized)
    val TweenTrackCrossfade: TweenSpec<Float> = tween(durationMillis = TrackCrossfadeDurationMs, easing = EasingEmphasizedDecelerate)

    val EqualizerLoopSpec: InfiniteRepeatableSpec<Float> = ObsidianMotion.Continuous.EqualizerLoopSpec
    val ShimmerLoopSpec: InfiniteRepeatableSpec<Float> = ObsidianMotion.Continuous.ShimmerLoopSpec

    fun <T> tweenQuick(durationMillis: Int = DurationQuick, easing: Easing = EasingEmphasized): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = easing)

    fun <T> tweenStandard(durationMillis: Int = DurationStandard, easing: Easing = EasingEmphasized): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = easing)

    fun <T> springSmooth(dampingRatio: Float = 0.88f, stiffness: Float = 420f): SpringSpec<T> =
        spring(dampingRatio = dampingRatio, stiffness = stiffness)

    val NavEnterSlide: EnterTransition =
        fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
            scaleIn(
                initialScale = 0.94f,
                transformOrigin = TransformOrigin(1f, 0.5f),
                animationSpec = ObsidianMotion.LiquidPageSwitchSpring
            ) +
            slideInHorizontally(
                animationSpec = SpringSmoothIntOffset,
                initialOffsetX = { fullWidth -> (fullWidth * 0.09f).toInt() }
            )

    val NavExitSlide: ExitTransition =
        fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
            scaleOut(
                targetScale = 0.95f,
                transformOrigin = TransformOrigin(1f, 0.5f),
                animationSpec = ObsidianMotion.LiquidPageSwitchSpring
            ) +
            slideOutHorizontally(
                animationSpec = SpringSmoothIntOffset,
                targetOffsetX = { fullWidth -> (fullWidth * 0.07f).toInt() }
            )

    val SearchOverlayEnter: EnterTransition =
        fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
            scaleIn(
                initialScale = 0.86f,
                transformOrigin = TransformOrigin(0.90f, 0.94f),
                animationSpec = ObsidianMotion.LiquidPageSwitchSpring
            )

    val SearchOverlayExit: ExitTransition =
        fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
            scaleOut(
                targetScale = 0.88f,
                transformOrigin = TransformOrigin(0.90f, 0.94f),
                animationSpec = ObsidianMotion.LiquidPageSwitchSpring
            )

    val OverlaySheetEnter: EnterTransition =
        fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
            slideInVertically(
                animationSpec = SpringHeroIntOffset,
                initialOffsetY = { fullHeight -> (fullHeight * 0.14f).toInt() }
            ) +
            scaleIn(
                initialScale = 0.96f,
                animationSpec = ObsidianMotion.PlayerScaleSpring
            )

    val OverlaySheetExit: ExitTransition =
        fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
            slideOutVertically(
                animationSpec = SpringSmoothIntOffset,
                targetOffsetY = { fullHeight -> (fullHeight * 0.12f).toInt() }
            ) +
            scaleOut(
                targetScale = 0.96f,
                animationSpec = SpringSmooth
            )

    val ModalScaleFadeEnter: EnterTransition =
        fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
            scaleIn(
                initialScale = 0.92f,
                animationSpec = SpringBouncy
            )

    val ModalScaleFadeExit: ExitTransition =
        fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
            scaleOut(
                targetScale = 0.94f,
                animationSpec = SpringSmooth
            )

    val ExpandPanelEnter: EnterTransition =
        fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) +
            expandVertically(animationSpec = SpringExpandIntSize)

    val ExpandPanelExit: ExitTransition =
        fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring) +
            shrinkVertically(animationSpec = SpringExpandIntSize)

    val SnackbarEnter: EnterTransition =
        fadeIn(animationSpec = tween(durationMillis = 160, easing = EasingEmphasizedDecelerate)) +
            slideInVertically(
                animationSpec = SpringSmoothIntOffset,
                initialOffsetY = { fullHeight -> (fullHeight * 0.45f).toInt() }
            )

    val SnackbarExit: ExitTransition =
        fadeOut(animationSpec = tween(durationMillis = 130, easing = EasingEmphasizedAccelerate)) +
            slideOutVertically(
                animationSpec = SpringSmoothIntOffset,
                targetOffsetY = { fullHeight -> (fullHeight * 0.35f).toInt() }
            )
}

/**
 * Computes the deterministic stagger delay (in ms) for a list item at [index].
 * Capped at [maxTotalDelayMs] and disabled for indices outside `1 until maxAnimatedIndex`.
 */
fun computeStaggeredEntranceDelayMs(
    index: Int,
    maxAnimatedIndex: Int = 8,
    stepDelayMs: Long = 18L,
    maxTotalDelayMs: Long = 108L
): Long {
    if (index <= 0 || maxAnimatedIndex <= 1 || index >= maxAnimatedIndex) return 0L
    return (index * stepDelayMs).coerceAtMost(maxTotalDelayMs)
}

/**
 * Lightweight GPU-only staggered list item entrance for initial population and list refreshes.
 * Automatically disabled on reduced-motion or low-end performance budgets, skipped during active
 * fling scrolling, capped cleanly, and remembered with [rememberSaveable] keyed by [index] and
 * [refreshKey] so scrolled rows never replay their entrance unless the list generation refreshes.
 */
@Composable
fun Modifier.staggeredListItemEnter(
    index: Int,
    maxAnimatedIndex: Int = 8,
    refreshKey: Any = 0
): Modifier {
    val budget = DevicePerformanceManager.currentBudget
    val effectiveMax = when (budget.tier) {
        DevicePerformanceTier.HIGH -> maxAnimatedIndex
        DevicePerformanceTier.BALANCED -> minOf(maxAnimatedIndex, 6)
        DevicePerformanceTier.LOW, DevicePerformanceTier.POTATO -> 0
    }
    if (LocalReducedMotion.current ||
        budget.isReducedMotion ||
        effectiveMax <= 0 ||
        index < 0 ||
        index >= effectiveMax
    ) {
        return this
    }
    val saveableKey = remember(index, refreshKey) { "${index}_$refreshKey" }
    var hasEntered by rememberSaveable(saveableKey) {
        mutableStateOf(DevicePerformanceManager.isListScrollingActive)
    }
    if (hasEntered) return this
    val progress = remember(saveableKey) { Animatable(0f) }
    LaunchedEffect(saveableKey) {
        if (DevicePerformanceManager.isListScrollingActive) {
            progress.snapTo(1f)
            hasEntered = true
            return@LaunchedEffect
        }
        val delayMs = computeStaggeredEntranceDelayMs(index = index, maxAnimatedIndex = effectiveMax)
        if (delayMs > 0L) {
            delay(delayMs)
        }
        progress.animateTo(1f, animationSpec = MotionSpec.SpringSmooth)
        hasEntered = true
    }
    return this.graphicsLayer {
        val p = progress.value
        if (p < 0.999f) {
            alpha = p
            translationY = (1f - p) * 12.dp.toPx()
            val s = 0.97f + (0.03f * p)
            scaleX = s
            scaleY = s
        }
    }
}

@Composable
fun Modifier.pressScale(
    scaleDown: Float = 0.95f,
    enabled: Boolean = true,
    shape: Shape? = null,
    onClick: (() -> Unit)? = null
): Modifier {
    val haptic = LocalHapticFeedback.current
    val isReducedMotion = isObsidianReducedMotion()
    if (!enabled || isReducedMotion) {
        val baseModifier = if (shape != null) {
            this.graphicsLayer {
                this.shape = shape
                clip = true
            }
        } else this
        return if (onClick != null) {
            baseModifier.clickable(
                enabled = enabled,
                onClick = {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            )
        } else {
            baseModifier
        }
    }

    val interactionSource = remember { MutableInteractionSource() }
    val scaleAnim = remember { Animatable(1f) }

    LaunchedEffect(interactionSource, enabled, scaleDown, isReducedMotion) {
        var activeAnimJob: Job? = null
        try {
            interactionSource.interactions.collect { interaction ->
                if (isReducedMotion || DevicePerformanceManager.currentBudget.isReducedMotion) {
                    activeAnimJob?.cancel()
                    if (scaleAnim.value != 1f) scaleAnim.snapTo(1f)
                    return@collect
                }
                when (interaction) {
                    is PressInteraction.Press -> {
                        activeAnimJob?.cancel()
                        activeAnimJob = launch {
                            scaleAnim.animateTo(
                                targetValue = scaleDown,
                                animationSpec = MotionSpec.SpringMicro
                            )
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        activeAnimJob?.cancel()
                        activeAnimJob = launch {
                            scaleAnim.animateTo(
                                targetValue = 1f,
                                animationSpec = MotionSpec.SpringMicro
                            )
                        }
                    }
                }
            }
        } finally {
            activeAnimJob?.cancel()
        }
    }

    val baseModifier = this.graphicsLayer {
        val s = scaleAnim.value
        if (s != 1f) {
            scaleX = s
            scaleY = s
        }
        if (shape != null) {
            this.shape = shape
            clip = true
        }
    }

    return if (onClick != null) {
        baseModifier.clickable(
            interactionSource = interactionSource,
            indication = ripple(bounded = shape != null),
            enabled = enabled,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                onClick()
            }
        )
    } else {
        baseModifier
    }
}

fun HapticFeedback.safePerform(
    type: HapticFeedbackType = HapticFeedbackType.TextHandleMove
) {
    try {
        this.performHapticFeedback(type)
    } catch (e: Throwable) {
        android.util.Log.d("ObsidianHaptic", "Haptic feedback unavailable: ${e.message}")
    }
}
