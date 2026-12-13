package com.anuj.obsidian.ui.visualizer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.animation.hardwareAccelerated

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Modern Jetpack Compose Milkdrop Visualizer Component.
 * Powered by the Obsidian Milkdrop Hardware OpenGL ES Engine & IR Pipeline.
 */
@Composable
fun MilkDropVisualizerCanvas(
    presetId: Int = 2001,
    isPlaying: Boolean = false,
    alpha: Float = 1.0f,
    modifier: Modifier = Modifier
) {
    val safeAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
    val visualizerMasterEnabled by remember {
        com.anuj.obsidian.ObsidianApplication.repository.settings
            .map { it.visualizerMasterEnabled }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = com.anuj.obsidian.ObsidianApplication.repository.settings.value.visualizerMasterEnabled
    )
    val budget by DevicePerformanceManager.budgetFlow.collectAsStateWithLifecycle()
    if (!visualizerMasterEnabled ||
        budget.effectivePerformanceMode == "disabled" ||
        safeAlpha <= 0.001f
    ) {
        return
    }

    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val isAppForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    val demandActive = isPlaying && isAppForeground
    androidx.compose.runtime.DisposableEffect(demandActive) {
        if (demandActive) {
            AudioAnalysisEngine.acquireVisualizerConsumer()
        }
        onDispose {
            if (demandActive) {
                AudioAnalysisEngine.releaseVisualizerConsumer()
            }
        }
    }

    val parsedPreset = remember(presetId) {
        VisualizerLibrary.getParsedPresetFast(presetId)
    }
    val renderEngine = remember(parsedPreset, ProjectMNative.isLoaded) {
        resolveMilkdropEngine(parsedPreset, ProjectMNative.isLoaded)
    }
    val reusableTelemetry = remember { AudioTelemetrySnapshot() }

    val scrimBaseColor = com.anuj.obsidian.ui.theme.ObsidianTheme.colors.background

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        when (renderEngine) {
            MilkdropRenderEngine.PROJECTM_NATIVE -> {
                var nativeFailed by remember(presetId) { androidx.compose.runtime.mutableStateOf(false) }
                if (nativeFailed) {
                    ProjectMUnavailablePlaceholder(
                        presetName = parsedPreset?.name ?: "MilkDrop Preset",
                        detailMessage = "Native projectM could not initialize for \"${parsedPreset?.name ?: "MilkDrop Preset"}\".",
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { this.alpha = safeAlpha }
                    )
                } else {
                    ProjectMVisualizer(
                        presetPath = parsedPreset?.sourceFile?.absolutePath,
                        presetContent = parsedPreset?.rawMilkContent,
                        presetName = parsedPreset?.name ?: "MilkDrop Preset",
                        isPlaying = isPlaying && isAppForeground,
                        performanceMode = budget.effectivePerformanceMode,
                        fpsLimit = budget.targetFps,
                        allowGpuFallback = false,
                        onFallbackRequired = { nativeFailed = true },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (safeAlpha < 0.999f) {
                        androidx.compose.foundation.layout.Spacer(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    val scrimAlpha = (1f - safeAlpha).coerceIn(0f, 1f)
                                    if (scrimAlpha > 0.001f) {
                                        drawRect(color = scrimBaseColor.copy(alpha = scrimAlpha))
                                    }
                                }
                        )
                    }
                }
            }
            MilkdropRenderEngine.PROJECTM_UNAVAILABLE -> {
                ProjectMUnavailablePlaceholder(
                    presetName = parsedPreset?.name ?: "MilkDrop Preset",
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { this.alpha = safeAlpha }
                )
            }
            MilkdropRenderEngine.BUILTIN_GPU_DEMO -> {
                val presetIR by androidx.compose.runtime.produceState<MilkPresetIR?>(
                    initialValue = parsedPreset?.presetIR,
                    key1 = presetId
                ) {
                    if (value == null) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            VisualizerLibrary.getParsedPreset(presetId)?.presetIR
                                ?: MilkdropPresetLibrary.getPresetIRById(presetId)
                        }
                    }
                }
                val resolvedIr = presetIR
                if (resolvedIr != null) {
                    val reusableAudioState = androidx.compose.runtime.remember { VisualizationState.createScratch() }
                    MilkdropGpuCanvas(
                        presetIR = resolvedIr,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { this.alpha = safeAlpha },
                        isPlaying = isPlaying && isAppForeground,
                        performanceMode = budget.effectivePerformanceMode,
                        fpsLimit = budget.targetFps,
                        telemetryProvider = {
                            AudioAnalysisEngine.readVisualizationStateInto(reusableAudioState)
                            val bands = reusableAudioState.frequencyBands
                            reusableTelemetry.bass = if (isPlaying) bands.bass else 0.1f
                            reusableTelemetry.mid = if (isPlaying) bands.mid else 0.1f
                            reusableTelemetry.treb = if (isPlaying) bands.treble else 0.1f
                            reusableTelemetry.bassAtt = if (isPlaying) bands.bass * 0.95f else 0.1f
                            reusableTelemetry.midAtt = if (isPlaying) bands.mid * 0.95f else 0.1f
                            reusableTelemetry.trebAtt = if (isPlaying) bands.treble * 0.95f else 0.1f
                            reusableTelemetry.waveformLeft = reusableAudioState.waveform
                            reusableTelemetry.waveformRight = reusableAudioState.waveform
                            reusableTelemetry
                        }
                    )
                    BuiltinDemoEngineBadge(
                        modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd)
                    )
                }
            }
        }
    }
}

