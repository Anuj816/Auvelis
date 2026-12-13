package com.anuj.obsidian.ui.visualizer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.hardwareAccelerated
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Immutable
private data class VisualizerSettingsSlice(
    val fpsLimit: Int,
    val performanceMode: String,
    val masterEnabled: Boolean
)

@Composable
fun ObsidianGpuVisualizer(
    modifier: Modifier = Modifier,
    presetId: Int = 1,
    isPlaying: Boolean = false,
    transitionAlpha: Float = 1f,
    isLibraryScrolling: Boolean = false,
    fadeOpacity: Float = 1f,
    performanceModeOverride: String? = null,
    fpsLimitOverride: Int? = null,
    suspendGlRendering: Boolean = false
) {
    if (transitionAlpha <= 0.001f || fadeOpacity <= 0.001f) {
        return
    }
    val context = LocalContext.current
    val scratchPad = remember { VisualizerScratchPad() }
    val timeState = remember { mutableFloatStateOf(0f) }
    val livePresets by VisualizerLibrary.presetsStateFlow.collectAsStateWithLifecycle()
    val preset = remember(presetId, livePresets) { VisualizerLibrary.getPresetById(presetId) }

    val playerManager = remember { com.anuj.obsidian.ObsidianApplication.getPlayerManagerOrNull() }
    val repository = remember { com.anuj.obsidian.ObsidianApplication.getRepositoryOrNull() }
    val fadeController = remember(playerManager) { playerManager?.getVisualizerFadeController() }
    val animatedOpacityState = remember { mutableFloatStateOf(fadeController?.calculateCurrentOpacity() ?: 1f) }

    val defaultVisSlice = remember { VisualizerSettingsSlice(fpsLimit = 60, performanceMode = "smooth_60", masterEnabled = true) }
    val visSettings by remember(repository) {
        repository?.settings
            ?.map { VisualizerSettingsSlice(it.visualizerFpsLimit, it.visualizerPerformanceMode, it.visualizerMasterEnabled) }
            ?.distinctUntilChanged()
            ?: kotlinx.coroutines.flow.flowOf(defaultVisSlice)
    }.collectAsStateWithLifecycle(
        initialValue = repository?.settings?.value?.let {
            VisualizerSettingsSlice(it.visualizerFpsLimit, it.visualizerPerformanceMode, it.visualizerMasterEnabled)
        } ?: defaultVisSlice
    )
    val fpsLimit = fpsLimitOverride ?: visSettings.fpsLimit
    val rawPerfMode = performanceModeOverride ?: visSettings.performanceMode
    val masterEnabled = visSettings.masterEnabled

    val liveBudget by DevicePerformanceManager.budgetFlow.collectAsStateWithLifecycle()
    val effectiveScrolling = isLibraryScrolling || liveBudget.isListScrolling
    val budget = remember(rawPerfMode, fpsLimit, masterEnabled, effectiveScrolling, liveBudget, context) {
        val tier = DevicePerformanceManager.getDeviceTier(context)
        val req = if (!masterEnabled) "disabled" else rawPerfMode
        DevicePerformanceManager.resolveRenderBudget(
            tier = tier,
            requestedPerformanceMode = req,
            requestedFpsLimit = fpsLimit,
            isScrolling = effectiveScrolling,
            runtimeThrottleLevel = DevicePerformanceManager.runtimeThrottleLevel
        )
    }

    if (budget.effectivePerformanceMode == "disabled") {
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val isAppForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    // Non-blocking lookup on UI thread; never parse .milk text synchronously during composition
    val parsedPreset = remember(presetId, livePresets) {
        VisualizerLibrary.getParsedPresetFast(presetId)
    }
    val isMilkdropCategory = preset.category == VisualizerCategory.OBSIDIAN_MILKDROP
    val milkEngine = remember(isMilkdropCategory, parsedPreset) {
        if (isMilkdropCategory) {
            resolveMilkdropEngine(parsedPreset, ProjectMNative.isLoaded)
        } else {
            null
        }
    }

    // Off-main-thread IR lookup strictly for built-in ID-only GPU demo presets
    val builtinPresetIR by produceState<MilkPresetIR?>(
        initialValue = if (milkEngine == MilkdropRenderEngine.BUILTIN_GPU_DEMO) parsedPreset?.presetIR else null,
        key1 = presetId,
        key2 = milkEngine
    ) {
        value = if (milkEngine == MilkdropRenderEngine.BUILTIN_GPU_DEMO) {
            parsedPreset?.presetIR ?: withContext(Dispatchers.Default) {
                MilkdropPresetLibrary.getPresetIRById(presetId)
            }
        } else {
            null
        }
    }

    val isActivelyVisible = isAppForeground && transitionAlpha > 0.001f && fadeOpacity > 0.001f

    // Smooth visualizer enter opacity using MotionSpec.SpringSmooth (respects reduced motion)
    val smoothEnterOpacityState = animateFloatAsState(
        targetValue = if (isActivelyVisible) (transitionAlpha * fadeOpacity).coerceIn(0f, 1f) else 0f,
        animationSpec = if (budget.isReducedMotion) snap() else MotionSpec.SpringSmooth,
        label = "visualizer_enter_opacity"
    )

    val visualizerRenderActive = isActivelyVisible && !suspendGlRendering

    DisposableEffect(visualizerRenderActive) {
        if (visualizerRenderActive) {
            AudioAnalysisEngine.acquireVisualizerConsumer()
        }
        onDispose {
            if (visualizerRenderActive) {
                AudioAnalysisEngine.releaseVisualizerConsumer()
            }
        }
    }

    val reusableSnapshot = remember { VisualizerSnapshot.createScratch() }
    val reusableAudioState = remember { VisualizationState.createScratch() }

    LaunchedEffect(isPlaying, visualizerRenderActive, isMilkdropCategory, budget, fadeController) {
        if (visualizerRenderActive) {
            if (isMilkdropCategory) {
                val pollMs = if (!isPlaying || budget.isReducedMotion) 250L else 120L
                while (isActive) {
                    if (fadeController != null) {
                        if (fadeController.getFadeMode() != VisualizerFadeController.FadeMode.DISABLED) {
                            HardwareVisualizerBuffer.readSnapshotInto(reusableSnapshot)
                            fadeController.updateAudioLevels(reusableSnapshot.bassEnergy, reusableSnapshot.midEnergy, reusableSnapshot.trebleEnergy)
                        }
                        val nextOpacity = fadeController.calculateCurrentOpacity().coerceIn(0f, 1.0f)
                        if (kotlin.math.abs(nextOpacity - animatedOpacityState.floatValue) >= 0.008f) {
                            animatedOpacityState.floatValue = nextOpacity
                        }
                    }
                    delay(pollMs)
                }
            } else {
                var lastFrame = withFrameNanos { it }
                val minFrameNanos = if (isPlaying) budget.minFrameNanos else 50_000_000L

                while (isActive) {
                    if (DevicePerformanceManager.isListScrollingActive || DevicePerformanceManager.isSheetAnimatingActive) {
                        delay(64L)
                        lastFrame = withFrameNanos { it }
                        continue
                    }
                    var sleepMs = 0L
                    withFrameNanos { frameTime ->
                        val elapsed = frameTime - lastFrame
                        if (minFrameNanos == 0L || elapsed >= minFrameNanos - 1_500_000L) {
                            val dt = (elapsed / 1_000_000_000f).coerceIn(0f, 0.1f)
                            val speedMult = if (isPlaying) 16.6667f else 6.0f
                            timeState.floatValue = (timeState.floatValue + dt * speedMult) % 10000f
                            lastFrame = frameTime

                            if (fadeController != null) {
                                if (fadeController.getFadeMode() != VisualizerFadeController.FadeMode.DISABLED) {
                                    HardwareVisualizerBuffer.readSnapshotInto(reusableSnapshot)
                                    fadeController.updateAudioLevels(reusableSnapshot.bassEnergy, reusableSnapshot.midEnergy, reusableSnapshot.trebleEnergy)
                                }
                                val nextOpacity = fadeController.calculateCurrentOpacity().coerceIn(0f, 1.0f)
                                if (kotlin.math.abs(nextOpacity - animatedOpacityState.floatValue) >= 0.008f) {
                                    animatedOpacityState.floatValue = nextOpacity
                                }
                            }
                            if (minFrameNanos > 0L) {
                                sleepMs = ((minFrameNanos - 4_000_000L) / 1_000_000L).coerceAtLeast(0L)
                            }
                        } else {
                            val remaining = minFrameNanos - elapsed
                            sleepMs = ((remaining - 3_000_000L) / 1_000_000L).coerceAtLeast(0L)
                        }
                    }
                    if (sleepMs > 0L) {
                        delay(sleepMs)
                    }
                }
            }
        } else {
            animatedOpacityState.floatValue = fadeController?.calculateCurrentOpacity()?.coerceIn(0f, 1.0f) ?: 1f
        }
    }

    // Pre-allocated telemetry object for zero-GC bridging to built-in GPU demo canvas
    val reusableTelemetry = remember { AudioTelemetrySnapshot() }

    val scrimBaseColor = com.anuj.obsidian.ui.theme.ObsidianTheme.colors.background

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        when {
            milkEngine == MilkdropRenderEngine.PROJECTM_NATIVE -> {
                ProjectMVisualizer(
                    modifier = Modifier.fillMaxSize(),
                    isPlaying = visualizerRenderActive,
                    presetPath = parsedPreset?.sourceFile?.absolutePath,
                    presetContent = parsedPreset?.rawMilkContent,
                    smoothPresetTransition = !budget.isReducedMotion,
                    performanceMode = budget.effectivePerformanceMode,
                    fpsLimit = if (isPlaying) budget.targetFps else 24,
                    presetName = parsedPreset?.name ?: preset.name,
                    allowGpuFallback = false,
                    isGlSuspended = suspendGlRendering || !isActivelyVisible,
                    onFallbackRequired = {
                        android.util.Log.w(
                            "ObsidianGpuVisualizer",
                            "Native projectM reported failure for file-backed preset=${parsedPreset?.name ?: preset.name}; showing unavailable placeholder"
                        )
                    }
                )
                // GLSurfaceView renders to a separate hardware SurfaceFlinger layer behind the
                // Activity window and punches a transparent hole in the View hierarchy.
                // Drawing a translucent theme-background scrim directly above the hole inside the
                // Activity window buffer blends the hardware GL surface smoothly at the target alpha.
                androidx.compose.foundation.layout.Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val raw = smoothEnterOpacityState.value * animatedOpacityState.floatValue.coerceIn(0f, 1f)
                            val visAlpha = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0.85f
                            val scrimAlpha = (1f - visAlpha).coerceIn(0f, 1f)
                            if (scrimAlpha > 0.001f) {
                                drawRect(color = scrimBaseColor.copy(alpha = scrimAlpha))
                            }
                        }
                )
            }
            milkEngine == MilkdropRenderEngine.PROJECTM_UNAVAILABLE -> {
                ProjectMUnavailablePlaceholder(
                    presetName = parsedPreset?.name ?: preset.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val raw = smoothEnterOpacityState.value * animatedOpacityState.floatValue.coerceIn(0f, 1f)
                            alpha = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0.85f
                        }
                )
            }
            milkEngine == MilkdropRenderEngine.BUILTIN_GPU_DEMO -> {
                val resolvedIR = builtinPresetIR
                if (resolvedIR != null) {
                    MilkdropGpuCanvas(
                        presetIR = resolvedIR,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val raw = smoothEnterOpacityState.value * animatedOpacityState.floatValue.coerceIn(0f, 1f)
                                alpha = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0.85f
                            },
                        isPlaying = visualizerRenderActive,
                        performanceMode = budget.effectivePerformanceMode,
                        fpsLimit = if (isPlaying) budget.targetFps else 24,
                        telemetryProvider = {
                            HardwareVisualizerBuffer.readSnapshotInto(reusableSnapshot)
                            AudioAnalysisEngine.readVisualizationStateInto(reusableAudioState)
                            val bands = reusableAudioState.frequencyBands
                            val ambientPulse = if (!isPlaying) {
                                val t = (System.currentTimeMillis() % 6000L) / 6000f * (Math.PI.toFloat() * 2f)
                                0.18f + kotlin.math.sin(t) * 0.08f
                            } else 0.1f
                            reusableTelemetry.bass = if (isPlaying) bands.bass.coerceAtLeast(0.08f) else ambientPulse
                            reusableTelemetry.mid = if (isPlaying) bands.mid.coerceAtLeast(0.08f) else ambientPulse * 0.85f
                            reusableTelemetry.treb = if (isPlaying) bands.treble.coerceAtLeast(0.08f) else ambientPulse * 0.7f
                            reusableTelemetry.bassAtt = reusableTelemetry.bass * 0.92f
                            reusableTelemetry.midAtt = reusableTelemetry.mid * 0.92f
                            reusableTelemetry.trebAtt = reusableTelemetry.treb * 0.92f
                            reusableTelemetry.waveformLeft = reusableAudioState.waveform
                            reusableTelemetry.waveformRight = reusableAudioState.waveform
                            reusableTelemetry
                        }
                    )
                }
            }
            else -> {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val raw = smoothEnterOpacityState.value * animatedOpacityState.floatValue.coerceIn(0f, 1f)
                            alpha = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0.85f
                        }
                        .hardwareAccelerated()
                ) {
                    renderObsidianVisualizer(
                        preset = preset,
                        time = timeState.floatValue,
                        isPlaying = true,
                        progressFraction = 0f,
                        performanceMode = budget.effectivePerformanceMode,
                        alpha = 1f,
                        scratchPad = scratchPad
                    )
                }
            }
        }
    }
}

@Composable
fun FallbackVisualizer(
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    transitionAlpha: Float = 1f,
    presetId: Int = 1,
    fadeOpacity: Float = 1f
) {
    ObsidianGpuVisualizer(
        modifier = modifier,
        presetId = presetId,
        isPlaying = isPlaying,
        transitionAlpha = transitionAlpha,
        fadeOpacity = fadeOpacity
    )
}

@Composable
fun ObsidianOverlayVisualizer(
    transitionAlpha: Float,
    isPlaying: Boolean,
    presetIndex: Int,
    isLibraryScrolling: Boolean = false,
    fadeOpacity: Float = 1f,
    modifier: Modifier = Modifier
) {
    ObsidianGpuVisualizer(
        modifier = modifier,
        presetId = presetIndex,
        isPlaying = isPlaying,
        transitionAlpha = transitionAlpha,
        isLibraryScrolling = isLibraryScrolling,
        fadeOpacity = fadeOpacity
    )
}
