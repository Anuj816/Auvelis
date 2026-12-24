package com.anuj.obsidian.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import java.util.HashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@androidx.compose.runtime.Immutable
private data class DynamicCanvasBudget(
    val effectivePerformanceMode: String,
    val isReducedMotion: Boolean,
    val tier: DevicePerformanceTier,
    val minFrameNanos: Long,
    val detailScale: Float
)

data class CanvasPresetInfo(
    val id: String,
    val name: String,
    val emoji: String,
    val description: String
)

val DYNAMIC_CANVAS_PRESETS = listOf(
    CanvasPresetInfo("cosmic_nebula", "Cosmic Nebula", "🌌", "Swirling deep-space stardust and glowing galaxy nebulae pulsing with audio"),
    CanvasPresetInfo("liquid_aurora", "Liquid Aurora", "🌊", "Fluid flowing color ribbons dancing to harmonic audio frequencies"),
    CanvasPresetInfo("vinyl_turntable", "Vinyl Turntable Drift", "💿", "Realistic 33-RPM spinning vinyl disc with dynamic grooves and reflection"),
    CanvasPresetInfo("cyberpunk_grid", "Cyberpunk Grid", "⚡", "Retrowave neon perspective grid with FFT audio reactive terrain"),
    CanvasPresetInfo("vacuum_tube", "Studio Tube Glow", "💡", "Warm analog valve tube thermionic filaments reacting to volume"),
    CanvasPresetInfo("audio_reactive_waves", "Harmonic Waves", "🎚️", "Multi-layered flowing sine ribbons responding to live frequencies")
)

private class DynamicCanvasScratchPad {
    val path = Path()
    val emptyFft = FloatArray(1)
    val snapshotScratch = com.anuj.obsidian.ui.visualizer.VisualizerSnapshot.createScratch()
    private val strokeCache = HashMap<Long, Stroke>(16)
    private val brushCache = HashMap<Long, Brush>(32)

    fun getStroke(width: Float, cap: StrokeCap = StrokeCap.Butt): Stroke {
        val qW = (width.coerceAtLeast(0.5f) * 10f).toInt()
        val key = (qW.toLong() shl 8) or (cap.hashCode() and 0xFF).toLong()
        return strokeCache.getOrPut(key) {
            if (strokeCache.size > 48) strokeCache.clear()
            Stroke(width = qW / 10f, cap = cap)
        }
    }

    // Bass-driven callers vary alpha continuously; unquantized alphas made the exact-value
    // cache key miss (~every frame). Snap to 1/16 steps before keying/creation: <=1/32
    // alpha error in glows is imperceptible and the cache now actually hits.
    private fun quantizeAlpha(c: Color): Color {
        val snapped = (c.alpha * 16f).roundToInt().coerceIn(0, 16) / 16f
        return if (snapped == c.alpha) c else c.copy(alpha = snapped)
    }

    fun getRadialGradient3(c1: Color, c2: Color, c3: Color, center: Offset, radius: Float): Brush {
        val sc1 = quantizeAlpha(c1)
        val sc2 = quantizeAlpha(c2)
        val sc3 = quantizeAlpha(c3)
        val safeR = radius.coerceAtLeast(1f)
        val qR = (safeR / 8f).toInt()
        val qX = (center.x / 12f).toInt()
        val qY = (center.y / 12f).toInt()
        var key = sc1.value.toLong() * 31L + sc2.value.toLong()
        key = key * 31L + sc3.value.toLong()
        key = key * 31L + qR.toLong()
        key = key * 31L + ((qX shl 16) xor qY).toLong()
        return brushCache.getOrPut(key) {
            if (brushCache.size > 64) brushCache.clear()
            Brush.radialGradient(listOf(sc1, sc2, sc3), center = center, radius = safeR)
        }
    }

    fun getVerticalGradient(c1: Color, c2: Color, startY: Float, endY: Float): Brush {
        val sc1 = quantizeAlpha(c1)
        val sc2 = quantizeAlpha(c2)
        val qS = (startY / 8f).toInt()
        val qE = (endY / 8f).toInt()
        var key = sc1.value.toLong() * 31L + sc2.value.toLong()
        key = key * 31L + ((qS.toLong() shl 20) xor qE.toLong())
        key = key xor 0x3A3A3A3AL
        return brushCache.getOrPut(key) {
            if (brushCache.size > 64) brushCache.clear()
            val safeEnd = if (endY > startY + 1f) endY else startY + 2f
            Brush.verticalGradient(listOf(sc1, sc2), startY = startY, endY = safeEnd)
        }
    }

    fun getVinylGlareBrush(glareColor: Color, center: Offset): Brush {
        val snapped = quantizeAlpha(glareColor)
        val qX = (center.x / 8f).toInt()
        val qY = (center.y / 8f).toInt()
        val key = snapped.value.toLong() * 31L + ((qX shl 16) xor qY).toLong() xor 0x5C5C5C5CL
        return brushCache.getOrPut(key) {
            if (brushCache.size > 64) brushCache.clear()
            Brush.sweepGradient(
                colors = listOf(
                    Color.Transparent,
                    snapped,
                    Color.Transparent,
                    Color.Transparent,
                    snapped,
                    Color.Transparent
                ),
                center = center
            )
        }
    }

    fun clear() {
        strokeCache.clear()
        brushCache.clear()
        path.reset()
    }
}

@Composable
fun DynamicCanvasBackground(
    presetId: String,
    primaryColor: Color,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    alpha: Float = 0.85f
) {
    val budget by remember {
        DevicePerformanceManager.budgetFlow
            .map {
                DynamicCanvasBudget(
                    effectivePerformanceMode = it.effectivePerformanceMode,
                    isReducedMotion = it.isReducedMotion,
                    tier = it.tier,
                    minFrameNanos = it.minFrameNanos,
                    detailScale = it.detailScale
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let {
            DynamicCanvasBudget(
                effectivePerformanceMode = it.effectivePerformanceMode,
                isReducedMotion = it.isReducedMotion,
                tier = it.tier,
                minFrameNanos = it.minFrameNanos,
                detailScale = it.detailScale
            )
        }
    )
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val isAppForeground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    if (budget.effectivePerformanceMode == "disabled") {
        // Respect disabled mode without plastering an opaque black rectangle over album art glow
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val isReducedMotionOrPotato = budget.isReducedMotion || budget.tier == DevicePerformanceTier.POTATO
    val isVisibleAlpha = alpha > 0.01f
    val animEnabled = isAppForeground && isVisibleAlpha && !isReducedMotionOrPotato

    // Seed at 2.4f so even static / reduced-motion first frame has expressive balanced composition
    val timeState = remember { mutableFloatStateOf(2.4f) }
    val spinState = remember { mutableFloatStateOf(18f) }
    val isVinyl = presetId == "vinyl_turntable"

    LaunchedEffect(animEnabled, isPlaying, isVinyl, budget.minFrameNanos) {
        if (!animEnabled || !isPlaying) return@LaunchedEffect
        // Ambient background art looks silky at 30fps while reserving GPU headroom for 120Hz touch/scroll UI
        val effectiveMinFrameNanos = maxOf(budget.minFrameNanos, 33_333_333L)
        var lastFrame = withFrameNanos { it }
        while (isActive) {
            if (DevicePerformanceManager.isListScrollingActive || DevicePerformanceManager.isSheetAnimatingActive) {
                delay(64L)
                lastFrame = System.nanoTime()
                continue
            }
            var sleepMs = 0L
            withFrameNanos { frameTime ->
                val elapsed = frameTime - lastFrame
                if (elapsed >= effectiveMinFrameNanos - 1_500_000L) {
                    val dtSec = (elapsed / 1_000_000_000f).coerceIn(0f, 0.1f)
                    if (isVinyl) {
                        spinState.floatValue = (spinState.floatValue + dtSec * 100f) % 360f
                    } else {
                        timeState.floatValue = (timeState.floatValue + dtSec * (1000f / 60f)) % 1000f
                    }
                    lastFrame = frameTime
                    sleepMs = ((effectiveMinFrameNanos - 4_000_000L) / 1_000_000L).coerceAtLeast(16L)
                } else {
                    val remaining = effectiveMinFrameNanos - elapsed
                    sleepMs = ((remaining - 3_000_000L) / 1_000_000L).coerceAtLeast(8L)
                }
            }
            if (sleepMs > 0L) {
                delay(sleepMs)
            }
        }
    }

    val scratchPad = remember { DynamicCanvasScratchPad() }
    androidx.compose.runtime.DisposableEffect(scratchPad) {
        onDispose { scratchPad.clear() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = (0.34f * alpha).coerceIn(0f, 0.55f)))
    ) {
        val detailScale = budget.detailScale.coerceIn(0.30f, 1.0f)
        val isPotato = budget.tier == DevicePerformanceTier.POTATO ||
            budget.effectivePerformanceMode == "potato"
        Canvas(modifier = Modifier.fillMaxSize()) {
            val currentTime = timeState.floatValue
            val currentSpin = spinState.floatValue
            val snapshot = scratchPad.snapshotScratch
            HardwareVisualizerBuffer.readSnapshotInto(snapshot)
            // Provide graceful minimum harmonic motion floor so visuals stay vivid even in quiet song passages
            val bass = if (isPlaying) snapshot.bassEnergy.coerceAtLeast(0.18f) else 0.14f
            val mid = if (isPlaying) snapshot.midEnergy.coerceAtLeast(0.15f) else 0.12f
            val treble = if (isPlaying) snapshot.trebleEnergy.coerceAtLeast(0.12f) else 0.10f
            val fft = snapshot.fftMagnitudes

            when (presetId) {
                "liquid_aurora" -> {
                    drawLiquidAurora(currentTime, primaryColor, bass, alpha, detailScale, isPotato, scratchPad)
                }
                "vinyl_turntable" -> {
                    drawVinylTurntable(currentSpin, primaryColor, bass, alpha, detailScale, scratchPad)
                }
                "cyberpunk_grid" -> {
                    drawCyberpunkGrid(currentTime, primaryColor, fft, bass, alpha, detailScale, scratchPad)
                }
                "vacuum_tube" -> {
                    drawVacuumTubeGlow(currentTime, bass, treble, alpha, isPotato, scratchPad)
                }
                "audio_reactive_waves" -> {
                    drawHarmonicWaves(currentTime, primaryColor, fft, bass, alpha, detailScale, scratchPad)
                }
                else -> { // cosmic_nebula default
                    drawCosmicNebula(currentTime, primaryColor, bass, mid, alpha, detailScale, isPotato, scratchPad)
                }
            }
        }
    }
}

private fun DrawScope.drawCosmicNebula(
    time: Float,
    primaryColor: Color,
    bass: Float,
    mid: Float,
    alpha: Float,
    detailScale: Float,
    isPotato: Boolean,
    scratchPad: DynamicCanvasScratchPad
) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val maxR = size.width.coerceAtLeast(size.height) * 0.85f

    // Nebula radial glowing clouds
    val nebulaRadius1 = (maxR * (0.68f + bass * 0.25f)).coerceAtLeast(1f)
    val c1 = Offset(cx + sin(time * 0.8f) * 65f, cy + cos(time * 0.6f) * 65f)
    drawCircle(
        brush = scratchPad.getRadialGradient3(
            c1 = primaryColor.copy(alpha = (0.62f * alpha).coerceIn(0f, 1f)),
            c2 = Color(0xFF6200EA).copy(alpha = (0.34f * alpha).coerceIn(0f, 1f)),
            c3 = Color.Transparent,
            center = c1,
            radius = nebulaRadius1
        ),
        radius = nebulaRadius1,
        center = c1
    )

    if (!isPotato) {
        val nebulaRadius2 = (maxR * (0.52f + mid * 0.22f)).coerceAtLeast(1f)
        val c2 = Offset(cx - cos(time * 0.7f) * 85f, cy - sin(time * 0.5f) * 85f)
        drawCircle(
            brush = scratchPad.getRadialGradient3(
                c1 = Color(0xFF00E5FF).copy(alpha = (0.45f * alpha).coerceIn(0f, 1f)),
                c2 = Color(0xFF00B0FF).copy(alpha = (0.22f * alpha).coerceIn(0f, 1f)),
                c3 = Color.Transparent,
                center = c2,
                radius = nebulaRadius2
            ),
            radius = nebulaRadius2,
            center = c2
        )
    }

    // Cosmic star particles scaled to hardware capability
    val starCount = (65 * detailScale).toInt().coerceIn(18, 65)
    for (i in 0 until starCount) {
        val angle = (i * 137.5f * PI / 180f) + (time * 0.05f * (1f + (i % 3) * 0.5f))
        val dist = (size.width * 0.45f) * ((i.toFloat() / starCount) + 0.1f)
        val px = cx + (cos(angle) * dist).toFloat()
        val py = cy + (sin(angle) * dist).toFloat()

        val starAlpha = ((sin(time * 2f + i) * 0.3f + 0.7f) * alpha * (0.5f + bass * 0.5f)).coerceIn(0f, 1f)
        val starSize = (1.5f + (i % 4) * 0.8f + bass * 2f)

        drawCircle(
            color = if (i % 2 == 0) Color.White.copy(alpha = starAlpha) else primaryColor.copy(alpha = starAlpha),
            radius = starSize,
            center = Offset(px, py)
        )
    }
}

private fun DrawScope.drawLiquidAurora(
    time: Float,
    primaryColor: Color,
    bass: Float,
    alpha: Float,
    detailScale: Float,
    isPotato: Boolean,
    scratchPad: DynamicCanvasScratchPad
) {
    val h = size.height
    val w = size.width

    val primAlpha = (0.35f * alpha).coerceIn(0f, 1f)
    val gAlpha = (0.28f * alpha).coerceIn(0f, 1f)
    val bAlpha = (0.25f * alpha).coerceIn(0f, 1f)
    val pAlpha = (0.30f * alpha).coerceIn(0f, 1f)
    val layerMax = if (isPotato) 1 else 3
    val steps = (30 * detailScale).toInt().coerceIn(12, 30)

    for (idx in 0..layerMax) {
        val color = when (idx) {
            0 -> primaryColor.copy(alpha = primAlpha)
            1 -> Color(0xFF00E676).copy(alpha = gAlpha)
            2 -> Color(0xFF00B0FF).copy(alpha = bAlpha)
            else -> Color(0xFFAA00FF).copy(alpha = pAlpha)
        }
        scratchPad.path.reset()
        val speed = 0.8f + idx * 0.3f
        val yOffset = h * (0.35f + idx * 0.12f)
        val amplitude = 50f + (bass * 45f) + (idx * 15f)

        scratchPad.path.moveTo(0f, h)
        scratchPad.path.lineTo(0f, yOffset)

        for (i in 0..steps) {
            val x = w * (i.toFloat() / steps)
            val wavePhase = (x / w) * 3 * PI + time * speed + (idx * 1.5)
            val y = yOffset + sin(wavePhase).toFloat() * amplitude + cos(wavePhase * 0.5f).toFloat() * (amplitude * 0.4f)
            scratchPad.path.lineTo(x, y)
        }

        scratchPad.path.lineTo(w, h)
        scratchPad.path.close()

        drawPath(
            path = scratchPad.path,
            brush = scratchPad.getVerticalGradient(
                c1 = color,
                c2 = Color.Transparent,
                startY = yOffset - amplitude,
                endY = h
            )
        )
    }
}

private fun DrawScope.drawVinylTurntable(
    spinAngle: Float,
    primaryColor: Color,
    bass: Float,
    alpha: Float,
    detailScale: Float,
    scratchPad: DynamicCanvasScratchPad
) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val center = Offset(cx, cy)
    val vinylR = (size.width.coerceAtMost(size.height) * 0.44f) * (1f + bass * 0.04f)

    val safeAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0.5f

    // Outer vinyl shadow & body
    drawCircle(
        color = Color(0xFF0A0A0A).copy(alpha = safeAlpha),
        radius = vinylR,
        center = center
    )

    // Vinyl grooves
    val grooveCount = (18 * detailScale).toInt().coerceIn(6, 18)
    val grooveStroke = scratchPad.getStroke(1f)
    val grooveColor = Color(0xFF222222).copy(alpha = (0.6f * safeAlpha).coerceIn(0f, 1f))
    for (i in 1..grooveCount) {
        val r = vinylR * (0.35f + (i.toFloat() / grooveCount) * 0.62f)
        drawCircle(
            color = grooveColor,
            radius = r,
            center = center,
            style = grooveStroke
        )
    }

    // Rotating lighting glare reflections across vinyl grooves
    rotate(degrees = spinAngle, pivot = center) {
        val glareBrush = scratchPad.getVinylGlareBrush(
            glareColor = Color.White.copy(alpha = (0.15f * safeAlpha).coerceIn(0f, 1f)),
            center = center
        )
        drawCircle(
            brush = glareBrush,
            radius = vinylR,
            center = center
        )

        // Center vinyl label
        val labelR = vinylR * 0.32f
        drawCircle(
            color = primaryColor.copy(alpha = (0.85f * safeAlpha).coerceIn(0f, 1f)),
            radius = labelR,
            center = center
        )
        drawCircle(
            color = Color.Black.copy(alpha = safeAlpha),
            radius = labelR * 0.25f,
            center = center
        )
        // Center spindle hole
        drawCircle(
            color = Color(0xFF111111),
            radius = 10f,
            center = center
        )
    }
}

private fun DrawScope.drawCyberpunkGrid(
    time: Float,
    primaryColor: Color,
    fft: FloatArray,
    bass: Float,
    alpha: Float,
    detailScale: Float,
    scratchPad: DynamicCanvasScratchPad
) {
    val w = size.width
    val h = size.height
    val horizonY = h * 0.52f

    // Retrowave Sun on horizon
    val sunRadius = w * 0.28f * (1f + bass * 0.15f)
    drawCircle(
        brush = scratchPad.getVerticalGradient(
            c1 = Color(0xFFFFEE58).copy(alpha = (0.9f * alpha).coerceIn(0f, 1f)),
            c2 = Color(0xFFFF1744).copy(alpha = (0.8f * alpha).coerceIn(0f, 1f)),
            startY = horizonY - sunRadius,
            endY = horizonY
        ),
        radius = sunRadius,
        center = Offset(w / 2f, horizonY)
    )

    // Sun horizontal scanline bars
    val barCount = if (detailScale < 0.4f) 4 else 7
    for (i in 1..barCount) {
        val y = horizonY - (sunRadius * (i.toFloat() / (barCount + 1)))
        val barH = (i * 2.5f)
        drawRect(
            color = Color.Black,
            topLeft = Offset(w / 2f - sunRadius, y),
            size = Size(sunRadius * 2, barH)
        )
    }

    // Perspective floor vertical grid lines
    val gridLines = (14 * detailScale).toInt().coerceIn(6, 14)
    val floorColor = primaryColor.copy(alpha = 0.45f * alpha)
    for (i in 0..gridLines) {
        val startX = w * (i.toFloat() / gridLines)
        val endX = w * 0.5f + (startX - w * 0.5f) * 3.5f
        drawLine(
            color = floorColor,
            start = Offset(startX, horizonY),
            end = Offset(endX, h),
            strokeWidth = 1.5f
        )
    }

    // Moving horizontal grid lines
    val hLines = (10 * detailScale).toInt().coerceIn(5, 10)
    val offset = (time * 1.5f) % 1f
    for (i in 0 until hLines) {
        val progress = ((i + offset) / hLines).coerceIn(0f, 1f)
        val y = horizonY + (h - horizonY) * (progress * progress)
        val lineAlpha = (progress * 0.6f * alpha).coerceIn(0f, 1f)
        drawLine(
            color = Color(0xFF00E5FF).copy(alpha = lineAlpha),
            start = Offset(0f, y),
            end = Offset(w, y),
            strokeWidth = 1.5f + progress * 2f
        )
    }

    // Audio-reactive wireframe mountain silhouette on horizon
    scratchPad.path.reset()
    scratchPad.path.moveTo(0f, horizonY)
    val points = (24 * detailScale).toInt().coerceIn(10, 24)
    val safeFft = if (fft.isNotEmpty()) fft else scratchPad.emptyFft
    for (i in 0..points) {
        val x = w * (i.toFloat() / points)
        val fftIdx = (i * safeFft.size / points).coerceIn(0, safeFft.size - 1)
        val amp = safeFft[fftIdx] * 70f + (bass * 25f)
        val my = horizonY - (sin(i * 0.8f) * 20f + amp)
        scratchPad.path.lineTo(x, my)
    }
    scratchPad.path.lineTo(w, horizonY)
    scratchPad.path.close()

    drawPath(
        path = scratchPad.path,
        color = Color(0xFF1A0033).copy(alpha = 0.85f * alpha)
    )
    drawPath(
        path = scratchPad.path,
        color = primaryColor.copy(alpha = 0.75f * alpha),
        style = scratchPad.getStroke(2f)
    )
}

private fun DrawScope.drawVacuumTubeGlow(
    time: Float,
    bass: Float,
    treble: Float,
    alpha: Float,
    isPotato: Boolean,
    scratchPad: DynamicCanvasScratchPad
) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val center = Offset(cx, cy)
    val tubeW = size.width * 0.45f
    val tubeH = size.height * 0.65f

    // Warm Orange Thermionic Core Glow
    val glowR = (tubeW * (0.8f + bass * 0.45f)).coerceAtLeast(1f)
    drawCircle(
        brush = scratchPad.getRadialGradient3(
            c1 = Color(0xFFFF9100).copy(alpha = ((0.6f + bass * 0.35f) * alpha).coerceIn(0f, 1f)),
            c2 = Color(0xFFFF3D00).copy(alpha = (0.3f * alpha).coerceIn(0f, 1f)),
            c3 = Color.Transparent,
            center = center,
            radius = glowR
        ),
        radius = glowR,
        center = center
    )

    // Glass Tube Outline
    val tubeTop = cy - tubeH / 2f
    val tubeLeft = cx - tubeW / 2f
    drawRoundRect(
        color = Color.White.copy(alpha = 0.15f * alpha),
        topLeft = Offset(tubeLeft, tubeTop),
        size = Size(tubeW, tubeH),
        cornerRadius = CornerRadius(tubeW * 0.4f, tubeW * 0.4f),
        style = scratchPad.getStroke(2.5f)
    )

    // Heated Filament Wires
    val filamentCount = if (isPotato) 2 else 3
    val filamentStroke = scratchPad.getStroke(3f, cap = StrokeCap.Round)
    val filamentColor = Color(0xFFFFD54F).copy(alpha = ((0.85f + bass * 0.15f) * alpha).coerceIn(0f, 1f))
    val steps = if (isPotato) 10 else 16
    for (i in 0 until filamentCount) {
        val fx = cx + (i - 1) * (tubeW * 0.2f)
        scratchPad.path.reset()
        scratchPad.path.moveTo(fx, tubeTop + tubeH * 0.2f)
        for (s in 0..steps) {
            val fy = (tubeTop + tubeH * 0.2f) + (tubeH * 0.6f) * (s.toFloat() / steps)
            val zigzag = if (s % 2 == 0) 6f else -6f
            val vibr = sin(time * 10f + s) * (treble * 8f)
            scratchPad.path.lineTo(fx + zigzag + vibr, fy)
        }
        drawPath(
            path = scratchPad.path,
            color = filamentColor,
            style = filamentStroke
        )
    }
}

private fun DrawScope.drawHarmonicWaves(
    time: Float,
    primaryColor: Color,
    fft: FloatArray,
    bass: Float,
    alpha: Float,
    detailScale: Float,
    scratchPad: DynamicCanvasScratchPad
) {
    val w = size.width
    val h = size.height
    val waveCount = (5 * detailScale).toInt().coerceIn(2, 5)
    val steps = (40 * detailScale).toInt().coerceIn(16, 40)
    val safeFft = if (fft.isNotEmpty()) fft else scratchPad.emptyFft

    for (wIdx in 0 until waveCount) {
        scratchPad.path.reset()
        val centerY = h * (0.4f + wIdx * 0.08f)
        val speed = 1.2f + wIdx * 0.4f
        val baseColor = when (wIdx) {
            0 -> primaryColor
            1 -> Color(0xFF00E5FF)
            2 -> Color(0xFFFF4081)
            3 -> Color(0xFF76FF03)
            else -> Color(0xFFFFD700)
        }

        scratchPad.path.moveTo(0f, centerY)
        for (i in 0..steps) {
            val x = w * (i.toFloat() / steps)
            val fftIdx = (i * safeFft.size / steps).coerceIn(0, safeFft.size - 1)
            val fftBoost = safeFft[fftIdx] * 90f
            val phase = (x / w) * 4 * PI + time * speed + (wIdx * 1.2f)
            val y = centerY + sin(phase).toFloat() * (35f + bass * 40f + fftBoost)
            scratchPad.path.lineTo(x, y)
        }

        drawPath(
            path = scratchPad.path,
            color = baseColor.copy(alpha = ((0.55f - wIdx * 0.08f) * alpha).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }),
            style = scratchPad.getStroke((3f - wIdx * 0.3f).coerceAtLeast(0.5f), cap = StrokeCap.Round)
        )
    }
}
